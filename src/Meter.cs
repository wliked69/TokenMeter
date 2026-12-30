using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.Linq;
using System.Text;

namespace TokenMeter
{
    internal struct Mark
    {
        public readonly double Ms;
        public readonly int Chars;
        public Mark(double ms, int chars) {Ms = ms; Chars = chars;}
    }

    internal class Report
    {
        public int Id, Batch, Number, Concurrency, Limit, Chars;
        public DateTime Start;
        public string Model, Host, Protocol, Preview, Error, Reason, Note, Effort;
        public bool Demo, Finished, Canceled, Estimated, CountEstimated, NonStream, SpeedEstimated;
        public int Batches, FirstChars, MaxChars;
        public double? FirstEnd;
        public int? FirstTokens;
        public string SpeedBasis;
        public double Duration;
        public double? First, FirstAny, Last, Speed, Overall;
        public int? Input, Output, Thinking, Answer;
        public Mark[] Points;
        public bool Ok {get {return Finished && !Canceled && string.IsNullOrEmpty(Error);}}
        public string MarkedModel { get {return Demo ? "离线演示" : Model;} }
        public string Source {get {return Demo ? "模拟数据" : Estimated ? "正文估算" : "接口用量";} }
        public static string Fmt(double? n, string digits, bool approx) {
            return n.HasValue ? (approx ? "≈" : "") + n.Value.ToString(digits, CultureInfo.InvariantCulture) : "—";
        }
        public string Rate { get { return Fmt(Speed, "0.0", SpeedEstimated); } }
        public bool ShowOverall { get {return Ok && !Speed.HasValue && Overall.HasValue;} }
        public string FullRate {get {return Fmt(Overall, "0.0", CountEstimated);}}
        public string Delay { get { return Fmt(First, "0", false); } }
        public string Elapsed { get { return (Duration / 1000).ToString("0.00", CultureInfo.InvariantCulture); } }
        public string OutputText { get { return Fmt(Output, "0", CountEstimated); } }
        public string Status { get {
            if (Canceled) return "已停止";
            if (!string.IsNullOrEmpty(Error)) return "失败";
            if (!Finished) return "接收中";
            if (Demo) return "演示";
            if (NonStream) return "非流式";
            if (!Speed.HasValue) return SpeedBasis;
            return SpeedEstimated ? "估算" : "完成";
        }}
    }

    // Group nearby reads in fixed windows anchored at each batch's first text.
    // This is independent of decimation of the on-screen graph. Keep Android in sync.
    internal class TextBatches
    {
        const double WindowMs=10, MinSpanMs=100;
        const int MinBatches=4;
        int count, beforeChars, beforeWeight, firstChars, firstWeight, maxChars, maxWeight;
        double anchor;
        double? firstEnd;
        int? firstTokens;
        bool firstMayIncludeThinking;

        public void Add(double ms, int chars, int weight, int oldChars, int oldWeight) {
            if (count==0 || ms-anchor>=WindowMs) {
                count++;
                anchor=ms;
                beforeChars=oldChars;
                beforeWeight=oldWeight;
            }
            if (count==1) {
                firstEnd=ms;
                firstChars=chars;
                firstWeight=weight;
                firstTokens=null; // A previous frame's count may no longer cover the whole first batch.
            }
            maxChars=Math.Max(maxChars,chars-beforeChars);
            maxWeight=Math.Max(maxWeight,weight-beforeWeight);
        }

        // Only a usage field on the frame that actually delivered the text is eligible.
        public void Confirm(int? tokens, bool mayIncludeThinking) {
            if (count==1 && tokens>0) {
                firstTokens=tokens;
                firstMayIncludeThinking=mayIncludeThinking;
            }
        }

        public void Measure(Report r, int weight) {
            r.Batches=count; r.FirstChars=firstChars; r.FirstEnd=firstEnd; r.MaxChars=maxChars;
            if (r.Canceled || !string.IsNullOrEmpty(r.Error)) { r.SpeedBasis="未完成"; return; }
            if (r.NonStream) { r.SpeedBasis="非流式"; return; }
            double span=(r.Last-firstEnd) ?? 0;
            if (!r.Estimated && firstTokens>0 && firstTokens<r.Answer &&
                !(firstMayIncludeThinking && r.Thinking>0)) r.FirstTokens=firstTokens;
            // The thresholds concern the evidence available on this client, not model speed.
            bool concentrated = maxWeight*3L>=weight || r.FirstTokens*3L>=r.Answer;
            if ((count>=MinBatches || r.Chars>=64) && concentrated) {r.SpeedBasis="集中返回"; return;}
            if (count<MinBatches || !(r.Answer>1)) {r.SpeedBasis="样本少"; return;}
            if (span<MinSpanMs) {r.SpeedBasis="时间短"; return;}
            r.SpeedEstimated=!r.FirstTokens.HasValue;
            r.SpeedBasis=r.SpeedEstimated ? "正文占比" : "用量差";
            // Keep character weights fractional until display. Never subtract one token per read.
            double remaining=r.FirstTokens.HasValue ? r.Answer.Value-r.FirstTokens.Value :
                r.Estimated ? (weight-firstWeight)/4.0 : (double)r.Answer.Value*(weight-firstWeight)/weight;
            r.Speed=remaining*1000.0/span;
        }
    }

