using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Threading;
using System.Diagnostics;

[assembly: AssemblyTitle("TokenMeter · API 速度测试")]
[assembly: AssemblyProduct("TokenMeter")]
[assembly: AssemblyVersion("1.0.0.0")]
[assembly: System.Runtime.Versioning.TargetFramework(".NETFramework,Version=v4.8")]

namespace TokenMeter
{
    internal partial class Dashboard
    {
        public readonly Window Win;
        readonly Plot plot=new Plot();
        readonly DispatcherTimer timer=new DispatcherTimer {Interval=TimeSpan.FromMilliseconds(100)};
        readonly List<Meter> active=new List<Meter>();
        readonly List<Report> recent=new List<Report>();
        readonly List<Report> history=new List<Report>();
        internal Report displayed;
        TextBox addr, count, limit, parallel, prompt;
        ComboBox protocol, model;
        PasswordBox key;
        string keyOrigin;
        ListBox list;
        bool previewMode, follow=true, closing, selecting, includeUsage=true;
        int seq, batch, next, timeout=120, limitStyle, oldApi;
        CancellationTokenSource stop;
        readonly Stopwatch elapsed = new Stopwatch();

        public T Get<T>(string name) where T:class {return (T)Win.FindName(name);}
        TextBlock Txt(string name) {return Get<TextBlock>(name);}
        Button Btn(string name) {return Get<Button>(name);}
        static SolidColorBrush ColorBrush(string color) {
            var b=(SolidColorBrush)new BrushConverter().ConvertFromString(color); b.Freeze(); return b;
        }
        static Visibility Show(bool yes) {return yes ? Visibility.Visible : Visibility.Collapsed;}
        static int Number(string s,int low,int high,string label) {
            int n;
            if(!int.TryParse(s.Trim(),NumberStyles.None,CultureInfo.InvariantCulture,out n)|| n<low || n>high)
                throw new ArgumentException(label+"应为 "+low+" 至 "+high+" 之间的整数。");
            return n;
        }
        public Dashboard() {
            using (var stream=Assembly.GetExecutingAssembly().GetManifestResourceStream("Window.xaml"))
                Win=(Window)XamlReader.Load(stream);
            Win.Width=Math.Max(Win.MinWidth, Math.Min(Win.Width,SystemParameters.WorkArea.Width-28));
            Win.Height=Math.Max(Win.MinHeight,Math.Min(Win.Height,SystemParameters.WorkArea.Height-20));
            if (SystemParameters.WorkArea.Height<Win.MinHeight || SystemParameters.WorkArea.Width<Win.MinWidth)
                Win.WindowState=WindowState.Maximized;
            Win.Closing+=(s,e)=>{closing=true;timer.Stop();Cancel();};
            Get<Grid>("Graph").Children.Add(plot);
            protocol=Get<ComboBox>("Protocol");
            model=Get<ComboBox>("Model");
            addr=Get<TextBox>("Addr");
            limit=Get<TextBox>("Limit");
            count=Get<TextBox>("Count");
            parallel=Get<TextBox>("Parallel");
            prompt=Get<TextBox>("Prompt");
            key=Get<PasswordBox>("Key");
            list=Get<ListBox>("History");
            prompt.Text=Config.StandardPrompt;
            Table(Get<Grid>("TableHead"),null);
            list.SelectionChanged+=(s,e)=>{
                if (selecting || list.SelectedItem==null) return;
                follow=false;
                Present((Report)((Grid)list.SelectedItem).Tag);
            };
            key.PasswordChanged+=(s,e)=>{
                using (var secure=key.SecurePassword) {
                    Txt("KeyTip").Visibility=Show(secure.Length==0);
                    keyOrigin=secure.Length==0 ? null : Origin(addr.Text);
                }
            };
            protocol.SelectionChanged+=(s,e)=>{
                int now=protocol.SelectedIndex;
                if (now<0) return;
                bool reset = Config.Defaults[oldApi]==addr.Text.Trim().TrimEnd('/') && Config.Defaults[now]!=Config.Defaults[oldApi];
                if (reset) {
                    key.Clear(); model.Text="";
                    addr.Text=Config.Defaults[now];
                } else if (now<2 && oldApi<2) {
                    string value=addr.Text.TrimEnd('/');
                    foreach (var suf in new[]{"/chat/completions","/responses"})
                        if (value.EndsWith(suf,StringComparison.OrdinalIgnoreCase))
                            addr.Text=value.Substring(0,value.Length-suf.Length);
                }
                oldApi=now;
                HideNotice();
            };
            addr.TextChanged+=(s,e)=>{
                var current=Origin(addr.Text);
                if (current!=null && keyOrigin!=null && current!=keyOrigin) {
                    key.Clear();
                    Warn("服务地址已更换，已清除旧密钥。请填写新服务的 API Key，免密服务可留空。");
                }
                if (model.ItemsSource!=null) {
                    string previous=model.Text;
                    model.ItemsSource=null; model.Text=previous;
                }
            };
            model.AddHandler(TextBoxBase.TextChangedEvent, new TextChangedEventHandler((s,e)=>
                Txt("ModelTip").Visibility=Show(string.IsNullOrEmpty(((TextBox)e.OriginalSource).Text))));
            count.TextChanged+=(s,e)=>UpdateCost();
            limit.TextChanged+=(s,e)=>UpdateCost();
            Btn("Go").Click+=async (s,e)=>{if (stop!=null) Cancel(); else await Begin(false);};
            Btn("DemoBtn").Click+=async(s,e)=>await Begin(true);
            Btn("HelpBtn").Click+=(s,e)=>ShowHelp();
            Btn("Fetch").Click+=async(s,e)=>await GetModels();
            Btn("ResetPrompt").Click+=(s,e)=>prompt.Text=Config.StandardPrompt;
            Btn("OptionsBtn").Click+=(s,e)=>ShowOptions();
            Btn("Dismiss").Click+=(s,e)=>HideNotice();
            Btn("ChartTab").Click+=(s,e)=>SwitchTab(false);
            Btn("TextTab").Click+=(s,e)=>SwitchTab(true);
            Btn("Export").Click+=(s,e)=>ExportCsv();
            Btn("Clear").Click+=(s,e)=>{
                if (MessageBox.Show(Win,"清空本次打开软件以来的全部测速记录？已导出的文件会保留。","清空记录",
                    MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)==MessageBoxResult.Yes) ResetHistory();
            };
            Btn("Follow").Click+=(s,e)=>{follow=true;list.SelectedIndex=-1;Tick();};
            timer.Tick+=(s,e)=>Tick();
            UpdateCost();
        }

