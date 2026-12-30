using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace TokenMeter
{
    internal partial class Dashboard
    {
        Window Dialog(string name, double width, out StackPanel body) {
            body=new StackPanel {Margin=new Thickness(24,18,24,20)};
            var w=new Window {Title=name+"  ·  TokenMeter",Width=width, Owner=Win,ShowInTaskbar=false,
                WindowStartupLocation=WindowStartupLocation.CenterOwner,SizeToContent=SizeToContent.Height,
                MaxHeight=Math.Min(680,SystemParameters.WorkArea.Height-30),ResizeMode=ResizeMode.NoResize,Background=Brushes.White,
                FontFamily=Win.FontFamily, FontSize=13,Foreground=Win.Foreground,UseLayoutRounding=true,
                Content=new ScrollViewer{Content=body,VerticalScrollBarVisibility=ScrollBarVisibility.Auto}};
            w.Resources.MergedDictionaries.Add(Win.Resources);
            return w;
        }
        static void Label(StackPanel p,string title,string text) {
            p.Children.Add(new TextBlock {Text=title, FontWeight=FontWeights.DemiBold,FontSize=14,Margin=new Thickness(0,6,0,5)});
            if (!string.IsNullOrEmpty(text))
                p.Children.Add(new TextBlock {Text=text, TextWrapping=TextWrapping.Wrap,LineHeight=21,Foreground=ColorBrush("#4E6775"),
                    Margin=new Thickness(0,0,0,10)});
        }
        static Button ActionButton(string label) {
            return new Button {Content=label,Background=ColorBrush("#007D70"),Foreground=Brushes.White,
                Height=38,Margin=new Thickness(0,14,0,0),BorderThickness=new Thickness(0)};
        }
        void ShowOptions() {
            StackPanel p;
            var w=Dialog("高级选项",440,out p);
            Label(p,"每次请求超时（秒）","范围为 5 到 1800 秒。获取模型列表最多等待 30 秒。");
            var field=new TextBox {Text=timeout.ToString(),MaxLength=4,Margin=new Thickness(0,0,0,11)};
            p.Children.Add(field);
            var combo=new ComboBox {
                ItemsSource=new[]{"自动选择","max_tokens","max_completion_tokens"},
                SelectedIndex=limitStyle, Margin=new Thickness(0,0,0,16)
            };
            var flag=new CheckBox {Content="请求返回用量（stream_options.include_usage）",IsChecked=includeUsage};
            if (protocol.SelectedIndex==0) {
                Label(p,"Chat Completions 输出上限参数","如果接口拒绝默认字段，可手动选择。");
                p.Children.Add(combo); p.Children.Add(flag);
                p.Children.Add(new TextBlock{TextWrapping=TextWrapping.Wrap,Foreground=ColorBrush("#617384"),
                    Margin=new Thickness(0,8,0,4),Text="兼容接口不支持 stream_options 时可关闭。未返回用量会显示估算值。"});
            }
            var save=ActionButton("应用");
            save.IsDefault=true;
            save.Click+=(s,e)=>{
                try {timeout=Number(field.Text,5,1800,"请求超时");}
                catch(ArgumentException ex) {MessageBox.Show(w,ex.Message,"检查参数");return;}
                limitStyle=combo.SelectedIndex;includeUsage=flag.IsChecked==true;
                w.Close();
            };
            p.Children.Add(save);w.ShowDialog();
        }
        void ShowHelp() {
            StackPanel p;
            var w=Dialog("指标说明",550,out p);
            Label(p,"首字延迟（ms）","从发出请求到首段非空正文到达，包含网络、排队和正文之前的推理。忽略心跳和角色标记。首段内容（含推理）的时间可在记录详情或 CSV 查看。");
            Label(p,"生成速度（tok/s）","首批后的正文 token 数除以首批结束至末段正文的秒数。优先扣除首批报告的正文用量，否则按加权字符占比估算并标 ≈。这是客户端观察值。");
            Label(p,"为什么生成速度是 —","每批从收到正文起合并 10 毫秒内的分片。少于 4 批、计时间隔不足 100 毫秒、单批占加权正文至少三分之一或非流式时，主卡显示端到端速度。该次不计入生成均速。");
            Label(p,"端到端速度与总耗时","总输出 token 数除以整个请求的秒数，计入首字等待。输出可能包含推理。接收曲线按正文累计字符数绘制，可移动鼠标查看时间点。");
            Label(p,"计数与估算","优先使用接口报告的用量。实时值、缺少用量或无法拆出推理的正文会用 ≈ 标注。估算按每 4 个 ASCII 字符约 1 个 token，其他字符每个约 1 个。实际分词可能有较大差异。");
            Label(p,"多次与并发","总次数已包含并发。均速取有效生成速度的算术平均，首字 P95 为成功记录中按延迟排序的第 95 百分位。总吞吐为成功请求的总输出除以整轮实际秒数。失败和停止的请求不计入。");
            Label(p,"隐私与费用","只向填写的接口发送请求。请核实域名和模型后再测速。真实请求可能收费，停止后服务商仍可能计费。配置与记录只保留在本次会话。导出不含密钥、提示词、正文或错误详情。");
            var close=ActionButton("知道了");close.IsDefault=true;close.IsCancel=true;
            close.Click+=(s,e)=>w.Close();p.Children.Add(close);w.ShowDialog();
        }
    }
}
