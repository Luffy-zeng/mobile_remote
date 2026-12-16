using System.Buffers.Binary;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace MyRemote;

// Loopback only. Never captures a desktop or calls SendInput.
internal static class Tests
{
    [STAThread] static int Main(string[] args)
    {
        if(args.Length>=2 && args[0]=="personal")
            return PersonalTests.Run(args[1],args.Length==3?int.Parse(args[2]):0).GetAwaiter().GetResult();
        if (args.Length==2 && args[0]=="relay-resume")
            return RecoveryTest.Relay(int.Parse(args[1])).GetAwaiter().GetResult();
        if (args.Length >= 2 && args[0] == "recovery")
            return RecoveryTest.Run(args[1],args.Length >= 3 ? args[2] : "01234567").GetAwaiter().GetResult();
        if (args.Length == 2 && args[0] == "invalidtls")
            return Security.RejectUnknownCertificate(int.Parse(args[1])).GetAwaiter().GetResult();
        if (args.Length == 1 && args[0] == "security")
            return Security.Run().GetAwaiter().GetResult();
        if (args.Length == 1 && args[0].StartsWith("preview"))
        {
            var app = new Application();
            string previewProfile = Path.GetFullPath($".work/preview-{Guid.NewGuid():N}.bin");
            var win = new MainWindow(previewProfile);
            if (args[0].StartsWith("preview-personal"))
            {
                ((Button)win.FindName("passwordMode")).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                if(args[0].EndsWith("-relay"))((Button)win.FindName("relay")).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                if(args[0].EndsWith("-internet"))((Button)win.FindName("internetTab")).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                File.Delete(previewProfile);
            }
            if (args[0] == "preview-password")
                ((Button)win.FindName("personal")).RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
            ((TextBlock)win.FindName("machine")).Text = "DESKTOP-MR";
            ((TextBlock)win.FindName("code")).Text = args[0].StartsWith("preview-personal")?"34BA 712C 85F0 429D":"3628 1590";
            var combo = (ComboBox)win.FindName("addresses");
            combo.ItemsSource = new[] { new Adapter("以太网",IPAddress.Parse("192.168.1.25"),"","") }; combo.SelectedIndex = 0;
            if (args[0]=="preview-personal-internet")
                ((TextBlock)win.FindName("internetState")).Text="检测到公网 IPv6 地址 · 待外网验证";
            var root = (FrameworkElement)win.Content;
            root.Measure(new Size(826,double.PositiveInfinity));
            root.Arrange(new Rect(0,0,826,root.DesiredSize.Height));
            root.UpdateLayout();
            var target = new RenderTargetBitmap(826,(int)Math.Ceiling(root.DesiredSize.Height),96,96,PixelFormats.Pbgra32);
            var v = new DrawingVisual();
            using(var g=v.RenderOpen())
            {
                g.DrawRectangle(win.Background,null,new Rect(0,0,826,target.PixelHeight));
                g.DrawRectangle(new VisualBrush(root),null,new Rect(30,24,root.ActualWidth,root.ActualHeight));
            }
            target.Render(v);
            var png = new PngBitmapEncoder();
            png.Frames.Add(BitmapFrame.Create(target));
            using var file = File.Create(".work/"+args[0].Replace("preview-","").Replace("preview","windows")+".png");
            png.Save(file);
            return 0;
        }
        return Serve(args).GetAwaiter().GetResult();
    }

    static async Task<int> Serve(string[] args)
    {
        string phone = args.FirstOrDefault() ?? "01234567";
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(120));
        var ct = deadline.Token;
        using var listener = new TcpListener(IPAddress.Loopback,44228);
        listener.Start(1);
        Console.WriteLine("Ready on loopback");
        using var socket = await listener.AcceptTcpClientAsync(ct);
        socket.NoDelay = true;
        using var stream = socket.GetStream();
        try
        {
            using var ch = await Channel.Pair(stream, "12345678", phone, ct);
            var config = await ch.Receive(ct);
            if (config[0] != 3) return 3;
            var height = config[1] == 1 ? 1440 : 1080;
            Console.WriteLine($"Paired {height}");
            await ch.Send(4,Encoding.ASCII.GetBytes("001122334455|192.0.2.255|"),ct);
            long stamp=0;
            var read = Task.Run(async () =>
            {
                while(!ct.IsCancellationRequested)
                {
                    var msg=await ch.Receive(ct);
                    if(msg[0]==16)Interlocked.Exchange(ref stamp,BinaryPrimitives.ReadInt64BigEndian(msg.AsSpan(1)));
                    else Console.WriteLine($"Event {msg[0]} ({msg.Length-1} bytes)");
                }
            });
            int count=0;
            var watch = new Stopwatch();
            var video = Video.Run(height,height*16/9,height,true,async (frame,codec)=>{
                byte[] data = new byte[frame.Length+8];
                BinaryPrimitives.WriteInt64BigEndian(data, Interlocked.Read(ref stamp));
                frame.CopyTo(data,8);
                await ch.Send(5,data,ct);
                if(count++==0)watch.Start();
                if(count%120==0)Console.WriteLine($"{codec} {height}p: {count} frames, {(count-1)/watch.Elapsed.TotalSeconds:F1} fps");
            },ct);
            var done = await Task.WhenAny(read,video);
            await deadline.CancelAsync();
            try{await Task.WhenAll(read,video);}catch{}
            try{await done;}catch(IOException){}catch(SocketException){}
            Console.WriteLine($"End {count}");
            return count>0 ? 0:1;
        }
        catch(CryptographicException) { Console.WriteLine("Rejected"); return 2; }
        catch(OperationCanceledException){Console.WriteLine("Timeout");return 4;}
    }
}
