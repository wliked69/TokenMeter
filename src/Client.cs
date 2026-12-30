using System;
using System.IO;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Cache;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace TokenMeter
{
    internal static class Client
    {
        public static void Init() {
            ServicePointManager.DefaultConnectionLimit=24;
            ServicePointManager.Expect100Continue=false;
            ServicePointManager.UseNagleAlgorithm=false;
            ServicePointManager.SecurityProtocol=(SecurityProtocolType)0; // OS defaults
            int workers,io;
            ThreadPool.GetMinThreads(out workers,out io);
            ThreadPool.SetMinThreads(Math.Max(workers,20),io);
        }

        static string ReadBounded(Stream stream,int cap) {
            using(var reader=new StreamReader(stream,Encoding.UTF8)) {
                char[] buffer=new char[4096];
                StringBuilder s=new StringBuilder();
                while(s.Length<cap) {
                    int n=reader.Read(buffer,0,Math.Min(buffer.Length,cap-s.Length));
                    if (n==0) break;
                    s.Append(buffer,0,n);
                }
                return s.ToString();
            }
        }

        static string ErrorMessage(HttpWebResponse r, string body) {
            int code=(int)r.StatusCode;
            string s="HTTP " + code + " · ";
            switch(code) {
                case 400: case 422: s+="请求参数不受支持，请核对模型与高级选项。"; break;
                case 401: case 403: s+="请检查 API Key、权限或访问区域。"; break;
                case 402: s+="请检查账户余额。"; break;
                case 404: s+="请检查接口地址、类型和模型 ID。"; break;
                case 429: s+="额度不足或请求过于频繁，请检查余额或降低并发。"; break;
                default: s+=code>=300 && code<400 ? "未跟随重定向，请填写最终 API 地址。" :
                    code>=500 ? "服务端异常，请稍后重试。" : "接口请求失败。"; break;
            }
            try {
                var m=Json.Read(Json.Create(),body);
                string message=m.Obj("error").Str("message");
                if (message=="") message=m.Str("message");
                if (message=="") message=m.Str("error");
                if (message!="") s+=" "+message;
            } catch (FormatException) {}
            return s;
        }
        public static string Friendly(Exception ex,string key) {
            string msg;
            if (ex is ApiException || ex is FormatException || ex is TimeoutException) msg=ex.Message;
            else if (ex is WebException) {
                var status=((WebException)ex).Status;
                if (status==WebExceptionStatus.Timeout) msg="请求超时，请检查网络或增加超时秒数。";
                else if (status==WebExceptionStatus.TrustFailure || status==WebExceptionStatus.SecureChannelFailure) msg="HTTPS 连接失败，请检查系统时间和证书。";
                else msg="网络连接失败，请检查接口地址、代理或网络。("+status+")";
            } else if (ex is IOException) msg="读取响应时连接中断，请重试。";
            else msg="处理响应失败，请检查接口类型和返回格式。("+ex.GetType().Name+")";
            if (!string.IsNullOrEmpty(key)) msg=msg.Replace(key,"[已隐藏]");
            msg=Regex.Replace(msg, @"(?i)(\bsk-[a-z0-9_\-*]{5,}|Bearer\s+[^\s,]+)","[已隐藏]");
            msg=Regex.Replace(msg, @"[\x00-\x1f]+"," ").Trim();
            return msg.Length>360 ? msg.Substring(0,360)+"…" : msg;
        }
        static void Send(Config c, bool list, Meter meter, CancellationToken cancel, Action<Stream,CancellationToken> consume) {
            Uri uri=c.Address(list);
            var request=(HttpWebRequest)WebRequest.Create(uri);
            request.Method=list ? "GET" : "POST";
            request.Accept=list ? "application/json" : "text/event-stream, application/json";
            request.AllowAutoRedirect=false;
            request.CachePolicy=new RequestCachePolicy(RequestCacheLevel.NoCacheNoStore);
            request.AutomaticDecompression=DecompressionMethods.GZip | DecompressionMethods.Deflate;
            request.Timeout=request.ReadWriteTimeout=(list ? Math.Min(c.Timeout,30) : c.Timeout)*1000;
            request.UserAgent="TokenMeter/1.1.1";
            if (uri.IsLoopback) request.Proxy=null;
            if (c.Api==Api.Claude) request.Headers["anthropic-version"]="2023-06-01";
            if (!string.IsNullOrEmpty(c.Key)) {
                if (c.Api==Api.Claude) request.Headers["x-api-key"]=c.Key;
                else if (c.Api==Api.Gemini) request.Headers["x-goog-api-key"]=c.Key;
                else request.Headers["Authorization"]="Bearer "+c.Key;
            }
            var body=list ? null : Encoding.UTF8.GetBytes(c.Body(uri));
            if (body!=null) {
                request.ContentType="application/json; charset=utf-8";
                request.ContentLength=body.Length;
                request.AllowWriteStreamBuffering=false;
            }
            using (var timeout=CancellationTokenSource.CreateLinkedTokenSource(cancel))
            using (timeout.Token.Register(()=>request.Abort())) {
                timeout.CancelAfter(request.Timeout);
                try {
                    timeout.Token.ThrowIfCancellationRequested();
                    if (meter!=null) meter.Start();
                    if (body!=null) using(var data=request.GetRequestStream()) data.Write(body,0,body.Length);
                    HttpWebResponse resp;
                    try {resp=(HttpWebResponse)request.GetResponse();}
                    catch(WebException ex) {
                        resp=ex.Response as HttpWebResponse;
                        if (resp==null) throw;
                    }
                    using(resp)
                    using(var stream=resp.GetResponseStream())
                    using(timeout.Token.Register(()=>{try{stream.Close();}catch{}})) {
                        if ((int)resp.StatusCode<200 || (int)resp.StatusCode>=300)
                            throw new ApiException(ErrorMessage(resp,ReadBounded(stream,16384)));
                        consume(stream,timeout.Token);
                    }
                    timeout.Token.ThrowIfCancellationRequested();
                } catch(Exception) {
                    cancel.ThrowIfCancellationRequested();
                    if (timeout.IsCancellationRequested) throw new TimeoutException("请求超时，请检查网络或在高级选项里增加超时秒数。");
                    throw;
                }
            }
        }
        public static string[] Models(Config c,CancellationToken cancel) {
            var models=new SortedSet<string>(StringComparer.OrdinalIgnoreCase);
            Send(c,true,null,cancel,(stream,token)=>{
                var root=Json.Read(Json.Create(),ReadBounded(stream,4194304));
                Decoder.CheckError(root);
                var address=c.Address(true);
                foreach (var m in root.Items("data").Concat(root.Items("models"))) {
                    string id=m.Str("id");
                    if (id=="") id=m.Str("name");
                    if (c.Api==Api.Gemini) {
                        var methods=m.At("supportedGenerationMethods") as object[];
                        if (methods!=null && !methods.Contains("generateContent")) continue;
                    }
                    id=Config.ModelId(c.Api,address,id);
                    if (id.Length>0 && id.Length<=256 && !id.Any(char.IsControl) && (string.IsNullOrEmpty(c.Key) || !id.Contains(c.Key))) models.Add(id);
                    if (models.Count>=5000) break;
                }
                if (models.Count==0) throw new ApiException("接口没有返回模型列表，可以直接手动输入模型 ID。");
            });
            return models.ToArray();
        }
        public static Report Run(Config c,Meter meter,CancellationToken cancel) {
            try {
                var decoder=new Decoder(c.Api,meter);
                double end=0;
                if (c.Demo) {
                    meter.Start();
                    Demo(decoder,meter,cancel);
                    end=meter.Time;
                } else {
                    Send(c,false,meter,cancel,(stream,token)=>{decoder.Read(stream,token);end=meter.Time;});
                }
                return meter.Snapshot(true,null,false,end);
            } catch (OperationCanceledException) {return meter.Snapshot(true,null,true);}
            catch (Exception ex) {return meter.Snapshot(true,Friendly(ex,c.Key));}
        }
        static void Demo(Decoder decoder,Meter meter,CancellationToken token) {
            string text="【离线演示】这段文字由电脑本地模拟生成。首字延迟是从发出请求到收到第一段正文的等待时间。接下来，文字会分批到达，曲线记录每次收到正文的时间与累计字符数。测试结束后，可在下方选择记录，比较生成速度和端到端速度，也可以把结果导出为 CSV 表格。演示数据不代表真实模型性能。";
            var ser=Json.Create();
            var random=new Random(33);
            if (token.WaitHandle.WaitOne(425)) token.ThrowIfCancellationRequested();
            for(int p=0; p<text.Length;) {
                int n=Math.Min(text.Length-p,random.Next(1,5));
                var json=ser.Serialize(new {choices=new[]{new{delta=new{content=text.Substring(p,n)}}}});
                decoder.Feed("data: "+json+"\n\n",meter.Time);
                p+=n;
                if (token.WaitHandle.WaitOne(random.Next(22,92))) token.ThrowIfCancellationRequested();
            }
            decoder.Feed("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":32,\"completion_tokens\":128}}\n\ndata: [DONE]\n\n",meter.Time);
            decoder.End(meter.Time);
        }
    }
}