        static string Origin(string address) {
            Uri uri;
            return Uri.TryCreate(address.Trim(),UriKind.Absolute,out uri) &&
                (uri.Scheme=="http" || uri.Scheme=="https") ? uri.GetLeftPart(UriPartial.Authority) : null;
        }
        void Cancel() {
            if (stop==null || stop.IsCancellationRequested) return;
            var cts=stop;
            Btn("Go").IsEnabled=false;
            State("正在停止","#CB7647");
            cts.Cancel();
        }
        void State(string label,string color) {
            Txt("StateText").Text=label;
            Get<System.Windows.Shapes.Ellipse>("StateDot").Fill=ColorBrush(color);
        }
        void Warn(string text) {Txt("Notice").Text=text; Get<Border>("NoticeBar").Visibility=Visibility.Visible;}
        void HideNotice() {Get<Border>("NoticeBar").Visibility=Visibility.Collapsed;}
        void UpdateCost() {
            int n,k;
            Txt("Cost").Text=int.TryParse(count.Text,out n) && n>=1 && n<=100 && int.TryParse(limit.Text,out k) && k>=16 && k<=131072 ?
                string.Format("共 {0} 次，最多输出 {1:N0} token，可能计费",n,n*k) : "实际费用按服务商计费规则计算";
        }
        void Busy(bool busy) {
            Get<StackPanel>("Settings").IsEnabled=Btn("DemoBtn").IsEnabled=!busy;
            Btn("Clear").IsEnabled=Btn("Export").IsEnabled=!busy && history.Count>0;
            var go=Btn("Go");
            go.Background=ColorBrush(busy ? "#B44939" : "#007D70");
            go.IsEnabled=true;
            Txt("GoText").Text=busy ? "停止" : "开始测速";
            Get<System.Windows.Shapes.Path>("GoIcon").Data=Geometry.Parse(busy ? "M0,0 L11,0 11,11 0,11 Z" : "M0,0 L0,13 11,6.5 Z");
            if (!busy) {
                UpdateCost();
                Btn("Follow").Visibility=Visibility.Collapsed;
            }
        }
        Config Read(bool listOnly) {
            var c=new Config {
                Api=(Api)protocol.SelectedIndex, Model=model.Text.Trim(), Base=addr.Text.Trim(), Prompt=prompt.Text,
                Key=key.Password.Trim(), Timeout=timeout, LimitStyle=limitStyle, IncludeUsage=includeUsage
            };
            var uri=c.Address(listOnly);
            if (!listOnly) {
                c.Count=Number(count.Text,1,100,"总次数");
                c.Parallel=Number(parallel.Text,1,8,"并发数");
                if (c.Parallel>c.Count) throw new ArgumentException("并发数不能超过总次数。");
                c.Limit=Number(limit.Text,16,131072,"输出上限");
            }
            if (!string.IsNullOrEmpty(c.Key) && uri.Scheme=="http" && !uri.IsLoopback &&
                MessageBox.Show(Win,"将通过明文 HTTP 向 "+uri.Authority+" 发送密钥。仅在信任该网络和服务时继续。","确认接口地址",
                    MessageBoxButton.YesNo,MessageBoxImage.Warning,MessageBoxResult.No)!=MessageBoxResult.Yes) return null;
            if (!listOnly && (c.Count>10 || c.Limit*c.Count>16384) &&
                MessageBox.Show(Win,"即将向 "+uri.Authority+" 发送 "+c.Count+" 次请求，最多输出 "+
                    (c.Limit*c.Count).ToString("N0")+" token，可能产生较高费用。继续吗？","确认批量测速",
                    MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)!=MessageBoxResult.Yes) return null;
            return c;
        }
        internal async Task GetModels() {
            if (stop!=null) return;
            HideNotice();
            Config c;
            try {c=Read(true);} catch(ArgumentException ex) {Warn(ex.Message);return;}
            if (c==null) return;
            stop=new CancellationTokenSource();
            Busy(true);
            State("正在获取模型","#008776");
            string[] items=null;
            try {
                var token=stop.Token;
                items=await Task.Run(()=>Client.Models(c,token));
                State("已获取 "+items.Length+" 个模型","#008776");
            } catch (OperationCanceledException) {State("已停止","#8194A0");}
            catch (Exception ex) {Warn(Client.Friendly(ex,c.Key));State("获取失败","#BB4932");}
            finally {
                c.Key=null; stop.Dispose();stop=null;
                Busy(false);
            }
            if (items!=null && !closing) {
                string prior=model.Text;
                model.ItemsSource=items;
                model.Text=prior;
                model.Focus(); model.IsDropDownOpen=true;
            }
        }

