using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;

namespace TokenMeter
{
    using Map = Dictionary<string, object>;
    internal sealed class ApiException : Exception
    {
        public ApiException(string message) : base(message) {}
    }

    // The network and the offline demo both feed the same event decoder.
    internal sealed class Decoder
    {
        readonly Api api;
        readonly Meter meter;
        readonly System.Web.Script.Serialization.JavaScriptSerializer json = Json.Create();
        bool stop, finished, plain;
        string eventName = "";
        readonly StringBuilder data = new StringBuilder();
        readonly StringBuilder line = new StringBuilder();

        public Decoder(Api api, Meter meter) {this.api=api; this.meter=meter;}
        public static void CheckError(Map m) {
            var err = m.Obj("error") ?? m.Obj("response").Obj("error");
            if (err==null && m.At("error")==null && m.Str("type")!="error" && m.Str("type")!="response.failed") return;
            var msg = err.Str("message");
            if (msg.Length==0) msg = m.Str("error");
            if (msg.Length==0) msg = m.Str("message");
            throw new ApiException("接口报错" + (msg.Length==0 ? "，请检查模型、权限和余额。" : " · " + msg));
        }

        void Usage(Map u) {
            if (u==null) return;
            meter.Input = u.Num("input_tokens") ?? u.Num("prompt_tokens") ?? meter.Input;
            meter.Output = u.Num("output_tokens") ?? u.Num("completion_tokens") ?? meter.Output;
            meter.Thinking = u.Obj("completion_tokens_details").Num("reasoning_tokens") ??
                u.Obj("output_tokens_details").Num("reasoning_tokens") ?? u.Num("reasoning_tokens") ?? meter.Thinking;
        }
        void ChatContent(Map delta, double time) {
            if (delta.At("tool_calls")!=null || delta.At("function_call")!=null) meter.ToolsSeen=true;
            meter.Accept(delta.Str("reasoning_content") + delta.Str("reasoning") + delta.Str("thinking"), time, true);
            meter.Accept(delta.Str("content"), time, false);
            foreach (var part in delta.Items("content")) Content(part,time);
            if (delta.At("content")==null) meter.Accept(delta.Str("text"),time,false);
            meter.Accept(delta.Str("refusal"), time, false);
        }
        void Content(Map d, double time) {
            meter.Accept(d.Str("thinking"),time,true);
            string text=d.Str("text");
            if (text=="") text=d.Obj("text").Str("value");
            meter.Accept(text,time,true.Equals(d.At("thought")) || d.Str("type")=="thinking" || d.Str("type")=="reasoning");
            meter.Accept(d.Str("refusal"),time,false);
        }
        void Chat(Map m, double time) {
            var usage=m.Obj("usage");
            Usage(usage);
            int before=meter.CharCount;
            var c = m.Items("choices").FirstOrDefault();
            if (c==null) {
                if (m.At("candidates")!=null || m.At("usageMetadata")!=null || m.At("promptFeedback")!=null) Gemini(m,time);
                return;
            }
            if (c.Obj("message")!=null) {
                meter.NonStream=true;
                ChatContent(c.Obj("message"),time);
                finished=true;
            } else {
                ChatContent(c.Obj("delta"),time);
                meter.Accept(c.Str("text"),time,false);
            }
            if (!meter.NonStream && meter.CharCount>before && usage!=null) {
                int? total=usage.Num("output_tokens") ?? usage.Num("completion_tokens");
                int? thinking=usage.Obj("completion_tokens_details").Num("reasoning_tokens") ??
                    usage.Obj("output_tokens_details").Num("reasoning_tokens") ?? usage.Num("reasoning_tokens");
                if (thinking.HasValue || !meter.ReasoningSeen) meter.ConfirmCount(total-(thinking??0),!thinking.HasValue);
            }
            if (c.Str("finish_reason").Length!=0) {meter.Reason=c.Str("finish_reason"); finished=true;}
        }
        void Responses(Map m, string type, double time) {
            if (type=="response.output_text.delta" || type=="response.refusal.delta")
                meter.Accept(m.Str("delta"),time,false);
            if (type=="response.reasoning_summary_text.delta" || type=="response.reasoning_text.delta")
                meter.Accept(m.Str("delta"),time,true);
            if (type=="response.completed" || type=="response.incomplete" || m.At("output")!=null) {
                Map full = m.Obj("response") ?? m;
                CheckError(full);
                if (full.Str("status")=="failed" || full.Str("status")=="cancelled") throw new ApiException("响应未成功完成。");
                Usage(full.Obj("usage"));
                meter.Reason=full.Obj("incomplete_details").Str("reason");
                if (meter.Reason.Length==0) meter.Reason = full.Str("status");
                if (!meter.HasText) {
                    meter.NonStream = true;
                    foreach(var item in full.Items("output").Where(x=>x.Str("type")=="message"))
                        foreach(var part in item.Items("content")) Content(part,time);
                    if (!meter.HasText) meter.Accept(full.Str("output_text"), time, false);
                }
                finished=stop=true;
            }
        }
        void Claude(Map m, string type, double time) {
            var u = (type=="message_start" ? m.Obj("message") : m).Obj("usage");
            if (type=="message_start" || type=="message") {
                if (u.Num("input_tokens").HasValue)
                    meter.Input = u.Num("input_tokens") + (u.Num("cache_creation_input_tokens")??0) + (u.Num("cache_read_input_tokens")??0);
                // Initial output_tokens can be a placeholder, never use it as the final count.
            }
            if (type=="message") {
                meter.NonStream=true;
                foreach (var part in m.Items("content")) Content(part,time);
                meter.Output=u.Num("output_tokens");
                meter.Reason=m.Str("stop_reason");
                finished=stop=true;
            }
            if (type=="content_block_start") Content(m.Obj("content_block"),time);
            if (type=="content_block_delta") Content(m.Obj("delta"),time);
            if (type=="message_delta") {
                meter.Output=u.Num("output_tokens") ?? meter.Output;
                meter.Reason=m.Obj("delta").Str("stop_reason");
            }
            if (type=="message_stop") finished=stop=true;
        }
        void Gemini(Map m, double time) {
            int before=meter.CharCount;
            var c = m.Items("candidates").FirstOrDefault();
            foreach (var p in c.Obj("content").Items("parts")) {
                if (p.At("functionCall")!=null) meter.ToolsSeen=true;
                meter.Accept(p.Str("text"), time, true.Equals(p.At("thought")));
            }
            var u=m.Obj("usageMetadata");
            if (!meter.NonStream && meter.CharCount>before) meter.ConfirmCount(u.Num("candidatesTokenCount"));
            meter.Input=u.Num("promptTokenCount") ?? meter.Input;
            meter.Thinking=u.Num("thoughtsTokenCount") ?? meter.Thinking;
            if (u.Num("candidatesTokenCount").HasValue)
                meter.Output=u.Num("candidatesTokenCount") + (meter.Thinking??0);
            string block=m.Obj("promptFeedback").Str("blockReason");
            if (block.Length>0) {
                meter.Reason=block;
                if (meter.FinishCode=="OTHER") meter.Reason="BLOCKED";
                throw new ApiException(meter.EmptyMessage());
            }
            if (c.Str("finishReason").Length>0) {meter.Reason=c.Str("finishReason"); finished=true;}
        }

