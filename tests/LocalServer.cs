using System;
using System.Net;
using System.Net.Sockets;
using System.Threading;
using System.Threading.Tasks;
using System.IO;
using System.Text;
using System.Diagnostics;
using System.Linq;
using System.Collections.Generic;

namespace TokenMeter
{
    internal class LocalServer : IDisposable
    {
        readonly TcpListener server=new TcpListener(IPAddress.Loopback,0);
        readonly Action<NetworkStream,string> handle;
        readonly CancellationTokenSource closed=new CancellationTokenSource();
        public string Url;
        public readonly List<string> Requests=new List<string>();
        int concurrent;
        public int Peak;
        public LocalServer(Action<NetworkStream,string> handler) {
            handle=handler;
            server.Start();
            Url="http://127.0.0.1:"+((IPEndPoint)server.LocalEndpoint).Port+"/v1";
            Task.Run((Action)Loop);
        }
        void Loop() {
            while (!closed.IsCancellationRequested) {
                try {
                    var socket=server.AcceptTcpClient();
                    Task.Run(()=>Request(socket));
                } catch(SocketException) {break;}
                catch(ObjectDisposedException) {break;}
            }
        }
        void Request(TcpClient socket) {
            using(socket) {
                try {
                    socket.NoDelay=true;socket.ReceiveTimeout=7000;
                    using(var stream=socket.GetStream()) {
                        var raw=new StringBuilder();
                        while(raw.Length<32000 && !raw.ToString().EndsWith("\r\n\r\n")) {
                            int b=stream.ReadByte();
                            if (b<0) return;
                            raw.Append((char)b);
                        }
                        var head=raw.ToString();
                        string size=head.Split('\n').FirstOrDefault(s=>s.ToLowerInvariant().StartsWith("content-length:"));
                        if (size!=null) {
                            var body=new byte[int.Parse(size.Split(':')[1].Trim())];
                            int n=0;
                            while(n<body.Length) {
                                int count=stream.Read(body,n,body.Length-n);
                                if (count==0) return;
                                n+=count;
                            }
                            raw.Append(Encoding.UTF8.GetString(body));
                        }
                        lock(Requests) {
                            Requests.Add(raw.ToString());
                            concurrent++; Peak=Math.Max(concurrent,Peak);
                        }
                        try {handle(stream,raw.ToString());} finally {lock(Requests) concurrent--;}
                    }
                } catch (IOException) {} catch (SocketException) {}
            }
        }
        public static void Write(NetworkStream stream,string data) {
            var b=Encoding.UTF8.GetBytes(data);stream.Write(b,0,b.Length);stream.Flush();
        }
        public static void Headers(NetworkStream stream,string type="text/event-stream",string code="200 OK") {
            Write(stream,"HTTP/1.1 "+code+"\r\nContent-Type: "+type+"\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n");
        }
        public void Dispose() {closed.Cancel();server.Stop();}
    }

