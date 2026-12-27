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
        public string Model, Host, Protocol, Preview, Error, Reason, Note;
        public bool Demo, Finished, Canceled, Estimated, CountEstimated, NonStream;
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
        public string Rate { get { return Fmt(Speed, "0.0", Estimated); } }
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
            if (!Speed.HasValue) return "样本少";
            return Estimated ? "估算" : "完成";
        }}
    }

    // Packet time is captured on read, before UTF-8/JSON decoding or UI dispatch.
    internal class Meter
    {
        public readonly object Gate = new object();
        readonly Stopwatch clock = new Stopwatch();
        readonly Report meta;
        readonly List<Mark> trace = new List<Mark>();
        readonly StringBuilder preview = new StringBuilder();
        int chars, ascii, other, arrivals;
        double? first, any, last;
        public bool NonStream, ReasoningSeen;
        public int? Input, Output, Thinking;
        public string Reason = "";
        public Meter(Config c, int id, int batch, int number) {
            meta = new Report {Id=id, Batch=batch, Number=number, Model=c.Model, Protocol=c.Api.ToString(),
                Host=c.Demo ? "离线" : c.Address(false).Authority, Demo=c.Demo, Concurrency=c.Parallel, Limit=c.Limit};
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
                if (last != ms) arrivals++;
                last = ms;
            }
            foreach (char c in text) {
                if (char.IsLowSurrogate(c)) continue;
                if (c < 128) ascii++; else other++;
                chars++;
            }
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
                    Duration=end ?? Time, First=first, FirstAny=any, Last=last, Chars=chars, Input=Input, Thinking=Thinking, Reason=Reason,
                    NonStream=NonStream, Preview=preview.ToString() + (chars>6000 ? "\n…（预览已截断）" : ""), Points=trace.ToArray()
                };
                int? estimate = chars == 0 ? null : (int?)Math.Max(1, other + (ascii+3)/4);
                r.CountEstimated = !(done && Output > 0);
                r.Output = r.CountEstimated ? estimate : Output;
                r.Estimated = r.CountEstimated || (ReasoningSeen && !Thinking.HasValue) || Output <= Thinking;
                r.Answer = r.Estimated ? estimate : Output - (Thinking ?? 0);
                bool valid = !canceled && string.IsNullOrEmpty(error);
                if (valid && r.Duration > 0) r.Overall = r.Output * 1000.0 / r.Duration;
                if (valid && arrivals >= 2 && last-first >= 1.0 && r.Answer > 1)
                    r.Speed = (r.Answer - 1) * 1000.0 / (last-first);
                if (!valid) r.Note = canceled ? "已取消，部分输出不参与统计。" : error;
                else if (!done && chars == 0) r.Note = ReasoningSeen ? "正在推理，等待正文…" : "等待首字…";
                else if (NonStream) r.Note = "一次性返回全文，只计算端到端速度。";
                else if (done && !r.Speed.HasValue) r.Note = "正文分批不足或间隔过短，无法测量生成速度。";
                else if (r.Estimated) r.Note = done ? "正文 token 用量不完整，带 ≈ 的数值是估算。" : "接收中，实时速度为估算值。";
                else r.Note = "";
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
                Completed=reports.Length, Success=ok.Length, Valid=rates.Length, Estimated=rates.Any(r=>r.Estimated),
                TotalEstimated=ok.Any(r=>r.CountEstimated), Mean=rates.Select(r=>r.Speed).Average(),
                P95=delays.Length==0 ? null : (double?)delays[(int)Math.Ceiling(delays.Length * 0.95)-1],
                Throughput=elapsedMs<=0 || ok.Length==0 ? null : (double?)ok.Sum(r=>(double)(r.Output??0)) * 1000 / elapsedMs
            };
        }
    }
}
