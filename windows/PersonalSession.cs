using System.IO;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace MyRemote;

internal static class PersonalSession
{
    public const int Port = 44229;
    internal delegate Task<bool> Confirm(string code, CancellationToken ct);

    // Only lives while the PC owner has the visible password channel enabled.
    // A phone exit ends the stream and releases all media/input resources.
    public static async Task Run(Options settings, PersonalHost host, PersonalPassword password,
        Action<string> report, Confirm approve, CancellationToken cancel, Session.Share? share = null,
        X509ChainPolicy? trust = null)
    {
        var opt = settings with { Pc = "", Phone = "", Room = host.Id };
        int rejected = 0;
        bool relay = opt.Relay.Length > 0;
        if (opt.Internet && (relay || !host.HasInternet))
            throw new InvalidOperationException("请先用新版手机在局域网完成一次个人密码连接。");
        bool factory=password.IsFactory();
        if (opt.Internet && factory) throw new InvalidOperationException("使用互联网前请先在两端修改出厂密码。");
        byte[] key = password.Load();
        try
        {
            while (true)
            {
                cancel.ThrowIfCancellationRequested();
                bool joined = false, authorized = false, ready = false;
                using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancel);
                if (relay) limit.CancelAfter(TimeSpan.FromSeconds(15));
                var ct = limit.Token;
                try
                {
                    void Ready()
                    {
                        // Renew outbound relay registration before its idle timeout.
                        ready = true;
                        if (relay) limit.CancelAfter(TimeSpan.FromSeconds(115));
                        report("密码通道 · " + (opt.Internet ? "互联网在线" : relay ? "中继在线" : "直连在线") +
                            (host.HasPhone ? "，等待已授权手机连接。" : "，首次连接请在此核对手机。"));
                    }
                    using var pipe = opt.Internet
                        ? await InternetStream.Accept(host, Ready, ct)
                        : await Session.Open(opt, Port, Ready, ct, trust);
                    joined = true;
                    limit.CancelAfter(TimeSpan.FromSeconds(12));
                    report("密码通道 · 正在核验个人密码和手机身份…");
                    using var channel = await Channel.Personal(pipe.Stream, key, host.Identity, ct);
                    var config = await channel.Receive(ct);
                    if (config is not [3, <= 1, 3 or 4]) throw new InvalidDataException();
                    bool enroll = config[2]==4;
                    if (enroll && (opt.Internet || relay || factory)) throw new CryptographicException();
                    bool first = !host.HasPhone;
                    if (first)
                    {
                        limit.CancelAfter(TimeSpan.FromSeconds(60));
                        if (!await approve(channel.CheckCode, ct)) throw new CryptographicException();
                        ct.ThrowIfCancellationRequested();
                    }
                    else if (!host.Matches(channel.PeerIdentity)) throw new CryptographicException();

                    limit.CancelAfter(TimeSpan.FromSeconds(12));
                    byte[]? route=null;
                    try
                    {
                        if (enroll) {
                            route=host.HasInternet ? host.CopyInternetKey() : RandomNumberGenerator.GetBytes(64);
                            await channel.Send(7,route,ct);
                        }
                        if(channel.Internet is { } transport){
                            // Choose a profile before configuring the decoder. Allow time
                            // for Iroh to upgrade from its initial relay to a direct path.
                            for(int i=0;i<20 && !transport.Direct;i++)await Task.Delay(100,ct);
                            channel.Limited=!transport.Direct;
                        }
                        await Session.Configure(channel, opt, 3, ct);
                        ct.ThrowIfCancellationRequested();
                        if (first || (enroll && !host.HasInternet)) host.Remember(channel.PeerIdentity,route);
                    }
                    finally { if(route!=null) CryptographicOperations.ZeroMemory(route); }
                    limit.CancelAfter(Timeout.InfiniteTimeSpan);
                    cancel.ThrowIfCancellationRequested();
                    rejected = 0;
                    authorized = true;
                    await (share ?? Session.StreamDesktop)(channel, channel.Limited ? 720 : config[1]==1 ? 1440 : 1080, report, cancel);
                    report("密码通道 · 本次共享已结束，正在恢复等待。");
                }
                catch (Exception e) when (!cancel.IsCancellationRequested && !authorized &&
                    e is IOException or SocketException or OperationCanceledException or CryptographicException or InvalidDataException)
                {
                    if (!joined)
                    {
                        if (ready && e is OperationCanceledException) continue;
                        if (!relay && e is SocketException { SocketErrorCode: SocketError.AddressAlreadyInUse })
                            throw new InvalidOperationException("密码端口 44229 已占用，请关闭重复的电脑端。");
                        report(opt.Internet ? "密码通道 · 互联网离线，正在重试。请检查网络能否访问 Iroh 服务。" :
                            relay ? "密码通道 · 中继离线，正在重试。请检查域名、网络与访问密钥。" :
                            "密码通道 · 所选网卡暂不可用，正在重试。");
                        await Task.Delay(3000, cancel);
                        continue;
                    }
                    ++rejected;
                    bool pause = rejected >= 3;
                    report(pause ? "密码通道 · 连续验证失败，暂停 30 秒。" : "密码通道 · 验证未通过，已拒绝连接。");
                    await Task.Delay(pause ? 30000 : 800, cancel);
                    if (pause) rejected = 0;
                }
            }
        }
        finally { CryptographicOperations.ZeroMemory(key); }
    }
}
