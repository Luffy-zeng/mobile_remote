using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Cryptography.X509Certificates;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace MyRemote;

// Loopback only, no desktop capture or operating system input.
internal static class RecoveryTest
{
    const string Sample = "春天 🌱 ABC-900";
    sealed class Drop : Exception { }

    // The ephemeral test CA is trusted only inside this isolated TLS connection.
    internal static async Task<int> Relay(int port)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var ct = deadline.Token;
        using var client = new TcpClient();
        await client.ConnectAsync(IPAddress.Loopback, port, ct);
        using var ssl = new SslStream(client.GetStream());
        using var cert = X509Certificate2.CreateFromPem(File.ReadAllText(".work/test.crt"));
        var trust = new X509ChainPolicy { TrustMode=X509ChainTrustMode.CustomRootTrust, RevocationMode=X509RevocationMode.NoCheck };
        trust.CustomTrustStore.Add(cert);
        await ssl.AuthenticateAsClientAsync(new SslClientAuthenticationOptions {
            TargetHost="localhost", CertificateChainPolicy=trust
        },ct);
        var ticket = Enumerable.Range(0,32).Select(i=>(byte)i).ToArray();
        await Session.JoinRelay(ssl,Channel.ResumeRoom(ticket),Environment.GetEnvironmentVariable("MR_TEST_ACCESS")!,
            ()=>Console.WriteLine("Registered"),ct);
        using var ch = await Channel.Resume(ssl,ticket,PersonalPassword.Derive(Sample),ct);
        if (await ch.Receive(ct) is not [3,1,1]) throw new Exception("Missing encrypted request");
        await ch.Send(4,new byte[]{1},ct);
        if (await ch.Receive(ct) is not [17]) throw new Exception("Missing authenticated stop");
        Console.WriteLine("PASS relay resume");
        return 0;
    }

    static void VerifyStorage(PersonalPassword password, string path)
    {
        var initial = password.Load();
        if (!password.IsFactory() || Convert.ToHexString(SHA256.HashData(initial)) !=
            "450053507898729C22B3FAAFB2379F7063765AB755C328F1169D1D5010586E74")
            throw new Exception("Factory value mismatch");
        // The maintainer can also check the original local specification.
        if (File.Exists("my_remote.md"))
        {
            string factory = Regex.Match(File.ReadAllText("my_remote.md"), @"初始值均为 .(\d+).").Groups[1].Value;
            if (!initial.SequenceEqual(PersonalPassword.Derive(factory)))
                throw new Exception("Local specification mismatch");
        }
        password.Save(Sample);
        var key = password.Load();
        var blob = File.ReadAllBytes(path);
        if (!key.SequenceEqual(PersonalPassword.Derive(Sample)) || blob.AsSpan().IndexOf(key) >= 0 ||
            blob.AsSpan().IndexOf(Encoding.UTF8.GetBytes(Sample)) >= 0) throw new Exception("Storage failure");
        blob[^1] ^= 1;
        File.WriteAllBytes(path,blob);
        try { password.Load(); throw new Exception("Corrupt settings accepted"); }
        catch (CryptographicException) { }
        File.Delete(path);
        Console.WriteLine("PASS factory compatibility, Windows encrypted storage and tamper rejection");
    }

    public static async Task<int> Run(string mode, string phone)
    {
        string path = Path.GetFullPath($".work/verify-{Guid.NewGuid():N}.bin");
        var password = new PersonalPassword(path);
        bool video = mode.StartsWith("android");
        int accepted = 0, input = 0, waits = 0;
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(video ? 185 : 20));
        var opts = new Options(new Adapter("test", IPAddress.Loopback,"001122334455","192.0.2.255"),"12345678",phone,"","","","");
        void Report(string text)
        {
            if (text.StartsWith("等待手机")) Console.WriteLine("Ready");
            if (text.StartsWith("等待重连 · 共享"))
            {
                Console.WriteLine("Recovery open");
                waits++;
                if (mode=="cancel") stop.Cancel();
            }
            if (text.Contains("验证失败")) Console.WriteLine("Rejected");
        }
        async Task<bool> Synthetic(Channel channel, int height, Action<string> report, CancellationToken ct)
        {
            int current = ++accepted;
            Console.WriteLine($"Authenticated {current} {height}p");
            int count = 0;
            var observed = new SortedSet<byte>();
            async Task Source(Func<byte[],string,Task> push,CancellationToken token)
            {
                if (!video)
                {
                    await push([0,0,0,1,9], "fixture");
                    await Task.Delay(Timeout.Infinite,token);
                    return;
                }
                await Video.Run(height,height*16/9,height,true,async (frame,codec) =>
                {
                    await push(frame,codec);
                    if (++count==180 && current==1) throw new Drop();
                },token);
            }
            try
            {
                return await Session.StreamFrames(channel,height,report,ct, msg =>
                {
                    if (!video && msg is not [11]) throw new Exception("Unexpected input");
                    input++;
                    observed.Add(msg[0]);
                },Source,()=>true);
            }
            catch (Drop) { return true; }
            finally
            {
                if(video)Console.WriteLine($"Frames {count}");
                if(video && current==2)Console.WriteLine($"Recovered events {string.Join(",",observed)}");
            }
        }

        try
        {
            if (mode=="factory") VerifyStorage(password,path);
            if (mode is "custom" or "locked" or "android-custom") password.Save(mode=="android-custom"?"DemoSession953":Sample);
            var span = mode=="expired" ? TimeSpan.FromMilliseconds(450) : Session.ResumeWindow;
            try
            {
                await Session.Run(opts, Report, stop.Token, password, Synthetic, span);
                if (mode is "locked" or "expired" or "cancel") throw new Exception("Missing revocation");
            }
            catch (InvalidOperationException e) when (mode=="locked" && e.Message.Contains("3 次")) {}
            catch (TimeoutException) when (mode=="expired") {}
            catch (OperationCanceledException) when (mode=="cancel" && waits==1) {}
            int expected = video ? 2 : mode is "factory" or "custom" ? 3 : 1;
            if (accepted!=expected || waits!=(expected==1?1:expected-1) || (!video && input!=expected))
                throw new Exception($"Invalid state: {accepted} authorized, {waits} waiting, {input} events");
            if (System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners()
                .Any(e=>e.Address.Equals(IPAddress.Loopback)&&e.Port==Session.Port))
                throw new Exception("Listener still open");
            Console.WriteLine($"PASS {mode} authorization, input boundary and closed listener");
            return 0;
        }
        finally { if (File.Exists(path)) File.Delete(path); }
    }
}
