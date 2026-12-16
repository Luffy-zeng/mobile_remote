using System.IO;
using System.Security.Cryptography;
using System.Text;

namespace MyRemote;

// This common factory value is public. It never authorizes a connection on its own.
internal sealed class PersonalPassword(string path)
{
    const string Factory = "/TNa/tKinufW9xb7KTpd4wIe14lhbXgO35FF0ebIR3Y=";
    static readonly byte[] Purpose = "MyRemote/password/v1"u8.ToArray();
    public static readonly PersonalPassword Local = new(Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MyRemote", "personal.bin"));

    public static byte[] Derive(string value)
    {
        if (value.Length is < 1 or > 128 || value.IndexOfAny(['\r','\n','\0']) >= 0)
            throw new ArgumentException("请设置 1 到 128 个字符的单行密码。");
        byte[] utf8 = new UTF8Encoding(false, true).GetBytes(value);
        try { return Rfc2898DeriveBytes.Pbkdf2(utf8, Purpose, 600000, HashAlgorithmName.SHA256, 32); }
        finally { CryptographicOperations.ZeroMemory(utf8); }
    }

    public void Save(string value)
    {
        byte[] key = Derive(value);
        string temp = path + "." + Guid.NewGuid().ToString("N");
        try
        {
            byte[] blob = ProtectedData.Protect(key, Purpose, DataProtectionScope.CurrentUser);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            File.WriteAllBytes(temp, blob);
            File.Move(temp, path, true);
        }
        finally { CryptographicOperations.ZeroMemory(key); if (File.Exists(temp)) File.Delete(temp); }
    }

    public byte[] Load()
    {
        byte[] blob;
        try { blob = File.ReadAllBytes(path); }
        catch (FileNotFoundException) { return Convert.FromBase64String(Factory); }
        catch (DirectoryNotFoundException) { return Convert.FromBase64String(Factory); }
        byte[] key = ProtectedData.Unprotect(blob, Purpose, DataProtectionScope.CurrentUser);
        if (key.Length != 32) throw new CryptographicException();
        return key;
    }

    public bool IsFactory()
    {
        byte[] key = Load();
        try { return CryptographicOperations.FixedTimeEquals(key, Convert.FromBase64String(Factory)); }
        finally { CryptographicOperations.ZeroMemory(key); }
    }
}
