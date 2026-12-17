using System.Buffers.Binary;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

namespace MyRemote;

internal record Adapter(string Name, IPAddress IP, string Mac, string Broadcast)
{
    public override string ToString() => $"{IP}   ·   {Name}";
    public static IEnumerable<Adapter> List()
    {
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces()
            .Where(n => n.OperationalStatus == OperationalStatus.Up && n.NetworkInterfaceType != NetworkInterfaceType.Loopback)
            .OrderByDescending(n => n.GetIPProperties().GatewayAddresses.Count > 0))
        foreach (var address in nic.GetIPProperties().UnicastAddresses.Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork))
        {
            var ip = address.Address;
            var bytes = ip.GetAddressBytes();
            var mask = address.IPv4Mask.GetAddressBytes();
            if (bytes[0] == 169 && bytes[1] == 254) continue;
            for (int i = 0; i < bytes.Length; i++) bytes[i] |= (byte)~mask[i];
            yield return new Adapter(nic.Name, ip, nic.GetPhysicalAddress().ToString(), new IPAddress(bytes).ToString());
        }
    }
}

internal record Options(Adapter Local, string Pc, string Phone, string Relay, string Room, string WakeKey, string AccessKey)
{
    public bool Auto {get;init;}
    public Func<IPAddress,bool>? Admit {get;init;}
    public bool Internet { get; init; }
    public ReturnPath? Assist { get; init; }
    public DirectRoute? Direct { get; init; }
    public override string ToString() => "My Remote session";
}
internal static class Session
{
    public const int Port = 44228;
    public static readonly TimeSpan ResumeWindow = TimeSpan.FromMinutes(2);
    internal delegate Task<bool> Share(Channel channel, int height, Action<string> report, CancellationToken cancel);
    public static Task Start(Options opt, Action<string> report, CancellationToken cancel, Share? share = null) =>
        Run(opt, report, cancel, PersonalPassword.Local, share ?? StreamDesktop, ResumeWindow);

