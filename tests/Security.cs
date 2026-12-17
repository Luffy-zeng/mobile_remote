using System.Buffers.Binary;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Authentication;

namespace MyRemote;

internal static class Security
{
    public static async Task<int> RejectUnknownCertificate(int port)
    {
        var local = new Adapter("test",IPAddress.Loopback,"","");
        var opts = new Options(local,Channel.Code(),Channel.Code(),$"localhost:{port}","0123ABCDEF","","");
        using var timeout = new CancellationTokenSource(10000);
        try { await Session.Start(opts,_=>{},timeout.Token); throw new Exception("Untrusted certificate accepted"); }
        catch(AuthenticationException ex) { Console.WriteLine("PASS: Windows refused untrusted TLS certificate. "+ex.Message);return 0; }
    }
    static bool Listening() => System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties()
        .GetActiveTcpListeners().Any(e => e.Address.Equals(IPAddress.Loopback) && e.Port == Session.Port);
    static void CheckDesktop()
    {
        bool safe=true;
        int inputs=0;
        var guard=new DesktopGuard(()=>safe);
        using var capture=new CancellationTokenSource();
        if(!guard.Begin(capture))throw new Exception("Ordinary desktop rejected");
        void Input()=>guard.Command([11],_=>inputs++);
        void Resume(byte[] status)=>guard.Command([19,..status[1..]],_=>throw new Exception("Unfiltered control"));
        Input();
        guard.SessionLock(true);
        guard.End();
        Input();
        if(!capture.IsCancellationRequested || guard.Status() is not [0] || inputs!=1)
            throw new Exception("Lock failed to stop capture or input");
        guard.SessionLock(false);
        var stale=guard.Status()!;
        if(stale.Length!=17||stale[0]!=1)throw new Exception("No challenge");
        safe=false;
        Resume(stale);
        if(guard.Status() is not [0])throw new Exception("Protected desktop exposed");
        safe=true;
        var current=guard.Status()!;
        Resume(stale);
        Input();
        if(guard.CanStream()||inputs!=1)throw new Exception("Reused or queued input");
        Resume(current);
        Input();
        if(!guard.CanStream()||inputs!=2)throw new Exception("No authorized resume");
        Console.WriteLine("PASS lock, secure desktop, encoder stop, blocked input, stale resume rejection");
    }

    static async Task CheckAddresses()
    {
        const long now=1800000000;
        var pc=IPAddress.Parse("2606:4700:4700::1111");
        var mobile=IPAddress.Parse("2001:4860:4860::8888");
        var route=new DirectRoute([pc],[pc]);
        var key=Enumerable.Range(0,64).Select(i=>(byte)i).ToArray();
        var code=ReturnPath.ComputerCode(key,route,now);
        string sdk=File.Exists(".tools/android-35/android.jar")?".tools/android-35/android.jar":
            Path.Combine(Environment.GetEnvironmentVariable("ANDROID_HOME")!,"platforms/android-35/android.jar");
        var info=new System.Diagnostics.ProcessStartInfo("java"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,
            ArgumentList={"-cp",".work/probe;"+sdk,"cn.myremote.AddressCodeProbe",code}
        };
        using var process=System.Diagnostics.Process.Start(info)!;
        var hints=(await process.StandardOutput.ReadToEndAsync()).Split(['\r','\n'],StringSplitOptions.RemoveEmptyEntries);
        await process.WaitForExitAsync();
        if(process.ExitCode!=0||hints.Length!=4||!ReturnPath.Parse(hints[0],key,route,now).Phone.Equals(mobile))
            throw new Exception("Address exchange failed");
        void Reject(string token,DirectRoute target,long time)
        {
            try {ReturnPath.Parse(token,key,target,time);throw new Exception("Invalid phone code accepted");}
            catch(InvalidOperationException){}
        }
        foreach(var invalid in hints.Skip(1))Reject(invalid,route,now);
        var first=hints[0];
        Reject(first[..8]+(first[8]=='A'?'B':'A')+first[9..],route,now);
        Reject(first,route,now+ReturnPath.Ttl);
        Reject(first,route,now-121);
        Reject(first,new DirectRoute([],[]),now);
        Reject(code,route,now);
        key[0]^=1;
        Reject(first,route,now);
        Console.WriteLine("PASS Windows/Android address exchange, expiry, pairing, address mismatch and tamper rejection");
    }

