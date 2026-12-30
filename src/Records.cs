using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Microsoft.Win32;

namespace TokenMeter
{
    internal partial class Dashboard
    {
        void SwitchTab(bool preview) {
            previewMode=preview;
            foreach (string id in new[]{"TextTab","ChartTab"}) {
                bool on=(id=="TextTab")==preview;
                Btn(id).Foreground=ColorBrush(on ? "#00766B" : "#637985");
                Btn(id).Background=on ? Brushes.White : Brushes.Transparent;
                Btn(id).FontWeight=on ? FontWeights.DemiBold : FontWeights.Normal;
            }
            Present(displayed);
        }

        internal void Present(Report r) {
            bool same=r!=null && displayed!=null && r.Id==displayed.Id;
            displayed=r;
            plot.Value=r; plot.InvalidateVisual();
            var current=Txt("Current");
            bool failure=r!=null && !string.IsNullOrEmpty(r.Error);
            bool overall=r!=null && r.ShowOverall;
            const string endHint="总输出 token ÷ 请求总耗时，包含首字等待。";
            string rateHint=overall ? r.Note : "按首批之后的正文量和接收间隔计算。≈ 表示估算。";
            Txt("PrimaryLabel").Text=overall ? "端到端速度" : "生成速度";
            Txt("SecondaryLabel").Text=overall ? "生成速度" : "端到端速度";
            Get<Border>("PrimaryCard").ToolTip=overall ? endHint : rateHint;
            Get<Border>("SecondaryCard").ToolTip=overall ? rateHint : endHint;
            Txt("Speed").Text=r==null ? "—" : overall ? r.FullRate : r.Rate;
            Txt("TTFT").Text=r==null ? "—" : r.Delay;
            Txt("Time").Text=r==null ? "—" : r.Elapsed;
            Txt("Full").Text=r==null ? "—" : overall ? r.Rate : r.FullRate;
            Txt("Input").Text=r==null ? "—" : Report.Fmt(r.Input,"0",false);
            Txt("Output").Text=r==null ? "—" : r.OutputText;
            Txt("Think").Text=r==null ? "—" : Report.Fmt(r.Thinking,"0",false);
            Txt("Source").Text=r==null ? "优先使用接口用量" : failure||r.Canceled ? "不参与统计" : r.Chars==0 ? "等待正文" : r.Source;
            current.Text=r==null ? (previewMode?"正文预览":"累计正文字符数") :
                "#"+r.Id+"   "+(r.Demo?"":r.Host+"   ·   ")+r.MarkedModel+
                (string.IsNullOrEmpty(r.Effort) ? "" : "   ·   推理 "+r.Effort)+"   ·   "+r.Chars+" 字符";
            current.ToolTip=r==null ? null : r.Host+"  ·  "+r.Protocol+"  ·  第 "+r.Batch+" 轮，第 "+r.Number+" 次" +
                (string.IsNullOrEmpty(r.Effort) ? "" : "\n请求推理强度  "+r.Effort) +
                (string.IsNullOrEmpty(r.Reason) ? "" : "\n结束原因  "+r.Reason) +
                "\n首段内容（含推理）  "+Report.Fmt(r.FirstAny,"0",false)+" ms"+
                "\n正文  "+Report.Fmt(r.Answer,"0",r.Estimated)+" token"+
                (r.Batches==0 ? "" : "\n正文 "+r.Batches+" 批，首批 "+r.FirstChars+" 字符，最大批 "+r.MaxChars+" 字符"+
                "\n首批结束 "+Report.Fmt(r.FirstEnd,"0",false)+" ms，末段正文 "+Report.Fmt(r.Last,"0",false)+" ms");
            Btn("Follow").Visibility=Show(!follow && active.Count>0);
            var preview=Get<TextBox>("Preview");
            bool showText=previewMode && r!=null && r.Chars!=0;
            preview.Visibility=Show(showText);
            if (showText) {
                preview.Text=r.Preview;
                if (!r.Finished) preview.ScrollToEnd(); else if (!same) preview.ScrollToHome();
            } else preview.Clear();
            Get<Border>("Problem").Visibility=Show(failure && !showText);
            Get<TextBox>("ProblemText").Text=failure ? r.Error : "";
            bool empty=r==null || r.Chars==0;
            Get<Grid>("Graph").Visibility=Show(!previewMode && !failure);
            Get<StackPanel>("Empty").Visibility=Show(empty && !failure);
            Txt("EmptyText").Text=r==null ? previewMode ? "这里会显示模型返回的正文" : "开始测试后显示接收曲线" : r.Note;
            string note=r==null || empty || failure ? "" : r.Note;
            if (r!=null && r.Demo) note="离线模拟数据，仅用于体验。";
            Txt("Hint").Text=note; Txt("Hint").Visibility=Show(!string.IsNullOrEmpty(note));
            Txt("Hint").ToolTip=note;
            Txt("Hint").Foreground=ColorBrush(overall ? "#98601B" : "#607681");
        }