    // Packet time is captured on read, before UTF-8/JSON decoding or UI dispatch.
    internal class Meter
    {
        public readonly object Gate = new object();
        readonly Stopwatch clock = new Stopwatch();
        readonly Report meta;
        readonly List<Mark> trace = new List<Mark>();
        readonly StringBuilder preview = new StringBuilder();
        int chars, ascii, other;
        readonly TextBatches batches=new TextBatches();
        public int CharCount {get {return chars;}}
        public void ConfirmCount(int? tokens, bool mayIncludeThinking=false) {batches.Confirm(tokens,mayIncludeThinking);}
        double? first, any, last;
        public bool NonStream, ReasoningSeen, ToolsSeen;
        public int? Input, Output, Thinking;
        public string Reason = "";
        public Meter(Config c, int id, int batch, int number) {
            Uri url=c.Demo ? null : c.Address(false);
            meta = new Report {Id=id, Batch=batch, Number=number, Model=c.Demo ? c.Model : Config.ModelId(c.Api,url,c.Model),
                Protocol=c.Api.ToString(), Effort=c.Effort, Host=c.Demo ? "离线" : url.Authority,
                Demo=c.Demo, Concurrency=c.Parallel, Limit=c.Limit};
        }
        // A server may return arbitrary text here. Only expose recognized codes in UI and CSV.
        public string FinishCode {
            get {
                string code=(Reason??"").Trim().ToUpperInvariant();
                switch(code) {
                    case "": case "STOP": case "END_TURN": case "STOP_SEQUENCE": case "COMPLETED":
                    case "LENGTH": case "MAX_TOKENS": case "MAX_OUTPUT_TOKENS":
                    case "SAFETY": case "RECITATION": case "CONTENT_FILTER": case "PROHIBITED_CONTENT":
                    case "BLOCKLIST": case "SPII": case "IMAGE_SAFETY": case "REFUSAL":
                    case "TOOL_CALLS": case "FUNCTION_CALL": case "TOOL_USE": case "MALFORMED_FUNCTION_CALL":
                    case "LANGUAGE": case "BLOCKED": case "OTHER": return code;
                    default: return "OTHER";
                }
            }
        }
        public string EmptyMessage() {
            string code=FinishCode, advice;
            switch(code) {
                case "LENGTH": case "MAX_TOKENS": case "MAX_OUTPUT_TOKENS":
                    advice="已达到输出上限。推理也可能占用额度，可缩短提示词或手动调高上限。";break;
                case "SAFETY": case "RECITATION": case "CONTENT_FILTER": case "PROHIBITED_CONTENT":
                case "BLOCKLIST": case "SPII": case "IMAGE_SAFETY": case "REFUSAL": case "BLOCKED":
                    advice="接口已拦截本次内容，请检查提示词和服务端限制。";break;
                case "TOOL_CALLS": case "FUNCTION_CALL": case "TOOL_USE": case "MALFORMED_FUNCTION_CALL":
                    advice="接口返回了工具调用，请使用支持纯文本回复的模型。";break;
                default:
                    if (ToolsSeen) advice="接口返回了工具调用，没有可测速的文本。";
                    else if (ReasoningSeen || Thinking>0) advice="只检测到推理，没有可测速的正文。请核对输出上限和模型设置。";
                    else if (meta.Protocol=="Chat" && meta.Host=="generativelanguage.googleapis.com")
                        advice="兼容接口没有给出可读取的正文。可切换到 Gemini 原生接口，查看更详细的返回信息。";
                    else advice="没有检测到可测速的文本。请核对模型和接口类型。";
                    break;
            }
            return "未收到正文 · 结束原因 "+(code=="" ? "未提供" : code)+"\n"+advice+
                (Output.HasValue ? "\n接口报告输出 "+Output+" token。" : "")+
                (Thinking.HasValue ? "  推理 "+Thinking+" token。" : "");
        }
        public void Start() {
            lock(Gate) { meta.Start = DateTime.Now; clock.Restart(); }
        }
        public double Time {get {return clock.Elapsed.TotalMilliseconds;}}
        public bool HasText {get {return chars > 0;}}
        public void Accept(string text, double ms, bool reasoning) {
            if (string.IsNullOrEmpty(text)) return;
            if (!NonStream && !any.HasValue) any = ms;
            if (reasoning) {ReasoningSeen = true; return;}
            if (!NonStream) {
                if (!first.HasValue) first = ms;
                last = ms;
            }
            int oldChars=chars, oldWeight=ascii+4*other;
            foreach (char c in text) {
                if (char.IsLowSurrogate(c)) continue;
                if (c < 128) ascii++; else other++;
                chars++;
            }
            if (!NonStream && chars>oldChars) batches.Add(ms,chars,ascii+4*other,oldChars,oldWeight);
            if (preview.Length < 6000) {
                int size = Math.Min(text.Length, 6000 - preview.Length);
                if (size > 0 && char.IsHighSurrogate(text[size-1])) size--;
                preview.Append(text,0,size);
            }
            var p = new Mark(ms, chars);
            if (trace.Count > 0 && trace[trace.Count-1].Ms == ms) trace[trace.Count-1] = p;
            else trace.Add(p);
            if (trace.Count >= 1600) {
                int at = 1;
                for (int i=2; i<trace.Count-1; i+=2) trace[at++] = trace[i];
                trace[at++] = trace[trace.Count-1];
                trace.RemoveRange(at,trace.Count-at);
            }
        }
        public Report Snapshot(bool done=false, string error=null, bool canceled=false, double? end=null) {
            lock (Gate) {
                var r = new Report {
                    Id=meta.Id, Batch=meta.Batch, Number=meta.Number, Start=meta.Start, Model=meta.Model, Protocol=meta.Protocol, Host=meta.Host,
                    Concurrency=meta.Concurrency, Limit=meta.Limit, Demo=meta.Demo, Finished=done, Canceled=canceled, Error=error,
                    Duration=end ?? Time, First=first, FirstAny=any, Last=last, Chars=chars, Input=Input, Thinking=Thinking,
                    Reason=FinishCode, Effort=meta.Effort,
                    NonStream=NonStream, Preview=preview.ToString() + (chars>6000 ? "\n…（预览已截断）" : ""), Points=trace.ToArray()
                };
                int? estimate = chars == 0 ? null : (int?)Math.Max(1, other + (ascii+3)/4);
                r.CountEstimated = !(done && (Output > 0 || (Output==0 && chars==0)));
                r.Output = r.CountEstimated ? estimate : Output;
                r.Estimated = r.CountEstimated || (ReasoningSeen && !Thinking.HasValue) || Output <= Thinking;
                r.Answer = chars==0 ? (int?)null : r.Estimated ? estimate : Output - (Thinking ?? 0);
                bool valid = !canceled && string.IsNullOrEmpty(error);
                if (valid && r.Duration > 0) r.Overall = r.Output * 1000.0 / r.Duration;
                batches.Measure(r,ascii+4*other);
                string detail="共 "+r.Batches+" 批，首批 "+r.FirstChars+" 字符";
                if (!valid) r.Note = canceled ? "已取消，部分输出不参与统计。" : error;
                else if (!done && chars == 0) r.Note = ReasoningSeen ? "正在推理，等待正文…" : "等待首字…";
                else if (!done) r.Note = r.Speed.HasValue ? "接收中，实时速度为估算值。" : "正在收集正文到达时间，"+detail+"。";
                else if (NonStream) r.Note = "一次性返回全文，只计算端到端速度。";
                else if (!r.Speed.HasValue) r.Note=(r.SpeedBasis=="集中返回" ? "正文集中返回" :
                    r.SpeedBasis=="时间短" ? "接收间隔过短" : "正文样本不足")+"（"+detail+"），仅显示端到端速度。";
                else r.Note=detail+"。"+(r.SpeedEstimated ? "生成速度按首批后的正文占比估算。" : "生成速度已扣除首批的 "+r.FirstTokens+" 个 token。");
                if (r.Ok && (r.Reason=="MAX_TOKENS" || r.Reason=="MAX_OUTPUT_TOKENS" || r.Reason=="LENGTH"))
                    r.Note="已达上限，正文可能截断。"+r.Note;
                return r;
            }
        }
    }

    internal class Summary
    {
        public int Completed, Success, Valid;
        public bool Estimated, TotalEstimated;
        public double? Mean, P95, Throughput;
        public static Summary For(IEnumerable<Report> results, double elapsedMs) {
            var reports = results.ToArray();
            var ok = reports.Where(r=>r.Ok).ToArray();
            var delays = ok.Where(r=>r.First.HasValue).Select(r=>r.First.Value).OrderBy(x=>x).ToArray();
            var rates = ok.Where(r=>r.Speed.HasValue).ToArray();
            return new Summary {
                Completed=reports.Length, Success=ok.Length, Valid=rates.Length, Estimated=rates.Any(r=>r.SpeedEstimated),
                TotalEstimated=ok.Any(r=>r.CountEstimated), Mean=rates.Select(r=>r.Speed).Average(),
                P95=delays.Length==0 ? null : (double?)delays[(int)Math.Ceiling(delays.Length * 0.95)-1],
                Throughput=elapsedMs<=0 || ok.Length==0 ? null : (double?)ok.Sum(r=>(double)(r.Output??0)) * 1000 / elapsedMs
            };
        }
    }
}