    public static async Task<int> Run()
    {
        CheckDesktop();
        await DiscoveryTests.Run();
        await CheckAddresses();
        foreach (var ip in new[]{"0.0.0.0","127.0.0.1","100.64.1.1","100.127.255.254","169.254.0.1","172.28.0.1",
            "10.3.2.1","192.168.1.1","192.0.2.1","198.51.100.42","203.0.113.7","2001:db8::1","::1","fc00::2","fe80::2","ff02::1"})
            if(DirectRoute.Global(IPAddress.Parse(ip)))throw new Exception("Non-public address selected");
        foreach(var ip in new[]{"1.1.1.1","2606:4700:4700::1111"})
            if(!DirectRoute.Global(IPAddress.Parse(ip)))throw new Exception("Global address suppressed");
        var pressure=new Video.SendPressure();
        for(int step=0;step<2;step++)
        {
            for(int i=0;i<59;i++)if(pressure.Observe(55))throw new Exception("Premature rate change");
            if(!pressure.Observe(55) || pressure.Step!=step+1)throw new Exception("Backpressure ignored");
        }
        for(int i=0;i<3600;i++)pressure.Observe(1);
        if(pressure.Step!=0)throw new Exception("Quality did not recover");
        Console.WriteLine("PASS: public address selection, backpressure step-down and recovery");
        string profile = Path.GetFullPath($".work/lock-test-{Guid.NewGuid():N}");
        try
        {
            using (PersonalHost.LockProfile(profile))
            {
                try
                {
                    using var duplicate = PersonalHost.LockProfile(profile);
                    throw new Exception("Two instances opened the same profile");
                }
                catch (IOException) { }
            }
            using var reopened = PersonalHost.LockProfile(profile);
            Console.WriteLine("PASS: second profile owner denied, clean restart allowed");
        }
        finally { File.Delete(profile + ".lock"); }
        var local = new Adapter("test", IPAddress.Loopback,"001122334455","192.0.2.255");
        var opts = new Options(local,Channel.Code(),Channel.Code(),"","","","");
        // These must fail before any public networking code is loaded.
        var password = new PersonalPassword(profile+".pw");
        async Task RejectInternet(PersonalHost host, string expected)
        {
            using var timeout=new CancellationTokenSource(2500);
            try
            {
                await PersonalSession.Run(opts with {Internet=true},host,password,
                    _=>throw new Exception("Unexpected network access"),(_,_)=>throw new Exception("Unexpected approval"),timeout.Token);
                throw new Exception("Unexpected internet session");
            }
            catch(InvalidOperationException e) when(e.Message.Contains(expected)){}
        }
        try
        {
            byte[] peer=System.Security.Cryptography.RandomNumberGenerator.GetBytes(32);
            byte[] route=System.Security.Cryptography.RandomNumberGenerator.GetBytes(64);
            using(var host=new PersonalHost(profile)){
                await RejectInternet(host,"局域网");
                try{
                    await PersonalSession.Run(opts with {Auto=true},host,password,
                        _=>throw new Exception("Factory listener opened"),(_,_)=>throw new Exception(),default);
                    throw new Exception("Factory authorization accepted");
                }catch(InvalidOperationException e) when(e.Message.Contains("出厂密码")){}
                host.Remember(peer);
            }
            using(var legacy=new PersonalHost(profile)){
                if(!legacy.Matches(peer)||legacy.HasInternet)throw new Exception("Invalid migration");
                legacy.Remember(peer,route);
                await RejectInternet(legacy,"出厂密码");
                if(File.ReadAllBytes(profile).AsSpan().IndexOf(route)>=0)throw new Exception("Plaintext route");
            }
            password.Save("test-only-password");
            using(var saved=new PersonalHost(profile)){
                if(!saved.CopyInternetKey().SequenceEqual(route))throw new Exception("Wrong route");
                saved.Revoke();
            }
            using var revoked=new PersonalHost(profile);
            if(revoked.HasPhone||revoked.HasInternet)throw new Exception("Revoked binding retained");
            await RejectInternet(revoked,"局域网");
            Console.WriteLine("PASS: internet requires binding and changed password, migration preserves trust, revoke removes route");
        }
        finally { File.Delete(profile); File.Delete(profile+".pw"); }
        if (opts.ToString().Contains(opts.Pc) || opts.ToString().Contains(opts.Phone))
            throw new Exception("Credential in diagnostics");
        if (Listening()) throw new Exception("Local test port already in use");
        foreach (int size in new[]{ -1, 0, 187, int.MaxValue, 1 })
        {
            using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            var states = new List<string>();
            var server = Session.Start(opts, states.Add, limit.Token);
            using var client = new TcpClient();
            await client.ConnectAsync(IPAddress.Loopback, Session.Port, limit.Token);
            using var stream = client.GetStream();
            byte[] hello = new byte[190];
            await stream.ReadExactlyAsync(hello,limit.Token);
            if (!hello.AsSpan(4,4).SequenceEqual("MR01"u8)) throw new Exception("Unexpected greeting");
            byte[] header = new byte[size == 1 ? 5 : 4];
            BinaryPrimitives.WriteInt32BigEndian(header,size);
            await stream.WriteAsync(header,limit.Token);
            try { await server; throw new Exception("Invalid header accepted"); }
            catch (InvalidDataException) { }
            if (Listening() || states.Any(s => s.Contains("共享"))) throw new Exception("Unpaired sharing");
            if (await stream.ReadAsync(new byte[1],limit.Token) != 0) throw new Exception("Unpaired data");
        }
        using var cancel = new CancellationTokenSource();
        var pending = Session.Start(opts, _=>{}, cancel.Token);
        cancel.Cancel();
        try { await pending; throw new Exception("Unexpected success"); } catch (OperationCanceledException) { }
        if (Listening()) throw new Exception("Listener not closed");
        foreach (var msg in new byte[][] { [99], [10,0], [11,1], [13], [13,0xff], [14,9] })
        {
            try { Desktop.Apply(msg); throw new Exception("Invalid input accepted"); }
            catch (InvalidDataException) { }
            catch (System.Text.DecoderFallbackException) { }
        }
        Console.WriteLine("PASS: no secret diagnostic fields, malformed lengths and unknown inputs rejected, cancellation closed listener");
        return 0;
    }
}