        public void Frame(string raw, double time) {
            if (raw.Trim()=="[DONE]") {
                stop = true;
                if (api == Api.Chat) finished = true;
                return;
            }
            Map m = Json.Read(json,raw);
            CheckError(m);
            string type = m.Str("type");
            if (type.Length==0) type=eventName;
            if (type=="error") throw new ApiException("接口在流式传输过程中报错。");
            lock(meter.Gate) {
                if (plain) meter.NonStream=true;
                switch(api) {
                    case Api.Chat: Chat(m,time); break;
                    case Api.Responses: Responses(m,type,time); break;
                    case Api.Claude: Claude(m,type,time); break;
                    case Api.Gemini: Gemini(m,time); break;
                }
            }
        }
        void Flush(double time) {
            if (data.Length>0) Frame(data.ToString(), time);
            data.Clear(); eventName="";
        }
        void ProcessLine(string s, double time) {
            if (!plain && s.TrimStart().StartsWith("{")) plain=true;
            if (plain) data.AppendLine(s);
            else if (s=="") Flush(time);
            else if (s.StartsWith("event:")) eventName=s.Substring(6).Trim();
            else if (s.StartsWith("data:")) {
                string payload = s.Substring(5).TrimStart();
                if (data.Length>0) data.Append('\n');
                data.Append(payload);
            } else if (s.TrimStart().StartsWith("<")) throw new ApiException("接口返回网页，请检查 Base URL 和 API 路径。");
            if (data.Length>4194304) throw new ApiException("单条消息超过 4 MB。");
        }
        public void Feed(string chunk, double time) {
            foreach(char c in chunk) {
                if (stop) break;
                if (c=='\uFEFF') continue;
                if (c=='\n') {
                    ProcessLine(line.ToString().TrimEnd('\r'),time);
                    line.Clear();
                } else if (line.Length>4194304) throw new ApiException("单行响应超过 4 MB。");
                else line.Append(c);
            }
        }
        public void End(double time) {
            if (!stop && line.Length!=0) ProcessLine(line.ToString().TrimEnd('\r'),time);
            if (!stop) Flush(time);
            if (!finished) throw new ApiException("未收到结束标记。请检查流式协议，或确认连接是否中断。");
            if (!meter.HasText) throw new ApiException(meter.EmptyMessage());
        }
        public void Read(Stream stream, System.Threading.CancellationToken token) {
            var utf8 = new UTF8Encoding(false,true).GetDecoder();
            var bytes = new byte[8192];
            var chars = new char[8194];
            long total=0;
            while(!stop) {
                token.ThrowIfCancellationRequested();
                int n=stream.Read(bytes,0,bytes.Length);
                double at=meter.Time;
                if (n==0) break;
                total+=n;
                if (total>33554432) throw new ApiException("响应超过 32 MB，请减少输出上限。");
                int count=utf8.GetChars(bytes,0,n,chars,0,false);
                Feed(new string(chars,0,count),at);
            }
            token.ThrowIfCancellationRequested();
            End(meter.Time);
        }
    }
}
