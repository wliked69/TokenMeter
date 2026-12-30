using System;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Input;
using System.Windows.Media;

namespace TokenMeter
{
    internal class Plot : FrameworkElement
    {
        public Report Value;
        readonly CultureInfo culture = CultureInfo.InvariantCulture;
        readonly Typeface font = new Typeface("Segoe UI");
        static Color ColorOf(string s) {return (Color)ColorConverter.ConvertFromString(s);}
        static Pen PenOf(string s,double size) {
            var p=new Pen(new SolidColorBrush(ColorOf(s)),size){LineJoin=PenLineJoin.Round};
            p.Freeze(); return p;
        }
        readonly Pen grid = PenOf("#E6EDF1",1);
        readonly Pen line = PenOf("#039888",2.25);
        readonly Pen focus = PenOf("#50A89F",1);
        readonly Brush muted = new SolidColorBrush(ColorOf("#7A8F9D"));
        readonly Brush green = new SolidColorBrush(ColorOf("#008778"));
        readonly Brush fill = new LinearGradientBrush(ColorOf("#4009AB97"),ColorOf("#0409AB97"),90);
        Point? hover;
        public Plot() {
            MouseMove+=(s,e)=>{hover=e.GetPosition(this);InvalidateVisual();};
            MouseLeave+=(s,e)=>{hover=null;InvalidateVisual();};
        }
        static double Nice(double x) {
            if (x<=0) return 1;
            double factor=Math.Pow(10,Math.Floor(Math.Log10(x)));
            return Math.Ceiling(x/factor)*factor;
        }
        FormattedText Label(string s,Brush b) {
            return new FormattedText(s,culture,FlowDirection.LeftToRight,font,11.5,b,VisualTreeHelper.GetDpi(this).PixelsPerDip);
        }
        protected override void OnRender(DrawingContext dc) {
            base.OnRender(dc);
            double w=ActualWidth, h=ActualHeight;
            if (w<110 || h<44) return;
            dc.DrawRectangle(Brushes.Transparent,null,new Rect(0,0,w,h));
            bool has=Value!=null && Value.Chars>0;
            int rows=h>142 ? 4 : h>78 ? 3 : 2;
            int cols=w>640 ? 6 : 4;
            double top=11,bottom=h-22,left=has?46:6,right=w-13;
            double yStep=has ? Math.Max(1,Nice(Value.Chars*1.0/rows)) : 1;
            double xStep=has ? Nice(Math.Max(100,Value.Duration)/cols) : 1;
            double xScale=(right-left)/(xStep*cols), yScale=(bottom-top)/(yStep*rows);
            for (int i=0;i<=rows;i++) {
                double y=Math.Round(bottom-i*yStep*yScale)+.5;
                dc.DrawLine(grid,new Point(left,y),new Point(right,y));
                if (!has) continue;
                var label=Label((i*yStep).ToString("0",culture),muted);
                dc.DrawText(label,new Point(left-label.Width-10,y-label.Height/2));
            }
            for (int i=0;i<=cols;i++) {
                double x=left+i*xStep*xScale;
                if (!has) {dc.DrawLine(grid,new Point(x,top),new Point(x,bottom));continue;}
                var tick=Label((i*xStep/1000).ToString("0.###",culture)+" s",muted);
                dc.DrawText(tick,new Point(Math.Min(x-tick.Width/2,w-tick.Width-2),bottom+5));
            }
            if (!has) return;
            var dots=Value.Points.Select(m=>new Point(left+m.Ms*xScale,bottom-m.Chars*yScale)).ToArray();
            var curve=new StreamGeometry();
            using(var g=curve.Open()) {
                g.BeginFigure(new Point(left,bottom),true,true);
                double previousY=bottom;
                foreach(var p in dots) {
                    g.LineTo(new Point(p.X,previousY),true,false);
                    g.LineTo(p,true,false);
                    previousY=p.Y;
                }
                g.LineTo(new Point(left+Value.Duration*xScale,dots.Last().Y),true,false);
                g.LineTo(new Point(left+Value.Duration*xScale,bottom),false,false);
                g.LineTo(new Point(left,bottom),false,false);
            }
            dc.DrawGeometry(fill,line,curve);
            int at=dots.Length-1;
            if (hover.HasValue && hover.Value.X>=left && hover.Value.X<=right) {
                double x=hover.Value.X;
                for (int i=0;i<dots.Length;i++)
                    if (Math.Abs(dots[i].X-x)<Math.Abs(dots[at].X-x)) at=i;
                var m=Value.Points[at];
                dc.DrawLine(focus,new Point(dots[at].X,top),new Point(dots[at].X,bottom));
                var t=Label((m.Ms/1000).ToString("0.000",culture)+" s    "+m.Chars+" 字符",Brushes.White);
                double tx=Math.Min(right-t.Width-17,Math.Max(left,dots[at].X+9));
                double ty=dots[at].Y>top+38 ? dots[at].Y-33 : dots[at].Y+6;
                dc.DrawRoundedRectangle(green,null,new Rect(tx,ty,t.Width+16,t.Height+10),5,5);
                dc.DrawText(t,new Point(tx+8,ty+5));
            }
            dc.DrawEllipse(Brushes.White,line,dots[at],3.6,3.6);
        }
    }
}
