using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;

namespace MyRemote;

internal static class AutoConnect
{
    internal static bool InSubnet(IPAddress local,IPAddress mask,IPAddress peer)
    {
        var a=local.GetAddressBytes();var b=peer.GetAddressBytes();var m=mask.GetAddressBytes();
        if(a.Length!=4 || b.Length!=4 || m.Length!=4 || b[0]>=224 || b[0]==0 || IPAddress.IsLoopback(peer)
            || local.Equals(peer) || m.All(x=>x==0))return false;
        for(int i=0;i<4;i++)if(((a[i]^b[i])&m[i])!=0)return false;
        return true;
    }
    internal static IPAddress Mask(Adapter local) => NetworkInterface.GetAllNetworkInterfaces()
        .SelectMany(n=>n.GetIPProperties().UnicastAddresses).FirstOrDefault(u=>u.Address.Equals(local.IP))?.IPv4Mask
        ?? throw new IOException("网卡已变化");

    // Never disclose a device name, fingerprint or password verifier. For known
    // phones, authenticate both sides of the broadcast with the random LAN key.
    internal static bool Authenticate(byte[] data,byte[] key)
    {
        if(data.Length!=36 || !data.AsSpan().StartsWith("MR16"u8))return false;
        if(key.Length>0 && !CryptographicOperations.FixedTimeEquals(data.AsSpan(20),
            HMACSHA256.HashData(key,data.AsSpan(0,20)).AsSpan(0,16)))return false;
        data[3]=(byte)'R';
        if(key.Length>0)HMACSHA256.HashData(key,data.AsSpan(0,20)).AsSpan(0,16).CopyTo(data.AsSpan(20));
        return true;
    }
    static async Task Announce(Adapter local,PersonalHost host,Action<IPAddress> admit,CancellationToken ct)
    {
        byte[] key=host.HasInternet ? host.CopyInternetKey() : [];
        try {
            var mask=Mask(local);
            using var udp=new UdpClient(AddressFamily.InterNetwork);
            udp.Client.ExclusiveAddressUse=true;
            udp.Client.Bind(new IPEndPoint(IPAddress.Any,PersonalSession.Port));
            long last=0;
            while(true){
                var response=await udp.ReceiveAsync(ct);
                var data=response.Buffer;
                var remote=response.RemoteEndPoint;
                if(!InSubnet(local.IP,mask,remote.Address) || remote.Port<1024 ||
                    Environment.TickCount64-last<90 || !Authenticate(data,key))continue;
                last=Environment.TickCount64;
                admit(remote.Address);
                await udp.SendAsync(data,remote,ct);
            }
        } catch(SocketException){} catch(IOException){} catch(NetworkInformationException){}
        catch(OperationCanceledException) when(ct.IsCancellationRequested){}
        finally {CryptographicOperations.ZeroMemory(key);}
    }
    // Monitor only while waiting. Never tear down an authenticated desktop
    // when an unrelated virtual interface appears or an adapter is renewed.
    static async Task Changed(Adapter local,DirectRoute? route,CancellationToken ct)
    {
        while(true){
            await Task.Delay(TimeSpan.FromSeconds(8),ct);
            try {
                if(local!=Adapter.List().FirstOrDefault())return;
                if(route!=null && !route.Bind.SequenceEqual(DirectRoute.Detect(local).Bind))return;
            } catch(NetworkInformationException){return;}
        }
    }
    // A QUIC endpoint may still be draining after an authenticated disconnect.
    // Keep serving LAN while re-binding, even after repeated transient failures.
    internal static async Task<Session.Pipe> RetryInternet(Func<Task<Session.Pipe>> accept,
        Action<string> report,CancellationToken ct)
    {
        int delay=200;
        while(true){
            ct.ThrowIfCancellationRequested();
            try {return await accept();}
            catch(Exception e) when(!ct.IsCancellationRequested && e is IOException or SocketException){
                if(delay>=800)report("正在恢复互联网连接 · 局域网仍可用");
                await Task.Delay(delay,ct);
                delay=Math.Min(5000,delay*2);
            }
        }
    }
    public static async Task<Session.Pipe> Open(Options settings,PersonalHost host,Action ready,
        Action<string> report,CancellationToken ct)
    {
        using var pending=CancellationTokenSource.CreateLinkedTokenSource(ct);
        var token=pending.Token;
        // Only a client that just completed discovery on this subnet can take
        // the TCP slot. The signed channel still performs full authorization.
        Tuple<IPAddress,long>? recent=null;
        void Admit(IPAddress ip)=>Volatile.Write(ref recent,Tuple.Create(ip,Environment.TickCount64));
        bool Allowed(IPAddress ip){
            var entry=Volatile.Read(ref recent);
            return entry!=null && ip.Equals(entry.Item1) && Environment.TickCount64-entry.Item2<4000;
        }
        var local=settings with {Internet=false,Admit=Allowed};
        Task? beacon=null;
        var lan=Session.Open(local,PersonalSession.Port,()=>{
            beacon=Announce(local.Local,host,Admit,token);
            if(!settings.Internet)ready();
        },token);
        var paths=new List<Task<Session.Pipe>> {lan};
        var route=settings.Internet?DirectRoute.Detect(settings.Local):null;
        var changed=Changed(settings.Local,route,token);
        if(route!=null){
            paths.Add(RetryInternet(()=>InternetStream.Accept(host,route,ready,token,null,report),report,token));
        }
        try {
            while(true){
                var join=Task.WhenAny(paths);
                if(await Task.WhenAny(join,changed)==changed){
                    ct.ThrowIfCancellationRequested();
                    report("正在更新网络地址…");
                    throw new IOException("网络已切换");
                }
                var first=await join;
                paths.Remove(first);
                try {return await first;}
                catch(Exception ex) when(paths.Count>0 && !ct.IsCancellationRequested && ex is IOException or SocketException){
                    report("局域网暂不可用 · 仅等待互联网直连");
                }
            }
        } finally {
            pending.Cancel();
            foreach(var t in paths)try{(await t).Dispose();}catch(Exception) when(token.IsCancellationRequested){}
            if(beacon!=null)await beacon;
        }
    }
}
