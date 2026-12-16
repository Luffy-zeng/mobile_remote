using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace MyRemote;

// Snapshot only the owner's selected adapter. No public address service, gateway
// configuration, DNS publication or implicit firewall change is involved.
internal sealed record DirectRoute(IPAddress[] Bind, IPAddress[] Advertise)
{
    internal const int Port = 44230;
    public override string ToString() => "Direct QUIC";
    public static bool Global(IPAddress ip)
    {
        var b=ip.GetAddressBytes();
        if(b.Length==16)
            return (b[0]&0xe0)==0x20 && !(b[0]==0x20 && b[1]==1 && b[2]==13 && b[3]==184);
        return b[0] is >0 and <224 and not 10 and not 127 &&
            !(b[0]==100 && b[1] is >=64 and <=127) &&
            !(b[0]==169 && b[1]==254) && !(b[0]==172 && b[1] is >=16 and <=31) &&
            !(b[0]==192 && (b[1]==168 || (b[1]==0 && b[2] is 0 or 2))) &&
            !(b[0]==198 && (b[1] is 18 or 19 || (b[1]==51 && b[2]==100))) &&
            !(b[0]==203 && b[1]==0 && b[2]==113);
    }
    public static DirectRoute Detect(Adapter local)
    {
        var bind=new List<IPAddress>();
        if(!local.IP.Equals(IPAddress.None))bind.Add(local.IP);
        try {
            var nic=NetworkInterface.GetAllNetworkInterfaces().FirstOrDefault(n=>
                n.OperationalStatus==OperationalStatus.Up && n.GetIPProperties().UnicastAddresses
                    .Any(u=>u.Address.Equals(local.IP)));
            if(nic!=null) {
                var preferred=nic.GetIPProperties().UnicastAddresses
                    .Where(u=>u.Address.AddressFamily==AddressFamily.InterNetworkV6 && Global(u.Address)
                        && u.DuplicateAddressDetectionState==DuplicateAddressDetectionState.Preferred)
                    .OrderBy(u=>u.SuffixOrigin==SuffixOrigin.Random)
                    .ThenByDescending(u=>u.AddressPreferredLifetime).FirstOrDefault();
                if(preferred!=null && !bind.Contains(preferred.Address))bind.Insert(0,preferred.Address);
            }
        } catch(NetworkInformationException) { /* Adapter changed while taking the snapshot. */ }
        return new(bind.ToArray(),bind.Where(Global).ToArray());
    }
    public static byte[] Pack(IEnumerable<IPAddress> addresses) =>
        addresses.SelectMany(a=>a.MapToIPv6().GetAddressBytes()).ToArray();
    public string Summary => Advertise.Any(a=>a.AddressFamily==AddressFamily.InterNetworkV6)
        ? "检测到公网 IPv6 地址 · 待外网验证" : Advertise.Length>0 ? "检测到公网 IPv4 地址 · 待外网验证" : "所选网卡无公网地址 · 请检查路由器";
    public string Instructions()
    {
        var v6=Advertise.FirstOrDefault(a=>a.AddressFamily==AddressFamily.InterNetworkV6);
        var v4=Bind.FirstOrDefault(a=>a.AddressFamily==AddressFamily.InterNetwork);
        var lines=new List<string>{"仅在你管理的家庭网络上使用。程序不会自动修改防火墙或路由器。"};
        if(v6!=null)lines.Add($"优先使用 IPv6\n路由器的 IPv6 防火墙仅允许 UDP {Port} 到这台电脑的地址\n{v6}\n不需要 IPv6 端口映射。两端须有 IPv6，前缀变化后在家重新连接同步。");
        if(v4!=null)lines.Add(Global(v4) ? $"电脑公网 IPv4 为 {v4}。仅需允许本机 UDP {Port}。" :
            $"IPv4 备用方案\n在路由器查看 WAN IPv4。仅当它是公网地址时，把 UDP {Port} 转发到 {v4} 的同一端口，建议固定内网地址。在手机「直连地址」填公网 IP 或自家 DDNS。若 WAN 为 10.x、172.16–31.x、192.168.x、100.64–127.x 等，请向运营商确认公网接入。");
        lines.Add("在 Windows 防火墙中仅为本程序、家庭专用网络放行对应 UDP 端口。不要启用 DMZ、关闭防火墙或转发 44228、44229。");
        lines.Add("离家前关闭手机 Wi-Fi，用移动数据连接并看到实时画面才能确认外网可用。若没有可达的公网地址，双方无法在零中继下建立直连。");
        return string.Join("\n\n",lines);
    }
}
