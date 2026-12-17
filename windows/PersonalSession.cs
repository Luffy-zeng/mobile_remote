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
        int restartAttempts=0;
        bool relay = opt.Relay.Length > 0;
        if (opt.Internet && (relay || !host.HasInternet))
            throw new InvalidOperationException("请先用新版手机在局域网完成一次个人密码连接。");
        bool factory=password.IsFactory();
        if (opt.Internet && factory) throw new InvalidOperationException("使用互联网前请先在两端修改出厂密码。");
        if(opt.Auto && factory)throw new InvalidOperationException("请先修改两端的出厂密码。");
        byte[] key = password.Load();
        try
        {
            while (true)
            {
                cancel.ThrowIfCancellationRequested();
                if(settings.Auto){
                    var local=Adapter.List().FirstOrDefault();
                    if(local==null){
                        report("网络暂不可用 · 正在等待恢复");
                        await Task.Delay(3000,cancel);
                        continue;
                    }
                    opt=opt with {Local=local,Internet=settings.Internet};
                }
                bool joined = false, authorized = false, ready = false;
                using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancel);
                if (relay) limit.CancelAfter(TimeSpan.FromSeconds(15));
                var ct = limit.Token;
                try
                {
                    void Ready()
                    {
                        restartAttempts=0;
                        // Renew outbound relay registration before its idle timeout.
                        ready = true;
                        if (relay) limit.CancelAfter(TimeSpan.FromSeconds(115));
                        report("密码通道 · " + (opt.Internet ? (opt.Assist?.Seconds>0?"双向直连已就绪 · UDP 44230":"直连已就绪 · UDP 44230") : relay ? "中继在线" : "直连在线") +
                            (host.HasPhone ? "，等待已授权手机连接。" : "，首次连接请在此核对手机。"));
                    }
                    using var pipe = opt.Auto ? await AutoConnect.Open(opt,host,Ready,report,ct) : opt.Internet
                        ? await InternetStream.Accept(host, opt.Direct ?? DirectRoute.Detect(opt.Local), Ready, ct, opt.Assist)
                        : await Session.Open(opt, Port, Ready, ct, trust);
                    if(opt.Auto) opt=opt with {Internet=pipe.Stream is InternetStream};
                    joined = true;
                    limit.CancelAfter(TimeSpan.FromSeconds(12));
                    report("密码通道 · 正在核验个人密码和手机身份…");
                    using var channel = await Channel.Personal(pipe.Stream, key, host.Identity, ct);
                    var config = await channel.Receive(ct);
                    if (config is not [3, <= 1, 3 or 4 or 5]) throw new InvalidDataException();
                    bool enroll = config[2] is 4 or 5;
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
                            if(config[2]==5) {
                                var direct=opt.Direct ?? DirectRoute.Detect(opt.Local);
                                byte[] material=[..route, 2, ..DirectRoute.Pack(direct.Advertise)];
                                try {await channel.Send(7,material,ct);}
                                finally {CryptographicOperations.ZeroMemory(material);}
                            } else await channel.Send(7,route,ct);
                        }
                        if(opt.Internet && channel.Internet?.Direct!=true)throw new CryptographicException();
                        await Session.Configure(channel, opt, 3, ct);
                        ct.ThrowIfCancellationRequested();
                        if (first || (enroll && !host.HasInternet)) host.Remember(channel.PeerIdentity,route);
                    }
                    finally { if(route!=null) CryptographicOperations.ZeroMemory(route); }
                    limit.CancelAfter(Timeout.InfiniteTimeSpan);
                    cancel.ThrowIfCancellationRequested();
                    rejected = 0;
                    authorized = true;
                    await (share ?? Session.StreamDesktop)(channel, config[1]==1 ? 1440 : 1080, report, cancel);
                    report("密码通道 · 本次共享已结束，正在恢复等待。");
                }
                catch (Exception e) when (!cancel.IsCancellationRequested && !authorized &&
                    e is IOException or SocketException or OperationCanceledException or CryptographicException or InvalidDataException)
                {
                    if (!joined)
                    {
                        // The previous QUIC endpoint can still be flushing its
                        // authenticated close. Retry briefly before reporting a
                        // port conflict, and never delay explicit cancellation.
                        if(opt.Internet && !ready && restartAttempts<4){
                            restartAttempts++;
                            await Task.Delay(180*restartAttempts,cancel);
                            continue;
                        }
                        if (ready && e is OperationCanceledException) continue;
                        if (!relay && e is SocketException { SocketErrorCode: SocketError.AddressAlreadyInUse })
                            throw new InvalidOperationException("密码端口 44229 已占用，请关闭重复的电脑端。");
                        report(opt.Internet ? "密码通道 · 直连未就绪，请检查网卡地址和 UDP 44230 占用，正在重试。" :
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