    internal partial class Check
    {
        static Report Execute(Config c, CancellationToken token=default(CancellationToken)) {
            return Client.Run(c,new Meter(c,1,1,1),token);
        }
        static void NetworkTests() {
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);
                LocalServer.Write(stream,EmptyChat);
            })) {
                var google=Hydrogen();
                google.Base=server.Url;
                google.Model="gemini-4-hydrogen";
                var empty=Execute(google);
                Assert(server.Requests.Count==1 && server.Requests[0].Contains("\"reasoning_effort\":\"low\"") &&
                    server.Requests[0].Contains("\"max_tokens\":5120") && empty.Error.Contains("LENGTH") && empty.Output==0,
                    "one HTTP request with automatic low and no retry on an empty reply");
            }
            var c=TestConfig();
            var pacing=new Stopwatch();
            using(var server=new LocalServer((stream,request)=>{
                if (request.StartsWith("GET")) {
                    LocalServer.Headers(stream,"application/json");
                    LocalServer.Write(stream,"{\"data\":[{\"id\":\"fast\"},{\"id\":\"fast\"},{\"id\":\"other\"}]}");
                    return;
                }
                LocalServer.Headers(stream);
                LocalServer.Write(stream,": ping\n\ndata: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n");
                Thread.Sleep(150);
                byte[] b=Encoding.UTF8.GetBytes(ChatFrame("甲乙",1));
                int cut=Array.IndexOf(b,(byte)0xe7)+1;
                stream.Write(b,0,cut);
                Thread.Sleep(25);
                pacing.Start();
                stream.Write(b,cut,b.Length-cut);
                for(int i=0;i<10;i++) {
                    Thread.Sleep(50);
                    LocalServer.Write(stream,ChatFrame("丙丁戊己庚",6+i*5));
                }
                pacing.Stop();
                Thread.Sleep(120);
                LocalServer.Write(stream,EndChat);
            })) {
                c.Base=server.Url;
                var models=Client.Models(c,CancellationToken.None);
                Assert(string.Join("|",models)=="fast|other","model list fetched over loopback");
                var r=Execute(c);
                // A loaded host can oversleep. Compare against the server's measured cadence.
                double sent=50/pacing.Elapsed.TotalSeconds;
                Console.WriteLine("LOOPBACK first="+r.Delay+"ms duration="+r.Elapsed+"s speed="+r.Rate+" tok/s sender="+sent.ToString("0.0")+" tok/s  "+r.Error);
                Assert(r.Ok && r.Preview=="甲乙"+string.Concat(Enumerable.Repeat("丙丁戊己庚",10)) && r.First>=165 && r.First<1200 &&
                    r.Duration-r.Last>=95 && r.Speed.HasValue && Math.Abs(r.Speed.Value-sent)<sent*.1 && !r.SpeedEstimated,
                    "11 batches and fragmented Unicode match measured sender cadence");
                var request=server.Requests.Last();
                Assert(request.StartsWith("POST /v1/chat/completions") && request.Contains("Authorization: Bearer "+c.Key) &&
                    request.Contains(c.Prompt) && request.Contains("\"include_usage\":true") && request.Contains("\"stream\":true"),"chat request body and authentication");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);
                LocalServer.Write(stream,ChatFrame(new string('甲',750)));
                Thread.Sleep(170);
                LocalServer.Write(stream,ChatFrame(new string('乙',961))+"data: {\"usage\":{\"completion_tokens\":1261}}\n\ndata: [DONE]\n\n");
            })) {
                c.Base=server.Url;
                var r=Execute(c);
                Assert(r.Ok && r.Output==1261 && r.Chars==1711 && r.ShowOverall && r.Speed==null && r.Batches<=2,
                    "buffered HTTP stream is successful without a fabricated generation rate");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream,"application/json","401 Unauthorized");
                LocalServer.Write(stream,"{\"error\":{\"message\":\"invalid "+c.Key+"\"}}");
            })) {
                c.Base=server.Url;
                var r=Execute(c);
                Assert(!r.Ok && r.Error.Contains("401") && !r.Error.Contains(c.Key),"HTTP 401 masks key");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Write(stream,"HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:1/unwanted\r\nConnection: close\r\n\r\n");
            })) {
                c.Base=server.Url;
                var r=Execute(c);Assert(!r.Ok && r.Error.Contains("302"),"automatic redirect disabled");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);
                LocalServer.Write(stream,A);Thread.Sleep(4000);
            })) {
                c.Base=server.Url;
                var timer=Stopwatch.StartNew();
                using(var source=new CancellationTokenSource(250)) {
                    var r=Execute(c,source.Token);
                    Console.WriteLine("CANCELED after "+timer.ElapsedMilliseconds+"ms "+r.Error);
                    Assert(r.Canceled && !r.Ok && timer.ElapsedMilliseconds<1700,"cancel while waiting for next body packet");
                }
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);LocalServer.Write(stream,A);
                for(int i=0;i<15;i++) {Thread.Sleep(170); LocalServer.Write(stream,": ping\n\n");}
            })) {
                c.Base=server.Url;c.Timeout=1;
                var timer=Stopwatch.StartNew();
                var r=Execute(c);
                Assert(!r.Ok && r.Error.Contains("超时") && timer.ElapsedMilliseconds<2100,"total deadline despite heartbeats");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);
                if (request.Contains("POST /v1/messages")) {
                    LocalServer.Write(stream,"event: content_block_delta\ndata: {\"delta\":{\"text\":\"ok\"}}\n\nevent: message_stop\ndata: {}\n\n");
                } else if (request.Contains("POST /v1/responses")) {
                    LocalServer.Write(stream,"data: {\"type\":\"response.output_text.delta\",\"delta\":\"ok\"}\n\ndata: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"output_tokens\":5}}}\n\n");
                } else {
                    LocalServer.Write(stream,"data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}]}\n\n");
                }
            })) {
                c.Base=server.Url; c.Timeout=5;
                c.Api=Api.Responses;
                Assert(Execute(c).Ok && server.Requests.Last().Contains("\"max_output_tokens\":512"),"Responses HTTP");
                c.Api=Api.Claude;
                Assert(Execute(c).Ok && server.Requests.Last().Contains("x-api-key: "+c.Key) && server.Requests.Last().Contains("anthropic-version: 2023-06-01"),"Claude HTTP");
                c.Api=Api.Gemini;
                Assert(Execute(c).Ok && server.Requests.Last().Contains("x-goog-api-key: "+c.Key) && server.Requests.Last().Contains(":streamGenerateContent?alt=sse"),"Gemini HTTP");
            }
        }
    }
}
