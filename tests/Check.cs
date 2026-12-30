using System;
using System.IO;
using System.Text;
using System.Net;
using System.Net.Sockets;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using System.Threading;
using System.Threading.Tasks;
using System.Diagnostics;
using System.Collections.Generic;
using System.Linq;

namespace TokenMeter
{
    internal partial class Check
    {
        static int number;
        static void Assert(bool condition,string description) {
            if (!condition) throw new Exception("FAILED: "+description);
            number++; Console.WriteLine("OK "+number+" "+description);
        }
        static void Render(Dashboard d,int w,int h,string id) {
            var element=(FrameworkElement)d.Win.Content;
            element.Width=w;element.Height=h;
            var size=new Size(w,h);
            element.Measure(size);element.Arrange(new Rect(size));element.UpdateLayout();
            Dispatcher.CurrentDispatcher.Invoke(()=>{}, DispatcherPriority.ApplicationIdle);
            element.UpdateLayout();
            var bmp=new RenderTargetBitmap(w,h,96,96,PixelFormats.Pbgra32);
            bmp.Render(element);
            var enc=new PngBitmapEncoder();
            enc.Frames.Add(BitmapFrame.Create(bmp));
            using(var file=File.Create("build/"+id+".png")) enc.Save(file);
        }
        static void WaitFor(Task job) {
            var frame=new DispatcherFrame();
            var t=new DispatcherTimer {Interval=TimeSpan.FromMilliseconds(10)};
            t.Tick+=(s,e)=>{if (job.IsCompleted) frame.Continue=false;};
            t.Start();Dispatcher.PushFrame(frame);t.Stop();
            job.GetAwaiter().GetResult();
        }
        static void UI() {
            var app=new Application {ShutdownMode=ShutdownMode.OnExplicitShutdown};
            SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext(Dispatcher.CurrentDispatcher));
            var d=new Dashboard();
            Render(d,1144,767,"start");
            var burst=BurstExample();
            d.Get<TextBox>("Addr").Text="https://example.invalid/api/v1";
            d.Get<ComboBox>("Model").Text=burst.Model;
            d.Get<TextBox>("Limit").Text=burst.Limit.ToString();
            d.Get<TextBlock>("StateText").Text="模拟回放";
            d.AddHistory(burst);
            d.Present(burst);
            d.Get<Button>("Clear").IsEnabled=d.Get<Button>("Export").IsEnabled=true;
            Assert(d.Get<TextBlock>("PrimaryLabel").Text=="端到端速度" && d.Get<TextBlock>("Speed").Text=="34.0" &&
                d.Get<TextBlock>("Full").Text=="—" && d.Get<TextBlock>("Hint").Text.Contains("集中返回"),
                "fallback shows the correct title, value and reason");
            Render(d,1144,767,"burst");
            Render(d,954,575,"burst-compact");
            d.ResetHistory();
            var empty=EmptyExample();
            d.Get<TextBox>("Addr").Text=Hydrogen().Base;
            d.Get<ComboBox>("Model").Text=Hydrogen().Model;
            d.Get<TextBox>("Limit").Text="5120";
            d.AddHistory(empty);
            d.Present(empty);
            Assert(d.Get<TextBox>("ProblemText").Text.Contains("LENGTH") && d.Get<TextBlock>("Output").Text=="0" &&
                d.Get<TextBlock>("Speed").Text=="—","empty response UI keeps reported zero and shows the reason");
            Render(d,1144,767,"empty");
            d.ResetHistory();
            d.Get<TextBox>("Addr").Text=Config.Defaults[0];
            d.Get<TextBox>("Limit").Text="512";
            d.Get<ComboBox>("Model").Text="";
            var job=d.Begin(true);
            WaitFor(job);
            Assert(d.displayed.Demo && d.displayed.Speed>0 && d.displayed.Output==128,"offline demo goes through real UI and decoder");
            Render(d,1144,767,"result");
            Render(d,954,575,"compact");
            var addr=d.Get<TextBox>("Addr");
            var count=d.Get<TextBox>("Count");
            var parallel=d.Get<TextBox>("Parallel");
            var model=d.Get<ComboBox>("Model");
            WaitFor(d.Begin(false));
            Assert(d.Get<Border>("NoticeBar").IsVisible || d.Get<Border>("NoticeBar").Visibility==Visibility.Visible,"no network when missing model");
            d.Get<ComboBox>("Protocol").SelectedIndex=2;
            Assert(addr.Text==Config.Defaults[2],"protocol switches to Claude URL");
            d.Get<ComboBox>("Protocol").SelectedIndex=0;
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream,"application/json");
                LocalServer.Write(stream,"{\"data\":[{\"id\":\"local-model-A\"},{\"id\":\"local-model-B\"}]}");
            })) {
                addr.Text=server.Url;
                WaitFor(d.GetModels());
                model.IsDropDownOpen=false;
                model.SelectedIndex=1;
                Assert(model.Text=="local-model-B" && model.Items.Count==2,"model list UI and selection");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);
                for(int i=0;i<6;i++){LocalServer.Write(stream,A);Thread.Sleep(55);}
                LocalServer.Write(stream,A+EndChat);
            })) {
                addr.Text=server.Url;
                count.Text="5";parallel.Text="2";
                model.Text="fast-local-1";
                d.Get<PasswordBox>("Key").Password="fake-only-not-real";
                var batch=d.Begin(false);
                Render(d,1144,767,"active");
                WaitFor(batch);
                Assert(server.Requests.Count==5 && server.Peak==2,"five requests from UI with concurrency two");
                Assert(server.Requests.All(x=>x.Contains("\"model\":\"fast-local-1\"")) && d.displayed.Ok && d.displayed.Speed>0 &&
                    d.Get<TextBlock>("PrimaryLabel").Text=="生成速度","normal stream restores rate view and model ID reaches service");
                Assert(d.Get<ListBox>("History").Items.Count==6 && d.Get<TextBlock>("Stats").Text.Contains("5/5") && d.Get<TextBlock>("ModelTip").Visibility==Visibility.Collapsed,"records and batch statistics");
                Render(d,1144,767,"batch");
                d.Get<ListBox>("History").SelectedIndex=5;
                d.Get<Button>("TextTab").RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                Assert(d.Get<TextBox>("Preview").Text.Contains("离线演示"),"inspect prior output");
                Render(d,1144,767,"preview");
                d.Get<Button>("ChartTab").RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                d.ResetHistory();
                Assert(d.Get<ListBox>("History").Items.Count==0 && d.displayed==null && !d.Get<Button>("Export").IsEnabled,"clear records");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream,"application/json","401 Unauthorized");
                LocalServer.Write(stream,"{\"error\":{\"message\":\"invalid fake-only-not-real\"}}");
            })) {
                addr.Text=server.Url; count.Text=parallel.Text="1";
                Assert(d.Get<PasswordBox>("Key").Password.Length==0,"old key cleared on origin change");
                d.Get<PasswordBox>("Key").Password="fake-only-not-real";
                WaitFor(d.Begin(false));
                Assert(d.displayed!=null && d.displayed.Error.Contains("401") && !d.Get<TextBox>("ProblemText").Text.Contains("fake-only-not-real"),"actionable safe error in UI");
                Render(d,1144,767,"error");
            }
            using(var server=new LocalServer((stream,request)=>{
                LocalServer.Headers(stream);
                LocalServer.Write(stream,A); Thread.Sleep(3200);
            })) {
                addr.Text=server.Url; count.Text="8"; parallel.Text="2";
                var pending=d.Begin(false);
                var t=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(350)};
                t.Tick+=(s,e)=>{t.Stop();d.Get<Button>("Go").RaiseEvent(new RoutedEventArgs(Button.ClickEvent));};
                t.Start();
                WaitFor(pending);
                Assert(d.displayed.Canceled && server.Requests.Count==2 && d.Get<Button>("Go").IsEnabled,"stop batch inhibits queued requests and restores controls");
            }
            d.Win.Close();app.Shutdown();
        }
        [STAThread]
        public static int Main() {
            Console.OutputEncoding=Encoding.UTF8;
            try {
                Client.Init();
                ProtocolTests();
                NetworkTests();
                UI();
                Console.WriteLine("PASS "+number);
                return 0;
            } catch (Exception e) {Console.WriteLine(e);return 1;}
        }
    }
}
