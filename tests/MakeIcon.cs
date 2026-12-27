using System;
using System.IO;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

class MakeIcon
{
    public static void Main() {
        int[] sizes={16,24,32,48,64,128,256};
        using (var file=new BinaryWriter(File.Create(@"build\TokenMeter.ico"))) {
            file.Write((short)0);file.Write((short)1);file.Write((short)sizes.Length);
            int at=6+sizes.Length*16;
            using(var image=new MemoryStream()) {
                foreach(var size in sizes) {
                    using(var bmp=new Bitmap(size,size))
                    using(var g=Graphics.FromImage(bmp))
                    using(var path=new GraphicsPath())
                    using(var brush=new LinearGradientBrush(new RectangleF(0,0,64,64),Color.FromArgb(9,114,102),Color.FromArgb(0,154,137),60f))
                    using(var pen=new Pen(Color.White,5){StartCap=LineCap.Round,EndCap=LineCap.Round,LineJoin=LineJoin.Round}) {
                        g.SmoothingMode=SmoothingMode.AntiAlias;
                        g.ScaleTransform(size/64f,size/64f);
                        path.AddArc(1,1,29,29,180,90);path.AddArc(34,1,29,29,270,90);
                        path.AddArc(34,34,29,29,0,90);path.AddArc(1,34,29,29,90,90);path.CloseFigure();
                        g.FillPath(brush,path);
                        g.DrawLines(pen,new[]{new Point(11,34),new Point(20,34),new Point(27,15),new Point(36,49),new Point(44,29),new Point(53,29)});
                        long start=image.Position;
                        using(var part=new MemoryStream()) {bmp.Save(part,ImageFormat.Png);part.WriteTo(image);}
                        file.Write((byte)size);file.Write((byte)size);file.Write((short)0);file.Write((short)1);
                        file.Write((short)32);file.Write((int)(image.Position-start));file.Write((int)(at+start));
                    }
                }
                file.Write(image.ToArray());
            }
        }
    }
}
