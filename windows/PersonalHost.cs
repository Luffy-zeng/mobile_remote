using System.IO;
using System.Security.Cryptography;

namespace MyRemote;

// Only the signing fingerprint grants authorization. The optional transport
// secret is a separate rendezvous credential, never a replacement for MR03.
internal sealed class PersonalHost : IDisposable
{
    static readonly byte[] Purpose = "MyRemote/identity/3"u8.ToArray();
    readonly string path;
    public ECDsa Identity { get; } = ECDsa.Create(ECCurve.NamedCurves.nistP256);
    byte[] trusted = [];
    byte[] internet = [];
    public bool HasInternet => HasPhone && internet.Length == 64;
    public byte[] CopyInternetKey() => HasInternet ? internet.ToArray() : throw new InvalidOperationException("请先在局域网完成个人密码连接。");
    public string Id { get; }
    public bool HasPhone => trusted.Length == 32;
    public bool Matches(byte[] peer) => HasPhone && CryptographicOperations.FixedTimeEquals(peer, trusted);
    public static string DefaultPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MyRemote", "identity.bin");

    // Never let a second PC window retain an old trust decision or password
    // after the owner changes it in the other window. The OS releases this
    // handle even after abnormal termination. The lock contains no secrets.
    internal static FileStream LockProfile(string path)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        return File.Open(path + ".lock", FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
    }

    public PersonalHost(string path)
    {
        this.path = path;
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        byte[] sealedData;
        try { sealedData = File.ReadAllBytes(path); }
        catch (FileNotFoundException) { Save([], false); Id = Identifier(); return; }
        byte[] data = ProtectedData.Unprotect(sealedData, Purpose, DataProtectionScope.CurrentUser);
        try
        {
            Identity.ImportPkcs8PrivateKey(data, out int n);
            if ((data.Length - n) is not (0 or 32 or 96) || Identity.KeySize != 256) throw new CryptographicException();
            if (data.Length > n) trusted = data[n..(n+32)];
            if (data.Length == n+96) internet = data[(n+32)..];
            Id = Identifier();
        }
        finally { CryptographicOperations.ZeroMemory(data); }
    }
    string Identifier() => Convert.ToHexString(SHA256.HashData(Identity.ExportSubjectPublicKeyInfo())[..8]);
    public void Remember(byte[] peer, byte[]? route = null)
    {
        if (peer.Length != 32 || (HasPhone && (!Matches(peer) || HasInternet || route == null)))
            throw new InvalidOperationException("请先解除原手机授权。");
        if (route != null && route.Length != 64) throw new CryptographicException();
        Save(peer, true, route);
    }
    public void Revoke() => Save([], true);
    void Save(byte[] peer, bool overwrite, byte[]? route=null)
    {
        var key = Identity.ExportPkcs8PrivateKey();
        byte[] data = [..key, ..peer, ..(route ?? [])];
        CryptographicOperations.ZeroMemory(key);
        string temp = path + "." + Guid.NewGuid().ToString("N");
        try
        {
            File.WriteAllBytes(temp, ProtectedData.Protect(data, Purpose, DataProtectionScope.CurrentUser));
            File.Move(temp, path, overwrite);
            trusted = peer.ToArray();
            CryptographicOperations.ZeroMemory(internet);
            internet = route?.ToArray() ?? [];
        }
        finally
        {
            CryptographicOperations.ZeroMemory(data);
            if (File.Exists(temp)) File.Delete(temp);
        }
    }
    public void Dispose() { CryptographicOperations.ZeroMemory(internet); Identity.Dispose(); }
}
