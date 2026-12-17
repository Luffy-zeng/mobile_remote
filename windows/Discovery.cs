using System.Buffers.Binary;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Text;

namespace MyRemote;

// All application data at the public broker is opaque. No passwords or stable
// device identifiers in topic, MQTT client id or payload. Distinct keys per leg.
internal sealed class DiscoveryBox(byte[] secret)
{
    public static long Now => DateTimeOffset.UtcNow.ToUnixTimeSeconds();
    byte[] Derive(string label) => HMACSHA256.HashData(secret,Encoding.ASCII.GetBytes("MyRemote/discovery/1/"+label));
    public string Topic(long slot) => Convert.ToHexString(Derive("topic/"+slot.ToString(System.Globalization.CultureInfo.InvariantCulture)).AsSpan(0,16));
    public byte[] Seal(string leg, byte[] body)
    {
        if(body.Length!=60)throw new ArgumentException();
        byte[] key=Derive(leg), box=new byte[88];
        try {
            using var cipher=new AesGcm(key,16);
            RandomNumberGenerator.Fill(box.AsSpan(0,12));
            cipher.Encrypt(box.AsSpan(0,12),body,box.AsSpan(12,60),box.AsSpan(72));
            return box;
        } finally { CryptographicOperations.ZeroMemory(key); }
    }
    public byte[]? Open(string leg, byte[] box, long now)
    {
        if(box.Length!=88)return null;
        byte[] key=Derive(leg), body=new byte[60];
        try {
            using var cipher=new AesGcm(key,16);
            cipher.Decrypt(box.AsSpan(0,12),box.AsSpan(12,60),box.AsSpan(72),body);
            long stamp=BinaryPrimitives.ReadInt64BigEndian(body);
            return stamp>=now-60 && stamp<=now+60 ? body : null;
        } catch(CryptographicException){return null;}
        finally { CryptographicOperations.ZeroMemory(key); }
    }

    // The third leg must prove knowledge of a fresh PC nonce. No reusable
    // address capability survives a reconnect or a process restart.
    byte[]? pending;
    long issued;
    public byte[]? Answer(byte[] box, long now, DirectRoute route, Action<byte[]> hint)
    {
        var req=Open("request",box,now);
        if(req!=null) {
            if(pending!=null && now==issued)return null;
            pending=RandomNumberGenerator.GetBytes(32);
            req.AsSpan(8,16).CopyTo(pending);
            issued=now;
            var body=new byte[60];
            BinaryPrimitives.WriteInt64BigEndian(body,now);
            pending.CopyTo(body,8);
            foreach(var ip in route.Advertise.Where(DirectRoute.Global))
                ip.GetAddressBytes().CopyTo(body,ip.AddressFamily==AddressFamily.InterNetworkV6?40:56);
            return Seal("answer",body);
        }
        if(pending==null || now<issued || now-issued>20)return null;
        var proof=Open("proof",box,now);
        if(proof==null || !CryptographicOperations.FixedTimeEquals(pending,proof.AsSpan(8,32)))return null;
        pending=null;
        byte[] ip6=proof[40..56];
        if(DirectRoute.Global(new IPAddress(ip6)) && route.Advertise.Any(a=>a.AddressFamily==AddressFamily.InterNetworkV6))
            hint(ip6);
        return null;
    }
}

// Restricted MQTT 3.1.1 subset. Single-byte lengths only, no retained messages,
// clean sessions, QoS 0. Ignore unsolicited topics and cap read time and volume.
internal static class Discovery
{
    const string Broker="broker.emqx.io";
    static byte[] Field(string text) => [0,(byte)text.Length,..Encoding.ASCII.GetBytes(text)];
    static async Task Send(Stream s,byte type,byte[] body,CancellationToken ct)
    {
        if(body.Length>=128)throw new InvalidDataException();
        byte[] frame=[type,(byte)body.Length,..body];
        await s.WriteAsync(frame,ct);
    }
    internal static async Task<(byte Type,byte[] Body)> Read(Stream s,CancellationToken ct)
    {
        byte[] h=new byte[2];
        await s.ReadExactlyAsync(h,ct);
        if(h[1]>=128)throw new InvalidDataException();
        byte[] body=new byte[h[1]];
        await s.ReadExactlyAsync(body,ct);
        return (h[0],body);
    }
    static async Task Listen(DiscoveryBox box,DirectRoute route,Action<byte[]> hint,Action<string> report,CancellationToken ct)
    {
        using var tcp=new TcpClient();
        using var setup=CancellationTokenSource.CreateLinkedTokenSource(ct);
        setup.CancelAfter(TimeSpan.FromSeconds(14));
        var token=setup.Token;
        await tcp.ConnectAsync(Broker,8883,token);
        using var s=new SslStream(tcp.GetStream());
        await s.AuthenticateAsClientAsync(new SslClientAuthenticationOptions {
            TargetHost=Broker,EnabledSslProtocols=SslProtocols.Tls12|SslProtocols.Tls13
        },token);
        string id=Convert.ToHexString(RandomNumberGenerator.GetBytes(10));
        await Send(s,16,[..Field("MQTT"),4,2,0,50,..Field(id)],token);
        if(await Read(s,token) is not (32,[0,0]))throw new InvalidDataException();
        long slot=DiscoveryBox.Now/3600;
        string topic=box.Topic(slot);
        byte[] inbox=Field(topic+"A");
        await Send(s,130,[0,1,..inbox,0],token);
        if(await Read(s,token) is not (144,[0,1,0]))throw new InvalidDataException();
        report("自动发现在线 · 等待已授权手机");
        using var heartbeat=new PeriodicTimer(TimeSpan.FromSeconds(18));
        var tick=heartbeat.WaitForNextTickAsync(ct).AsTask();
        var read=Read(s,ct);
        bool ping=false;
        int count=0;
        while(DiscoveryBox.Now/3600==slot){
            if(await Task.WhenAny(tick,read)==tick){
                if(!await tick || ping)throw new IOException();
                await Send(s,192,[],ct).WaitAsync(TimeSpan.FromSeconds(5),ct);
                ping=true;
                count=0;
                tick=heartbeat.WaitForNextTickAsync(ct).AsTask();
                continue;
            }
            var (type,data)=await read;
            if(++count>48)throw new IOException();
            if(type==208 && data.Length==0)ping=false;
            if(type==48 && data.Length==inbox.Length+88 && data.AsSpan().StartsWith(inbox)){
                var answer=box.Answer(data[inbox.Length..],DiscoveryBox.Now,route,hint);
                if(answer!=null)await Send(s,48,[..Field(topic+"B"),..answer],ct).WaitAsync(TimeSpan.FromSeconds(5),ct);
            }
            read=Read(s,ct);
        }
    }
    public static async Task Run(byte[] key,DirectRoute route,Action<byte[]> hint,Action<string> report,CancellationToken ct)
    {
        try{
            int delay=2;
            while(!ct.IsCancellationRequested){
                try {
                    await Listen(new DiscoveryBox(key),route,hint,report,ct);
                    delay=2;
                } catch(Exception e) when(e is IOException or AuthenticationException or SocketException or
                    OperationCanceledException or TimeoutException or InvalidDataException or CryptographicException) {
                    if(ct.IsCancellationRequested)return;
                    report("自动发现暂不可用 · 正在重试，仍可尝试直连");
                    await Task.Delay(TimeSpan.FromSeconds(delay),ct);
                    delay=Math.Min(45,delay*2);
                }
            }
        } catch(OperationCanceledException) when(ct.IsCancellationRequested){}
        finally {CryptographicOperations.ZeroMemory(key);}
    }
}
