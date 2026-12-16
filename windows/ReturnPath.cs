using System.Buffers.Binary;
using System.Net;
using System.Security.Cryptography;

namespace MyRemote;

// An encrypted address hint from the paired phone, never a login credential.
// It is kept only while the foreground channel is enabled.
internal sealed record ReturnPath(IPAddress Phone,long Until)
{
    public override string ToString() => "Paired return path";
    internal const int Ttl=43200;
    public int Seconds => (int)Math.Clamp(Until-DateTimeOffset.UtcNow.ToUnixTimeSeconds(),0,Ttl);
    internal static string ComputerCode(ReadOnlySpan<byte> secret, DirectRoute route,long now)
    {
        var pc=route.Advertise.FirstOrDefault(ip=>ip.AddressFamily==System.Net.Sockets.AddressFamily.InterNetworkV6 && DirectRoute.Global(ip));
        if(pc==null||secret.Length!=64)throw new InvalidOperationException("当前网卡没有可用的公网 IPv6。");
        byte[] key=HMACSHA256.HashData(secret,"My Remote home address v1"u8);
        Span<byte> data=stackalloc byte[24];
        Span<byte> raw=stackalloc byte[52];
        try{
            BinaryPrimitives.WriteInt64BigEndian(data,now+600);
            pc.GetAddressBytes().CopyTo(data[8..]);
            RandomNumberGenerator.Fill(raw[..12]);
            using var aes=new AesGcm(key,16);
            aes.Encrypt(raw[..12],data,raw[12..36],raw[36..],"MRH-"u8);
            return "MRH-"+Convert.ToBase64String(raw).TrimEnd('=').Replace('+','-').Replace('/','_');
        }
        finally{CryptographicOperations.ZeroMemory(key);CryptographicOperations.ZeroMemory(data);}
    }
    internal static ReturnPath Parse(string text,ReadOnlySpan<byte> secret,DirectRoute route,long now)
    {
        const string invalid="双向码无效，请从已绑定的手机重新复制。";
        if(text.Length!=95 || !text.StartsWith("MR5-",StringComparison.Ordinal)||secret.Length!=64)
            throw new InvalidOperationException(invalid);
        Span<byte> raw=stackalloc byte[68];
        if(!Convert.TryFromBase64String(text[4..].Replace('-','+').Replace('_','/')+"=",raw,out int len)||len!=raw.Length||
            Convert.ToBase64String(raw).TrimEnd('=').Replace('+','-').Replace('/','_')!=text[4..])
            throw new InvalidOperationException(invalid);
        byte[] key=HMACSHA256.HashData(secret,"My Remote return address v1"u8);
        Span<byte> data=stackalloc byte[40];
        try{
            using var aes=new AesGcm(key,16);
            aes.Decrypt(raw[..12],raw[12..52],raw[52..],data,"MR5-"u8);
            long expires=BinaryPrimitives.ReadInt64BigEndian(data);
            if(expires<=now || expires>now+Ttl+120)
                throw new InvalidOperationException("双向码已过期或时钟不一致，请核对时间并在手机重新生成。");
            var phone=new IPAddress(data[8..24]);
            var pc=new IPAddress(data[24..]);
            if(!DirectRoute.Global(phone)||phone.Equals(pc)||route.Bind.Contains(phone))
                throw new InvalidOperationException(invalid);
            if(!DirectRoute.Global(pc)||!route.Advertise.Contains(pc))
                throw new InvalidOperationException("电脑地址已变化。请把「电脑地址码」填到手机「直连地址」，再更新双向码。");
            return new(phone,expires);
        }
        catch(CryptographicException){throw new InvalidOperationException(invalid);}
        finally{CryptographicOperations.ZeroMemory(key);CryptographicOperations.ZeroMemory(data);}
    }
}