        void Table(Grid row,Report r) {
            bool head=r==null;
            string[] values=head ? new[]{"编号","模型","首字 ms","生成 tok/s","总耗时 s","输出","状态"} :
                new[]{"#"+r.Id,r.MarkedModel,r.Delay,r.Rate,r.Elapsed,r.OutputText,r.Status};
            double[] widths={.66,2.05,.94,1.15,1.02,.9,.94};
            row.Tag=r;row.Height=head ? 29 : 40;
            for (int i=0;i<values.Length;i++) {
                row.ColumnDefinitions.Add(new ColumnDefinition{Width=new GridLength(widths[i],GridUnitType.Star)});
                string color=head?"#627685": i==3?"#00776B":"#31495A";
                var t=new TextBlock {
                    Text=values[i],FontSize=head?11.5:12.5,Foreground=ColorBrush(color),
                    VerticalAlignment=VerticalAlignment.Center,TextTrimming=TextTrimming.CharacterEllipsis,
                    HorizontalAlignment=i==1? HorizontalAlignment.Stretch:HorizontalAlignment.Center,
                    Margin=new Thickness(i==1 ? 4 : 0,0,0,0)
                };
                if (i==3 && !head) t.FontWeight=FontWeights.DemiBold;
                UIElement el=t;
                if (!head && i==6) {
                    bool warn=r.Estimated || !r.Speed.HasValue || r.Canceled;
                    t.Foreground=ColorBrush(r.Demo?"#4773A9":!r.Ok&&!r.Canceled?"#B7482E":warn?"#956420":"#007565");
                    t.FontSize=11.5;
                    el=new Border {
                        Background=ColorBrush(r.Demo?"#EAF2FE":!r.Ok&&!r.Canceled?"#FFECE5":warn?"#FEF3E0":"#DDF4EC"),
                        Padding=new Thickness(8,2,8,2),CornerRadius=new CornerRadius(9),
                        VerticalAlignment=VerticalAlignment.Center,HorizontalAlignment=HorizontalAlignment.Center,Child=t
                    };
                }
                Grid.SetColumn(el,i);
                row.Children.Add(el);
            }
            if (!head) {
                row.ToolTip=r.Start.ToString("HH:mm:ss")+"   "+r.Host+"   ·   "+r.MarkedModel+
                    "\n第 "+r.Batch+" 轮  /  第 "+r.Number+" 次   ·   "+r.Source+
                    (string.IsNullOrEmpty(r.Note)?"":"\n"+r.Note);
            }
        }
        internal void AddHistory(Report r) {
            history.Add(r);
            var grid=new Grid();
            Table(grid,r);
            selecting=true;
            list.Items.Insert(0,grid);
            if (follow) list.ScrollIntoView(grid);
            selecting=false;
            Txt("Total").Text=history.Count.ToString();
            Txt("HistoryHint").Visibility=Visibility.Collapsed;
        }
        internal void ResetHistory() {
            list.Items.Clear();history.Clear();recent.Clear();
            seq=batch=0; follow=true;
            Get<Border>("StatsBar").Visibility=Visibility.Collapsed;
            Txt("Total").Text="0";Txt("HistoryHint").Visibility=Visibility.Visible;
            Btn("Clear").IsEnabled=Btn("Export").IsEnabled=false;
            State("等待测试","#90A6B5"); HideNotice();
            Present(null);
        }
        void ExportCsv() {
            var dialog=new SaveFileDialog {Title="导出测速记录", Filter="CSV 文件 (*.csv)|*.csv",DefaultExt=".csv",
                FileName="TokenMeter-"+DateTime.Now.ToString("yyyyMMdd-HHmmss")+".csv"};
            if (dialog.ShowDialog(Win)!=true) return;
            try {
                Csv.Save(dialog.FileName,history);
                State("已导出 "+history.Count+" 条","#008876");
            } catch(IOException) {Warn("文件写入失败，请检查文件是否正在使用，或选择其他目录。");}
            catch(UnauthorizedAccessException) {Warn("没有权限写入该文件，请更换保存位置。");}
        }
    }

    internal static class Csv
    {
        static string Escape(object o) {
            if (o==null) return "";
            if (o is double) return ((double)o).ToString("0.###",CultureInfo.InvariantCulture);
            string s=o.ToString().Replace('\r',' ').Replace('\n',' ').Replace('\t',' ');
            if (!(o is string)) return s;
            string t=s.TrimStart();
            if (t.Length>0 && "=+-@＝＋－＠".IndexOf(t[0])>=0) s="'"+s;
            return "\""+s.Replace("\"","\"\"")+"\"";
        }
        public static void Save(string path,IEnumerable<Report> runs) {
            using (var output=new StreamWriter(path,false,new UTF8Encoding(true))) {
                output.WriteLine("编号,开始时间,批次,批内序号,并发,接口,主机,模型,输出上限,状态,模拟,首段含推理_ms,首字_ms,末字_ms,总耗时_ms,生成_tok_s,端到端_tok_s,输入_token,输出_token,推理_token,正文_token,正文字符,正文估算,输出估算,非流式,正文批数,首批字符,最大批字符,首批末_ms,首批正文_token,生成速度估算,生成速度依据,结束原因,请求推理强度");
                foreach(var r in runs.OrderBy(x=>x.Id)) {
                    object[] fields={r.Id,r.Start.ToString("yyyy-MM-dd HH:mm:ss.fff"),r.Batch,r.Number,r.Concurrency,r.Protocol,r.Host,
                        r.Model,r.Limit,r.Status,r.Demo,r.FirstAny,r.First,r.Last,r.Duration,r.Speed,r.Overall,r.Input,r.Output,r.Thinking,
                        r.Answer,r.Chars,r.Estimated,r.CountEstimated,r.NonStream,r.Batches,r.FirstChars,r.MaxChars,r.FirstEnd,
                        r.FirstTokens,r.Speed.HasValue ? (bool?)r.SpeedEstimated : null,r.SpeedBasis,r.Reason,r.Effort};
                    output.WriteLine(string.Join(",",fields.Select(Escape)));
                }
            }
        }
    }
}
