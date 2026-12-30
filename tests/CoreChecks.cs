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
        static string ChatFrame(string text, int? usage=null) {
            return "data: {\"choices\":[{\"delta\":{\"content\":\""+text+"\"}}]"+
                (usage.HasValue?",\"usage\":{\"completion_tokens\":"+usage+"}":"")+"}\n\n";
        }
        static Report BurstExample() {
            var c=TestConfig();
            c.Limit=2048;
            var m=new Meter(c,1,1,1);
            var d=new Decoder(Api.Chat,m);
            d.Feed(ChatFrame(new string('甲',400))+ChatFrame(new string('乙',350)),35154);
            d.Feed(ChatFrame(new string('丙',961)),36847.32);
            d.Feed("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":69,\"completion_tokens\":1261}}\n\ndata: [DONE]\n\n",37060);
            d.End(37060);
            return m.Snapshot(true,null,false,37060);
        }
        static void BatchTests() {
            var burst=BurstExample();
            Assert(burst.First==35154 && burst.Last==36847.32 && burst.Input==69 && burst.Output==1261 &&
                burst.Chars==1711 && burst.Batches==2 && burst.FirstChars==750 && burst.MaxChars==961,
                "35s delay: co-delivered events belong to one first batch");
            Assert(burst.Ok && burst.ShowOverall && !burst.Speed.HasValue && burst.FullRate=="34.0" &&
                burst.Status=="集中返回" && burst.Note.Contains("750"),"no 744.1 tok/s from two bursts, keep 34.0 overall");
            var exact=Events(Api.Chat,ChatFrame("甲乙",10),ChatFrame("丙丁",19),ChatFrame("戊己",33),ChatFrame("庚辛",40),EndChat);
            Assert(exact.Speed.HasValue && Math.Abs(exact.Speed.Value-41/.3)<.00001 && exact.FirstTokens==10 &&
                exact.SpeedBasis=="用量差" && !exact.SpeedEstimated && exact.Overall==102,
                "subtract all ten first-batch tokens, exclude trailing usage delay");
            var even=Events(Api.Chat,A,A,A,A,EndChat);
            var delayedThinking=Events(Api.Chat,ChatFrame("甲乙",6),A,A,A,
                "data: {\"usage\":{\"completion_tokens\":60,\"completion_tokens_details\":{\"reasoning_tokens\":9}}}\n\ndata: [DONE]\n\n");
            Assert(delayedThinking.FirstTokens==null && delayedThinking.Speed==127.5 && delayedThinking.Answer==51 &&
                delayedThinking.SpeedEstimated && !delayedThinking.Estimated,"unknown reasoning in first count is not subtracted twice");
            var unknownUsage=Events(Api.Chat,A,A,A,A,"data: [DONE]\n\n");
            Assert(unknownUsage.CountEstimated && unknownUsage.Estimated && unknownUsage.SpeedEstimated &&
                unknownUsage.Speed==20 && unknownUsage.Overall==16,"no usage: only post-first text contributes to speed");
            Assert(even.Speed==127.5 && even.SpeedEstimated && !even.Estimated && even.Rate=="≈127.5" &&
                even.FirstChars==2 && even.Batches==4 && even.FirstEnd==100,"estimate first batch by weight when only final usage exists");
            var mixed=Events(Api.Chat,ChatFrame("test"),ChatFrame("草"),ChatFrame("🍀"),ChatFrame("文"),EndChat);
            Assert(mixed.Speed==even.Speed && mixed.Chars==7 && mixed.MaxChars==4,"ASCII and Unicode weights including non-BMP");
            var merged=new Meter(TestConfig(),1,1,1);
            var d=new Decoder(Api.Chat,merged);
            d.Feed(ChatFrame("甲",3),100);
            d.Feed(ChatFrame("乙"),106);
            d.Feed(A,206);d.Feed(A,306);d.Feed(A,406);d.Feed(EndChat,580);
            var joined=merged.Snapshot(true,null,false,580);
            Assert(joined.First==100 && joined.FirstEnd==106 && joined.Batches==4 && joined.FirstTokens==null &&
                joined.Speed==127.5 && joined.SpeedEstimated,"near-simultaneous reads merge, stale usage invalidated");
            var late=Events(Api.Chat,A,A,A,A,ChatFrame(new string('尾',96)),EndChat);
            Assert(late.ShowOverall && late.Status=="集中返回" && late.MaxChars==96,"large final burst is not a reliable rate");
            var early=Events(Api.Chat,ChatFrame(new string('前',750)),ChatFrame(new string('中',320)),
                ChatFrame(new string('中',320)),ChatFrame(new string('中',320)),ChatFrame("尾"),EndChat);
            Assert(early.Speed==null && early.Status=="集中返回" && early.Batches==5,"large first batch rejected even with many arrivals");
            var shortRun=new Meter(TestConfig(),1,1,1);
            for(int i=0;i<5;i++)shortRun.Accept("甲",100+i*10,false);
            var fast=shortRun.Snapshot(true,null,false,150);
            Assert(fast.Batches==5 && !fast.Speed.HasValue && fast.Status=="时间短","short intervals cannot imply a stable speed");
            var steady=new Meter(TestConfig(),1,1,1);
            for(int i=0;i<51;i++)steady.Accept("字",35154+i*10,false);
            steady.Output=51;
            var s=steady.Snapshot(true,null,false,36000);
            Assert(s.Speed==100 && s.First==35154 && s.Batches==51 && s.Overall<2,"long TTFT alone does not invalidate steady 100 tok/s");
            Assert(steady.Snapshot(true,"interrupted").Speed==null && steady.Snapshot(true,null,true).Overall==null,
                "errors and cancellation have neither speed nor fallback");
            var many=new Meter(TestConfig(),1,1,1);
            for(int i=0;i<3700;i++)many.Accept("字",i*12,false);
            var dense=many.Snapshot(true,null,false,45000);
            Assert(dense.Points.Length<1600 && dense.Batches==3700 && dense.FirstChars==1 &&
                Math.Abs(dense.Speed.Value-1000/12d)<.0001,"graph decimation never changes measurements");
            var native=Events(Api.Gemini,"data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"甲\"}]}}],\"usageMetadata\":{\"candidatesTokenCount\":3,\"thoughtsTokenCount\":2}}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"乙\"}]}}]}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"丙\"}]}}]}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"丁\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"candidatesTokenCount\":15,\"thoughtsTokenCount\":9}}\n\n");
            Assert(native.FirstTokens==3 && native.Answer==15 && native.Output==24 && native.Speed==40 && !native.SpeedEstimated,
                "Gemini first and final candidate counts exclude thoughts");
            var aggregate=Summary.For(new[]{burst,even,exact},40000);
            Assert(aggregate.Valid==2 && aggregate.Success==3 && aggregate.Throughput==1363/40d && aggregate.Estimated &&
                Math.Abs(aggregate.Mean.Value-(127.5+41/.3)/2)<.0001,"batch mean excludes clumped rates, throughput keeps successful output");
            Csv.Save("build/burst.csv",new[]{burst,even,exact});
            var lines=File.ReadAllLines("build/burst.csv");
            Assert(lines[0].Split(',').Length==34 && lines[1].Split(',')[15]=="" && lines[1].Split(',')[16]=="34.026" &&
                lines[1].Contains(",2,750,961,35154,,,\"集中返回\"") && lines[2].Contains("\"正文占比\"") && lines[3].Contains("\"用量差\""),
                "CSV preserves positions and records rate evidence");
        }
        static bool Throws<T>(Action f) where T:Exception {
            try { f(); } catch(T) {return true;} return false;
        }
        const string EmptyChat="data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":69,\"completion_tokens\":0}}\n\ndata: [DONE]\n\n";
        static Config Hydrogen() {
            var c=TestConfig();
            c.Base="https://generativelanguage.googleapis.com/v1beta/openai";
            c.Model="models/gemini-4-hydrogen";
            c.Limit=5120;
            return c;
        }
        static Report EmptyExample(string frame=EmptyChat) {
            var meter=new Meter(Hydrogen(),1,1,1);
            var decoder=new Decoder(Api.Chat,meter);
            try {
                decoder.Feed(frame,24900);
                decoder.End(24900);
            } catch(ApiException ex) {return meter.Snapshot(true,ex.Message,false,24900);}
            throw new Exception("Expected empty response");
        }
        static void EffortTests() {
            var c=Hydrogen();
            var url=c.Address(false);
            var body=Json.Read(Json.Create(),c.Body(url));
            Assert(url.AbsolutePath=="/v1beta/openai/chat/completions" && c.Address(true).AbsolutePath=="/v1beta/openai/models" &&
                body.Str("model")=="gemini-4-hydrogen" && body.Str("reasoning_effort")=="low" && body.Num("max_tokens")==5120,
                "Google Chat normalizes models/ and defaults to low without changing the cap");
            c.Api=Api.Gemini;
            url=c.Address(false);
            var cfg=Json.Read(Json.Create(),c.Body(url)).Obj("generationConfig");
            Assert(url.PathAndQuery=="/v1beta/models/gemini-4-hydrogen:streamGenerateContent?alt=sse" &&
                cfg.Obj("thinkingConfig").Str("thinkingLevel")=="LOW" && cfg.Num("maxOutputTokens")==5120,
                "native Gemini automatically uses LOW and accepts the compatibility base URL");
            c.Model="gemini-2.5-flash";
            cfg=Json.Read(Json.Create(),c.Body(c.Address(false))).Obj("generationConfig");
            Assert(cfg.Obj("thinkingConfig").Num("thinkingBudget")==0 && cfg.Obj("thinkingConfig").At("thinkingLevel")==null,
                "budget-only models never receive a thinking level");
            c=Hydrogen();
            c.Base="https://example.invalid/v1";
            c.IncludeUsage=false;
            body=Json.Read(Json.Create(),c.Body(c.Address(false)));
            Assert(body.Str("model")==c.Model && body.Str("reasoning_effort")=="low" && !body.ContainsKey("stream_options"),
                "relay model routing is preserved and effort is independent of the usage checkbox");
            c.Model="unknown-local-model";
            Assert(!c.Body(c.Address(false)).Contains("reasoning") && Config.Lowest(Api.Claude,"gpt-5")=="",
                "no unsupported reasoning parameter for unknown models or Claude");
            c.Api=Api.Responses;c.Model="gpt-5.4";
            body=Json.Read(Json.Create(),c.Body(c.Address(false)));
            Assert(body.Obj("reasoning").Str("effort")=="none" && !body.ContainsKey("reasoning_effort") &&
                Config.Lowest(Api.Chat,"gpt-5-2025-08-07")=="minimal" && Config.Lowest(Api.Chat,"o3-mini")=="low",
                "Responses uses nested reasoning and Chat supports dated model IDs");
            var r=EmptyExample();
            Assert(r.Input==69 && r.OutputText=="0" && r.Answer==null && r.Effort=="low" && r.Reason=="LENGTH" &&
                r.Error.Contains("上限") && r.Speed==null && r.Overall==null && r.First==null && !r.Ok,
                "explicit zero output with length reason has no speed or first token");
            var other=EmptyExample(EmptyChat.Replace("length","stop"));
            Assert(other.Error.Contains("Gemini 原生") && !other.Error.Contains("上限") &&
                EmptyExample(EmptyChat.Replace("length","content_filter")).Error.Contains("拦截") &&
                EmptyExample(EmptyChat.Replace("length","private-string")).Reason=="OTHER",
                "distinguish filtered, empty stop and unknown finish reasons");
            var missing=EmptyExample("data: [DONE]\n\n");
            Assert(missing.OutputText=="—" && missing.Error.Contains("未提供"),"missing usage is distinct from zero");
            var parts=Events(Api.Chat,"data: {\"choices\":[{\"delta\":{\"content\":[{\"type\":\"thinking\",\"text\":\"hidden\"},{\"type\":\"text\",\"text\":{\"value\":\"ok\"}}]}}]}\n\n",EndChat);
            var native=Events(Api.Chat,"data: {\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"hidden\"},{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"candidatesTokenCount\":1,\"thoughtsTokenCount\":2}}\n\n");
            Assert(parts.Preview=="ok" && native.Preview=="ok" && native.Output==3 && native.Answer==1,
                "Chat reads structured and native Gemini parts and excludes thinking");
            Csv.Save("build/effort.csv",new[]{r});
            Assert(File.ReadAllLines("build/effort.csv").Last().EndsWith("\"LENGTH\",\"low\""),"CSV includes finish and requested effort");
        }
        static void ProtocolTests() {
            EffortTests();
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
            Assert(r.Speed==null && r.Overall==102 && r.Input==7 && r.Output==51 && !r.Estimated,"sparse timing still has reported usage");
            Assert(r.Preview=="甲乙丙丁戊" && r.Chars==5 && r.Points.Length==2,"UTF-8 chunks counted as text, not tokens");
            var reasoning=Events(Api.Chat,"data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}\n\n",A,B,
                "data: {\"choices\":[],\"usage\":{\"completion_tokens\":40,\"completion_tokens_details\":{\"reasoning_tokens\":29}}}\n\ndata: [DONE]\n\n");
            Assert(reasoning.FirstAny==100 && reasoning.First==200 && reasoning.Answer==11 && reasoning.Output==40 && reasoning.Speed==null && !reasoning.Estimated,"reasoning token separation");
            var missing=Events(Api.Chat,A,B,"data: [DONE]\n\n");
            Assert(missing.Estimated && missing.CountEstimated && missing.Speed==null && missing.Output==5,"explicit missing usage estimate");
            var single=Events(Api.Chat,A+B,EndChat);
            Assert(single.Speed==null && single.Overall>0,"single TCP read cannot measure generation");
            var nonstream=Events(Api.Chat,"{\n\"choices\":[{\"message\":{\"content\":\"all\"}}],\"usage\":{\"completion_tokens\":7}}");
            Assert(nonstream.NonStream && !nonstream.Speed.HasValue && !nonstream.First.HasValue && nonstream.Overall==70,"JSON fallback no fake streaming speed");
            var responses=Events(Api.Responses,"event: response.created\ndata: {}\n\n",
                "event: response.output_text.delta\ndata: {\"delta\":\"hello\"}\n\n",
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\" world\"}\n\n",
                "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":5,\"output_tokens\":12,\"output_tokens_details\":{\"reasoning_tokens\":10}},\"output\":[{\"type\":\"message\",\"content\":[{\"text\":\"hello world\"}]}]}}\n\n");
            Assert(responses.Preview=="hello world" && responses.Answer==2 && responses.Speed==null && responses.Input==5 && responses.First==200,"responses deltas not double-counted");
            var claude=Events(Api.Claude,"event: message_start\ndata: {\"message\":{\"usage\":{\"input_tokens\":5,\"cache_read_input_tokens\":10,\"output_tokens\":1}}}\n\n",
                "event: content_block_delta\ndata: {\"delta\":{\"text\":\"甲\"}}\n\n",
                "event: content_block_delta\ndata: {\"delta\":{\"text\":\"乙\"}}\n\n",
                "event: message_delta\ndata: {\"usage\":{\"output_tokens\":8}}\n\nevent: message_stop\ndata: {}\n\n");
            Assert(claude.Input==15 && claude.Output==8 && claude.Speed==null && claude.First==200,"Claude cumulative usage");
            var gemini=Events(Api.Gemini,"data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"甲\"}]}}]}\n\n",
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"乙\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":4,\"candidatesTokenCount\":6,\"thoughtsTokenCount\":7}}\n\n");
            Assert(gemini.Input==4 && gemini.Output==13 && gemini.Answer==6 && gemini.Speed==null,"Gemini candidates and thoughts");
            Assert(Throws<ApiException>(()=>Events(Api.Chat,A,B)),"interrupted stream not a valid sample");
            Assert(Throws<ApiException>(()=>Events(Api.Chat,A,"data: {\"error\":{\"message\":\"bad\"}}\n\n")),"embedded errors");
            Assert(Throws<ApiException>(()=>Events(Api.Chat,"data: [DONE]\n\n")),"empty reply");
            Assert(Throws<FormatException>(()=>Events(Api.Chat,"data: {broken}\n\n")),"malformed JSON");
            BatchTests();
            var totals=Summary.For(new[]{r,reasoning,single,missing},2000);
            Assert(totals.Success==4 && totals.Valid==0 && totals.Mean==null && totals.P95==300 &&
                totals.Throughput==73.5 && !totals.Estimated && totals.TotalEstimated,"no mean for sparse results, P95 and throughput preserved");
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
