using System;
using System.Linq;
using System.IO;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace TokenMeter
{
    internal partial class Check
    {
        const string A="data: {\"choices\":[{\"delta\":{\"content\":\"甲乙\"}}]}\r\n\r\n";
        const string B="data: {\"choices\":[{\"delta\":{\"content\":\"丙丁戊\"}}]}\n\n";
        const string EndChat="data: {\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":51}}\n\ndata: [DONE]\n\n";
        static Config TestConfig(Api api=Api.Chat) {
            return new Config { Api=api, Model="demo-123", Key="test-local-fake-key", Base="https://example.invalid/api/v1",Prompt="秘密测试提示词" };
        }
        static Report Events(Api api,params string[] lines) {
            var meter=new Meter(TestConfig(api),1,1,1);
            var decoder=new Decoder(api,meter);
            int t=0;
            foreach(var s in lines) decoder.Feed(s,t+=100);
            decoder.End(t);
            return meter.Snapshot(true,null,false,t);
        }
        static bool Throws<T>(Action f) where T:Exception {
            try { f(); } catch(T) {return true;} return false;
        }
        static void ProtocolTests() {
            var c=TestConfig();
            Assert(c.Address(false).AbsolutePath=="/api/v1/chat/completions" && c.Address(true).AbsolutePath=="/api/v1/models","path and model list");
            c.Base="https://example.invalid";
            Assert(c.Address(false).AbsolutePath=="/v1/chat/completions","root path infers version");
            c.Base="https://example.invalid/route/v1/chat/completions/";
            Assert(c.Address(false).AbsolutePath=="/route/v1/chat/completions" && c.Address(true).AbsolutePath=="/route/v1/models","full endpoint accepted once");
            Assert(c.Body(c.Address(false)).Contains("max_tokens") && c.Body(c.Address(false)).Contains("include_usage"),"chat compatible request");
            c.Base=Config.Defaults[0];
            Assert(c.Body(c.Address(false)).Contains("max_completion_tokens"),"OpenAI completion limit");
            c.IncludeUsage=false;c.LimitStyle=1;
            Assert(c.Body(c.Address(false)).Contains("max_tokens") && !c.Body(c.Address(false)).Contains("include_usage"),"explicit compatible fields");
            c.Base="https://example.invalid/v1?key=123";Assert(Throws<ArgumentException>(()=>c.Address(false)),"key in URL rejected");
            c.Base="https://name:secret@example.invalid/v1";Assert(Throws<ArgumentException>(()=>c.Address(false)),"user info in URL rejected");
            c.Base="https://example.invalid/v1/messages";Assert(Throws<ArgumentException>(()=>c.Address(false)),"wrong protocol rejected");
            c.Base="https://example.invalid";c.Key="h\r\nx: y";Assert(Throws<ArgumentException>(()=>c.Address(false)),"invalid key rejected");
            c=TestConfig(Api.Responses);
            Assert(c.Address(false).AbsolutePath=="/api/v1/responses" && c.Body(c.Address(false)).Contains("\"store\":false"),"responses request");
            c=TestConfig(Api.Gemini); c.Base="https://example.invalid/v1beta";c.Model="models/test";
            Assert(c.Address(false).PathAndQuery=="/v1beta/models/test:streamGenerateContent?alt=sse","Gemini request");
            c.Base=c.Address(false).AbsoluteUri;
            Assert(c.Address(true).AbsolutePath=="/v1beta/models","Gemini full endpoint strips correctly");

            var r=Events(Api.Chat,": ping\n\n","data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\"}}]}\n\n",A,B,EndChat);
            Assert(r.First==300 && r.Last==400 && r.Duration==500,"skip metadata and usage in TTFT and TPOT");
            Assert(r.Speed==500 && r.Overall==102 && r.Input==7 && r.Output==51 && !r.Estimated,"known exact timing and usage");
            Assert(r.Preview=="甲乙丙丁戊" && r.Chars==5 && r.Points.Length==2,"UTF-8 chunks counted as text, not tokens");
            var reasoning=Events(Api.Chat,"data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}\n\n",A,B,
                "data: {\"choices\":[],\"usage\":{\"completion_tokens\":40,\"completion_tokens_details\":{\"reasoning_tokens\":29}}}\n\ndata: [DONE]\n\n");
            Assert(reasoning.FirstAny==100 && reasoning.First==200 && reasoning.Answer==11 && reasoning.Output==40 && reasoning.Speed==100 && !reasoning.Estimated,"reasoning token separation");
            var missing=Events(Api.Chat,A,B,"data: [DONE]\n\n");
            Assert(missing.Estimated && missing.CountEstimated && missing.Speed==40 && missing.Output==5,"explicit missing usage estimate");
            var single=Events(Api.Chat,A+B,EndChat);
            Assert(single.Speed==null && single.Overall>0,"single TCP read cannot measure generation");
            var nonstream=Events(Api.Chat,"{\n\"choices\":[{\"message\":{\"content\":\"all\"}}],\"usage\":{\"completion_tokens\":7}}");
            Assert(nonstream.NonStream && !nonstream.Speed.HasValue && !nonstream.First.HasValue && nonstream.Overall==70,"JSON fallback no fake streaming speed");
            var responses=Events(Api.Responses,"event: response.created\ndata: {}\n\n",
                "event: response.output_text.delta\ndata: {\"delta\":\"hello\"}\n\n",
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\" world\"}\n\n",
                "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":5,\"output_tokens\":12,\"output_tokens_details\":{\"reasoning_tokens\":10}},\"output\":[{\"type\":\"message\",\"content\":[{\"text\":\"hello world\"}]}]}}\n\n");
            Assert(responses.Preview=="hello world" && responses.Speed==10 && responses.Input==5 && responses.First==200,"responses deltas not double-counted");
            var claude=Events(Api.Claude,"event: message_start\ndata: {\"message\":{\"usage\":{\"input_tokens\":5,\"cache_read_input_tokens\":10,\"output_tokens\":1}}}\n\n",
                "event: content_block_delta\ndata: {\"delta\":{\"text\":\"甲\"}}\n\n",
                "event: content_block_delta\ndata: {\"delta\":{\"text\":\"乙\"}}\n\n",
                "event: message_delta\ndata: {\"usage\":{\"output_tokens\":8}}\n\nevent: message_stop\ndata: {}\n\n");
            Assert(claude.Input==15 && claude.Output==8 && claude.Speed==70 && claude.First==200,"Claude cumulative usage");
            var gemini=Events(Api.Gemini,"data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"甲\"}]}}]}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"乙\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":4,\"candidatesTokenCount\":6,\"thoughtsTokenCount\":7}}\n\n");
            Assert(gemini.Input==4 && gemini.Output==13 && gemini.Answer==6 && gemini.Speed==50,"Gemini candidates and thoughts");
            Assert(Throws<ApiException>(()=>Events(Api.Chat,A,B)),"interrupted stream not a valid sample");
            Assert(Throws<ApiException>(()=>Events(Api.Chat,A,"data: {\"error\":{\"message\":\"bad\"}}\n\n")),"embedded errors");
            Assert(Throws<ApiException>(()=>Events(Api.Chat,"data: [DONE]\n\n")),"empty reply");
            Assert(Throws<FormatException>(()=>Events(Api.Chat,"data: {broken}\n\n")),"malformed JSON");
            var totals=Summary.For(new[]{r,reasoning,single,missing},2000);
            Assert(totals.Success==4 && totals.Valid==3 && Math.Abs(totals.Mean.Value-(500+100+40)/3d)<.01 && totals.P95==300 &&
                totals.Throughput==73.5 && totals.Estimated && totals.TotalEstimated,"mean, P95, aggregate throughput, mixed estimates");
            c=TestConfig();c.Model=" =SUM(A1,B1)";
            var m=new Meter(c,1,1,1);
            m.Accept("回答正文",100,false);
            var danger=m.Snapshot(true,"text "+c.Key);
            Csv.Save("build/check.csv",new[]{r,danger});
            var csv=File.ReadAllText("build/check.csv");
            Assert(csv.Contains("\"' =SUM(A1,B1)\"") && !csv.Contains(c.Key) && !csv.Contains(c.Prompt) && !csv.Contains("回答正文") && !csv.Contains(r.Preview),"CSV formula escaping and data minimization");
            Assert(!Client.Friendly(new ApiException("bad "+c.Key),c.Key).Contains(c.Key),"no key in error message");
        }
    }
}
