using System.Buffers.Binary;
using System.IO;
using System.Security.Cryptography;
using System.Text;

namespace MyRemote;

// Wire v1: one reader and one writer. All integers use network byte order.
internal sealed class Channel : IDisposable
{
    readonly Stream stream;
    internal InternetStream? Internet => stream as InternetStream;
    internal bool Limited { get; set; }
    readonly AesGcm tx, rx;
    readonly byte[] ticket;
    public byte[] PeerIdentity { get; private init; } = [];
    public string CheckCode { get; private init; } = "";
    public byte[] CopyTicket() => ticket.ToArray();
    public static string ResumeRoom(byte[] ticket) => Convert.ToHexString(SHA256.HashData(ticket).AsSpan(0, 16));
    ulong sent, received;
    public static string Code() => RandomNumberGenerator.GetInt32(100000000).ToString("D8");

    Channel(Stream stream, byte[] keys)
    {
        this.stream = stream;
        tx = new AesGcm(keys.AsSpan(0, 32), 16);
        rx = new AesGcm(keys.AsSpan(32, 32), 16);
        ticket = keys[64..96];
        CryptographicOperations.ZeroMemory(keys);
    }

    static async Task<byte[]> ReadPacket(Stream stream, int limit, CancellationToken ct)
    {
        byte[] size = new byte[4];
        await stream.ReadExactlyAsync(size, ct);
        int n = BinaryPrimitives.ReadInt32BigEndian(size);
        if (n < 1 || n > limit) throw new InvalidDataException("消息长度无效");
        byte[] buffer = new byte[n];
        await stream.ReadExactlyAsync(buffer, ct);
        return buffer;
    }

    public static Task<Channel> Pair(Stream stream, string pc, string phone, CancellationToken ct)
        => Handshake(stream, pc + phone, null, ct);

    public static async Task<Channel> Resume(Stream stream, byte[] ticket, byte[] passwordKey, CancellationToken ct)
    {
        if (ticket.Length != 32 || passwordKey.Length != 32) throw new CryptographicException();
        byte[] binding = HMACSHA256.HashData(ticket, passwordKey);
        try { return await Handshake(stream, "", binding, ct); }
        finally { CryptographicOperations.ZeroMemory(binding); }
    }

    public static async Task<Channel> Personal(Stream stream, byte[] passwordKey, ECDsa identity, CancellationToken ct)
    {
        if (passwordKey.Length != 32) throw new CryptographicException();
        byte[] binding = HMACSHA256.HashData(passwordKey, "MyRemote/personal/3"u8);
        try { return await Handshake(stream, "", binding, ct, identity); }
        finally { CryptographicOperations.ZeroMemory(binding); }
    }

    static async Task<Channel> Handshake(Stream stream, string codes, byte[]? binding, CancellationToken ct, ECDsa? identity = null)
    {
        using var dh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        using var temporary = identity == null ? ECDsa.Create(ECCurve.NamedCurves.nistP256) : null;
        var signer = identity ?? temporary!;
        byte[] version = identity != null ? "MR03"u8.ToArray() : binding == null ? "MR01"u8.ToArray() : "MR02"u8.ToArray();
        byte[] hello = [.. version, .. dh.ExportSubjectPublicKeyInfo(), .. signer.ExportSubjectPublicKeyInfo()];
        byte[] packet = new byte[hello.Length + 4];
        BinaryPrimitives.WriteInt32BigEndian(packet, hello.Length);
        hello.CopyTo(packet, 4);
        await stream.WriteAsync(packet, ct);
        var peer = await ReadPacket(stream, 186, ct);
        if (peer.Length != 186 || !peer.AsSpan(0, 4).SequenceEqual(version))
            throw new InvalidDataException("协议不兼容");
        using var peerDh = ECDiffieHellman.Create();
        using var peerSign = ECDsa.Create();
        peerDh.ImportSubjectPublicKeyInfo(peer.AsSpan(4, 91), out int n);
        peerSign.ImportSubjectPublicKeyInfo(peer.AsSpan(95), out int m);
        if (n != 91 || m != 91 || peerSign.ExportParameters(false).Curve.Oid.Value != "1.2.840.10045.3.1.7")
            throw new CryptographicException();
        byte[] transcript = SHA256.HashData([.. hello, .. peer]);
        byte[] pass = binding == null
            ? Rfc2898DeriveBytes.Pbkdf2(codes, transcript, 150000, HashAlgorithmName.SHA256, 32)
            : HMACSHA256.HashData(binding, transcript);
        byte[] secret = dh.DeriveRawSecretAgreement(peerDh.PublicKey);
        byte[] keys = HKDF.DeriveKey(HashAlgorithmName.SHA256, secret, 96, pass, "MyRemote/1"u8.ToArray());
        CryptographicOperations.ZeroMemory(secret);
        CryptographicOperations.ZeroMemory(pass);
        var channel = new Channel(stream, keys)
        {
            PeerIdentity = SHA256.HashData(peerSign.ExportSubjectPublicKeyInfo()),
            CheckCode = Convert.ToHexString(transcript.AsSpan(0, 4)).Insert(4, " ")
        };
        try
        {
            var proof = await channel.Receive(ct);
            var der = DSASignatureFormat.Rfc3279DerSequence;
            if (proof[0] != 1 || !peerSign.VerifyData(new byte[] { 1 }.Concat(transcript).ToArray(),
                    proof.AsSpan(1), HashAlgorithmName.SHA256, der)) throw new CryptographicException();
            byte[] signed = signer.SignData(new byte[] { 2 }.Concat(transcript).ToArray(), HashAlgorithmName.SHA256, der);
            await channel.Send(2, signed, ct);
            return channel;
        }
        catch { channel.Dispose(); throw; }
    }

    static byte[] Nonce(ulong index)
    {
        var nonce = new byte[12];
        BinaryPrimitives.WriteUInt64BigEndian(nonce.AsSpan(4), index);
        return nonce;
    }

    public async Task Send(byte kind, ReadOnlyMemory<byte> data, CancellationToken ct)
    {
        if (data.Length > 2097152) throw new InvalidDataException("视频帧过大");
        byte[] plain = new byte[1 + data.Length];
        plain[0] = kind;
        data.Span.CopyTo(plain.AsSpan(1));
        byte[] packet = new byte[4 + plain.Length + 16];
        BinaryPrimitives.WriteInt32BigEndian(packet, packet.Length - 4);
        tx.Encrypt(Nonce(checked(sent++)), plain, packet.AsSpan(4, plain.Length), packet.AsSpan(4 + plain.Length));
        if (kind is 4 or 7) CryptographicOperations.ZeroMemory(plain);
        await stream.WriteAsync(packet, ct);
    }

    public async Task<byte[]> Receive(CancellationToken ct)
    {
        var packet = await ReadPacket(stream, 8192, ct);
        if (packet.Length < 17) throw new InvalidDataException();
        byte[] plain = new byte[packet.Length - 16];
        rx.Decrypt(Nonce(checked(received++)), packet.AsSpan(0, plain.Length), packet.AsSpan(plain.Length), plain);
        return plain;
    }

    public void Dispose() { tx.Dispose(); rx.Dispose(); CryptographicOperations.ZeroMemory(ticket); }
}