    // The listener is scoped to one explicit approval. Only an authenticated stream
    // that actually lost its transport may open a bounded recovery window.
    internal static async Task Run(Options opt, Action<string> report, CancellationToken cancel,
        PersonalPassword password, Share share, TimeSpan window)
    {
        byte[]? previous = null;
        byte[]? key = null;
        long until = 0;
        int failures = 0;
        try
        {
            while (true)
            {
                cancel.ThrowIfCancellationRequested();
                bool peer = false, authorized = false;
                using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancel);
                if (previous != null)
                {
                    long left = until - Environment.TickCount64;
                    if (left <= 0) throw new TimeoutException("重连已过期，请重新配对。");
                    limit.CancelAfter(TimeSpan.FromMilliseconds(left));
                }
                try
                {
                    byte[]? next = await ConnectOnce(opt, report, cancel, limit, previous, key, share,
                        () => peer = true, () => authorized = true);
                    if (next == null) return;
                    if (previous != null) CryptographicOperations.ZeroMemory(previous);
                    previous = next;
                    cancel.ThrowIfCancellationRequested();
                    until = Environment.TickCount64 + (long)window.TotalMilliseconds;
                    failures = 0;
                    opt = opt with { Pc = "", Phone = "", Room = Channel.ResumeRoom(next) };
                    report("等待重连 · 共享已暂停，原手机可用个人密码恢复。");
                    if (key == null)
                    {
                        try { key = password.Load(); }
                        catch { throw new InvalidOperationException("无法读取个人密码，请重新设置并配对。"); }
                    }
                }
                catch (Exception e) when (previous != null && !authorized && !cancel.IsCancellationRequested &&
                    (e is CryptographicException or InvalidDataException or SocketException or IOException or OperationCanceledException))
                {
                    if (limit.IsCancellationRequested || Environment.TickCount64 >= until)
                        throw new TimeoutException("重连已过期，请重新配对。");
                    if (peer && ++failures >= 3) throw new InvalidOperationException("重连验证失败 3 次，请重新配对。");
                    report(peer ? $"等待重连 · 验证失败，还可尝试 {3 - failures} 次。" : "等待重连 · 正在恢复网络连接…");
                    await Task.Delay(peer ? 400 : 1500, cancel);
                }
            }
        }
        finally
        {
            if (previous != null) CryptographicOperations.ZeroMemory(previous);
            if (key != null) CryptographicOperations.ZeroMemory(key);
        }
    }

    static async Task<byte[]?> ConnectOnce(Options opt, Action<string> report, CancellationToken cancel,
        CancellationTokenSource limit, byte[]? previous, byte[]? key, Share share, Action joined, Action approved)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(limit.Token);
        timeout.CancelAfter(TimeSpan.FromSeconds(120));
        var ct = timeout.Token;
        using var pipe = await Open(opt, Port, () =>
        {
            if (previous == null) report(opt.Relay.Length == 0 ? "等待手机连接，请在手机上点「连接电脑」" : "中继已连接，等待手机加入");
        }, ct);
        var stream = pipe.Stream;
        timeout.CancelAfter(TimeSpan.FromSeconds(12));
        joined();
        report(previous == null ? "正在验证双方配对码和签名" : "等待重连 · 正在验证原会话与个人密码…");
        using var channel = previous == null ? await Channel.Pair(stream, opt.Pc, opt.Phone, ct)
            : await Channel.Resume(stream, previous, key!, ct);
        var config = await channel.Receive(ct);
        bool supportsResume = config is [3, <= 1, 1];
        if (!supportsResume && (previous != null || config is not [3, <= 1])) throw new InvalidDataException();
        await Configure(channel, opt, supportsResume ? 1 : 0, ct);
        limit.CancelAfter(Timeout.InfiniteTimeSpan);
        timeout.CancelAfter(Timeout.InfiniteTimeSpan);
        ct.ThrowIfCancellationRequested();
        approved();
        if (previous != null) CryptographicOperations.ZeroMemory(previous);
        bool interrupted = await share(channel, config[1] == 1 ? 1440 : 1080, report, cancel);
        return interrupted && supportsResume && !cancel.IsCancellationRequested ? channel.CopyTicket() : null;
    }

    internal static async Task Configure(Channel channel, Options opt, int capability, CancellationToken ct)
    {
        var prefix = capability == 0 ? "" : ((char)capability).ToString();
        var wake = opt.Internet ? new byte[]{3, 2} :
            Encoding.ASCII.GetBytes(prefix + $"{opt.Local.Mac}|{opt.Local.Broadcast}|{opt.WakeKey}");
        try { await channel.Send(4, wake, ct); }
        finally { CryptographicOperations.ZeroMemory(wake); }
        if (capability != 0 && await channel.Receive(ct) is not [6]) throw new InvalidDataException();
    }

    internal sealed class Pipe(TcpClient? socket, Stream stream) : IDisposable
    {
        public Stream Stream => stream;
        public void Dispose() { try { stream.Dispose(); } finally { socket?.Dispose(); } }
    }

    internal static async Task<Pipe> Open(Options opt, int port, Action ready, CancellationToken ct,
        X509ChainPolicy? trust = null)
    {
        TcpClient socket;
        Stream stream;
        if (opt.Internet) throw new InvalidOperationException("互联网通道必须先验证已绑定的设备。");
        if (opt.Relay.Length == 0)
        {
            using var listener = new TcpListener(opt.Local.IP, port);
            listener.Start(1);
            ready();
            var mask=opt.Auto?AutoConnect.Mask(opt.Local):null;
            while(true){
                socket=await listener.AcceptTcpClientAsync(ct);
                if(mask==null || (socket.Client.RemoteEndPoint is IPEndPoint peer && AutoConnect.InSubnet(opt.Local.IP,mask,peer.Address)
                    && opt.Admit?.Invoke(peer.Address)==true))break;
                socket.Dispose();
            }
            stream = socket.GetStream();
        }
        else
        {
            if (!Uri.TryCreate("https://" + opt.Relay, UriKind.Absolute, out var uri) ||
                uri.AbsolutePath != "/" || uri.UserInfo.Length > 0 || uri.Query != "" || uri.Fragment != "")
                throw new FormatException("请填写中继域名和端口。");
            socket = new TcpClient();
            try
            {
                await socket.ConnectAsync(uri.Host, uri.Port, ct);
                var ssl = new SslStream(socket.GetStream());
                await ssl.AuthenticateAsClientAsync(new SslClientAuthenticationOptions {
                    TargetHost = uri.Host,
                    CertificateChainPolicy = trust,
                    EnabledSslProtocols = System.Security.Authentication.SslProtocols.Tls12 | System.Security.Authentication.SslProtocols.Tls13
                }, ct);
                await JoinRelay(ssl, opt.Room, opt.AccessKey, ready, ct);
                stream = ssl;
            }
            catch { socket.Dispose(); throw; }
        }
        try
        {
            socket.NoDelay = true;
            socket.SendBufferSize = 128 * 1024;
            return new Pipe(socket,stream);
        }
        catch { socket.Dispose(); throw; }
    }

    internal static async Task JoinRelay(SslStream ssl, string room, string accessKey, Action registered, CancellationToken ct)
    {
        await ssl.WriteAsync(Encoding.ASCII.GetBytes($"H {room}\n"), ct);
        var nonce = new byte[32];
        await ssl.ReadExactlyAsync(nonce, ct);
        byte[] access = Convert.FromHexString(accessKey);
        byte[] proof = HMACSHA256.HashData(access, Encoding.ASCII.GetBytes("MR-host/" + room).Concat(nonce).ToArray());
        CryptographicOperations.ZeroMemory(access);
        await ssl.WriteAsync(proof, ct);
        byte[] ok = new byte[1];
        await ssl.ReadExactlyAsync(ok, ct);
        if (ok[0] != 2) throw new IOException("中继授权失败，请检查密钥与房间号。");
        registered();
        await ssl.ReadExactlyAsync(ok, ct);
        if (ok[0] != 1) throw new IOException("中继房间不可用");
    }

    internal static Task<bool> StreamDesktop(Channel channel, int height, Action<string> report, CancellationToken cancel) =>
        StreamDesktop(channel, height, report, cancel, new DesktopGuard(DesktopGuard.OrdinaryDesktop));

    internal static Task<bool> StreamDesktop(Channel channel, int height, Action<string> report, CancellationToken cancel,
        DesktopGuard guard)
    {
        int w = Desktop.GetSystemMetrics(0), h = Desktop.GetSystemMetrics(1);
        return StreamFrames(channel, height, report, cancel, Desktop.Apply,
            (push, ct) => Video.Run(height, w, h, false, push, ct, channel.Internet),
            () => Desktop.GetSystemMetrics(0) == w && Desktop.GetSystemMetrics(1) == h, guard);
    }

    internal static async Task<bool> StreamFrames(Channel channel, int height, Action<string> report, CancellationToken cancel,
        Action<byte[]> apply, Func<Func<byte[],string,Task>, CancellationToken, Task> produce, Func<bool> validScreen,
        DesktopGuard? guard = null)
    {
        using var live = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        var ct = live.Token;
        int count = 0;
        bool sentFrame = false;
        long stamp = 0;
        var clock = Stopwatch.StartNew();
        report("已授权共享桌面，正在启动编码器");
        async Task ReadCommands()
        {
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
            while (true)
            {
                ct.ThrowIfCancellationRequested();
                deadline.CancelAfter(12000);
                var msg = await channel.Receive(deadline.Token);
                ct.ThrowIfCancellationRequested();
                if (msg is [17]) return;
                if (msg[0] == 16 && msg.Length == 9)
                    Interlocked.Exchange(ref stamp, BinaryPrimitives.ReadInt64BigEndian(msg.AsSpan(1)));
                else if (guard != null) guard.Command(msg, apply);
                else apply(msg);
            }
        }
        var input = ReadCommands();
        async Task Push(byte[] frame, string codec)
        {
            if (guard?.CanStream() == false) throw new OperationCanceledException();
            byte[] data = new byte[8 + frame.Length];
            BinaryPrimitives.WriteInt64BigEndian(data, Interlocked.Read(ref stamp));
            frame.CopyTo(data, 8);
            using var sendDeadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
            sendDeadline.CancelAfter(TimeSpan.FromSeconds(4));
            try { await channel.Send(5, data, sendDeadline.Token); }
            catch (Exception e) when (e is IOException or SocketException or OperationCanceledException)
            { throw new ConnectionLostException(e); }
            sentFrame = true;
            if (++count == 1 && clock.ElapsedMilliseconds < 1000)
                report($"正在共享  ·  {height}p  ·  {codec}");
            if (clock.ElapsedMilliseconds >= 1000)
            {
                report($"正在共享  ·  {height}p  ·  {codec}  ·  发送 {count / clock.Elapsed.TotalSeconds:F0} fps");
                count = 0;
                clock.Restart();
                if (!validScreen())
                    throw new IOException("屏幕尺寸已改变。");
            }
        }
        async Task SendVideo()
        {
            if (guard == null) { await produce(Push, ct); return; }
            int previous = -1;
            while (true)
            {
                ct.ThrowIfCancellationRequested();
                using var encoder = CancellationTokenSource.CreateLinkedTokenSource(ct);
                if (!guard.Begin(encoder))
                {
                    var status = guard.Status();
                    if (status == null) continue;
                    if (previous != status[0])
                    {
                        report(status[0] == 0 ? "共享暂停 · 电脑锁屏或处于安全桌面，已停止采集和输入。" :
                            "共享暂停 · 请在手机上点「继续远控」。");
                        previous = status[0];
                    }
                    using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    deadline.CancelAfter(4000);
                    await channel.Send(18, status, deadline.Token);
                    await Task.Delay(500, ct);
                    continue;
                }
                previous = -1;
                count = 0;
                clock.Restart();
                try
                {
                    await produce(Push, encoder.Token);
                    if (guard.CanStream()) return;
                }
                catch (Exception e) when ((e is IOException or OperationCanceledException) &&
                    !ct.IsCancellationRequested && !guard.CanStream()) { }
                finally { guard.End(); }
            }
        }
        var video = SendVideo();
        var done = await Task.WhenAny(input, video);
        await live.CancelAsync();
        try { await Task.WhenAll(input, video); } catch { /* propagate the initial failure below */ }
        if (cancel.IsCancellationRequested)
        {
            // A final, authenticated stop is best effort. Never wait for the network to revoke access.
            using var closing = new CancellationTokenSource(300);
            try { await channel.Send(17, ReadOnlyMemory<byte>.Empty, closing.Token); } catch { }
            cancel.ThrowIfCancellationRequested();
        }
        if (input.IsCompletedSuccessfully) return false;
        try { await done; }
        catch (ConnectionLostException) { return true; }
        catch (IOException) when (done == video && sentFrame) { return true; }
        catch (Exception e) when (done == input && e is IOException or SocketException or OperationCanceledException)
        { return true; }
        return false;
    }
    sealed class ConnectionLostException(Exception cause) : Exception("连接已中断", cause);
}