        internal async Task Begin(bool demo) {
            if (stop!=null) return;
            HideNotice();
            Config c;
            try {c=demo ? new Config {Api=Api.Chat,Model="demo",Demo=true,Limit=128} : Read(false);}
            catch (ArgumentException ex) {Warn(ex.Message);return;}
            if (c==null) return;
            stop=new CancellationTokenSource();
            Busy(true);
            list.SelectedIndex=-1;
            follow=true;
            batch++;next=0;recent.Clear();
            Get<Border>("StatsBar").Visibility=Visibility.Collapsed;
            State(demo ? "离线演示 · 无请求" : "正在测试","#008876");
            elapsed.Restart();
            timer.Start();
            Txt("Cost").Text=demo ? "本地模拟，无网络请求和费用" : c.Address(false).Authority+"  ·  "+c.Count+" 次请求";
            try {
                var jobs=Enumerable.Range(0,c.Parallel).Select(i=>Worker(c,stop.Token)).ToArray();
                Tick();
                await Task.WhenAll(jobs);
                elapsed.Stop();
                var sums=Summary.For(recent,elapsed.Elapsed.TotalMilliseconds);
                ShowSummary(c,sums);
                if (stop.IsCancellationRequested) State("已停止","#BC7B35");
                else if (demo) State("演示完成","#008876");
                else State("成功 "+sums.Success+" / "+c.Count,sums.Success==c.Count?"#008876":"#B04B32");
            } catch (Exception ex) {
                Warn(Client.Friendly(ex,c.Key)); State("测试异常","#B04B32");
            } finally {
                timer.Stop(); c.Key=null;
                stop.Dispose(); stop=null;
                active.Clear();Busy(false);
                if (follow && list.Items.Count>0) list.SelectedIndex=0;
            }
        }
        async Task Worker(Config c,CancellationToken token) {
            while(next<c.Count && !token.IsCancellationRequested && !closing) {
                var meter=new Meter(c,++seq,batch,++next);
                active.Add(meter);
                var report=await Task.Run(()=>Client.Run(c,meter,token));
                active.Remove(meter);
                recent.Add(report);
                AddHistory(report);
                if (follow) Present(report);
                if (!c.Demo && !token.IsCancellationRequested)
                    State("已完成 "+recent.Count+" / "+c.Count,"#008876");
            }
        }
        void Tick() {
            if (follow && active.Count>0) Present(active[0].Snapshot());
        }
        void ShowSummary(Config c, Summary s) {
            Get<Border>("StatsBar").Visibility=Show(c.Count>1);
            string mean=Report.Fmt(s.Mean,"0.0",s.Estimated);
            var bar=Txt("Stats");
            bar.Text=string.Format("本轮 {0}/{1} 成功    ·    均速 {2} tok/s    ·    首字 P95 {3} ms    ·    总吞吐 {4} tok/s",
                s.Success,c.Count,mean,Report.Fmt(s.P95,"0",false),Report.Fmt(s.Throughput,"0.0",s.TotalEstimated));
            bar.ToolTip="最近一轮，共结束 "+s.Completed+" 次，有效速度样本 "+s.Valid+" 次。总吞吐按整轮实际耗时计算。";
        }
    }

    internal static class Program
    {
        [STAThread]
        public static void Main() {
            Client.Init();
            var app=new Application();
            try {
                var dashboard=new Dashboard();
                app.Run(dashboard.Win);
            } catch (Exception ex) {
                MessageBox.Show("应用运行异常，请检查系统是否支持 .NET Framework 4.8。\n"+ex.GetBaseException().GetType().Name,
                    "TokenMeter",MessageBoxButton.OK,MessageBoxImage.Warning);
            }
        }
    }
}
