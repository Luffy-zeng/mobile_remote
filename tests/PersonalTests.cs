using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace MyRemote;

// All routes use the production listener and authentication path. Never
// capture a display, inject input, or load the owner's password or identity.
internal static class PersonalTests
{
    public static async Task<int> Run(string mode, int port)
    {
        bool emulator = mode.StartsWith("android");
        bool delayed = mode=="android-delayed";
        bool pauseTest = mode=="android-lock";
        bool wan = mode=="android-internet" || delayed || pauseTest;
        using var localDone = new CancellationTokenSource();
        string name = Path.GetFullPath($".work/personal-test-{Guid.NewGuid():N}");
        string profile = name + ".bin", secret = name + ".pw";
        int expected=emulator?3:2;
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(emulator ? 390 : 75));
        var pw = new PersonalPassword(secret);
        int requests=0, allowed=0, attempts=0, ended=0;
        string relay="", access="";
        X509ChainPolicy? trust=null;
        if (port>0)
        {
            relay="127.0.0.1:"+port;
            access=Environment.GetEnvironmentVariable("MR_TEST_ACCESS")!;
            var cert=X509Certificate2.CreateFromPem(File.ReadAllText(".work/personal.crt"));
            trust=new X509ChainPolicy { TrustMode=X509ChainTrustMode.CustomRootTrust,RevocationMode=X509RevocationMode.NoCheck };
            trust.CustomTrustStore.Add(cert);
        }
        if(wan)pw.Save("DemoSession953");
        else if(!emulator)pw.Save("Test-Remote-专题321");
        var opt = new Options(new Adapter("loopback", IPAddress.Loopback,"001122334455","192.0.2.255"),"","",relay,"","",access);
        if(wan)opt=opt with { Direct=new DirectRoute([delayed?DelayedLoopback.Host:IPAddress.Loopback],[IPAddress.Parse("10.0.2.2")]) };
        void Report(string s)
        {
            if (s.Contains("在线") || s.Contains("直连已就绪")) Console.WriteLine("READY");
            if (s.Contains("验证失败") || s.Contains("已拒绝")) { ++attempts; Console.WriteLine("REJECTED"); }
            if (s.Contains("离线")) Console.WriteLine("Offline");
            if (s.EndsWith(" fps")) Console.WriteLine("FPS "+s.Split(' ')[^2]);
        }
        async Task<bool> Confirm(string code,CancellationToken ct)
        {
            requests++;
            if (!emulator) return requests>1;
            Console.WriteLine("CHECK "+code);
            for (int i=0;i<200;i++) {
                if(File.Exists(".work/personal.accept")) {
                    string reply=File.ReadAllText(".work/personal.accept").Trim();
                    if (reply==code) return true;
                }
                await Task.Delay(250,ct);
            }
            return false;
        }
        async Task<bool> Share(Channel channel,int height,Action<string> report,CancellationToken ct)
        {
            int n=++allowed;
            Console.WriteLine($"SESSION {n} {height}");
            int frames=0,inputs=0,starts=0;
            DesktopGuard? guard=pauseTest&&n==3?new DesktopGuard(()=>true):null;
            async Task SimulateLock()
            {
                if(guard==null)return;
                while(!File.Exists(".work/test.lock"))await Task.Delay(100,ct);
                guard.SessionLock(true);
                Console.WriteLine("LOCKED");
                while(File.Exists(".work/test.lock"))await Task.Delay(100,ct);
                guard.SessionLock(false);
                Console.WriteLine("UNLOCKED");
            }
            var simulate=SimulateLock();
            async Task Source(Func<byte[],string,Task> push,CancellationToken token)
            {
                starts++;
                if(!emulator){
                    await push([0,0,0,1,9],"test");
                    await Task.Delay(Timeout.Infinite, token);
                }
                else await Video.Run(height,height*16/9,height,true,async (frame,codec)=>{
                    await push(frame,codec);
                    if(wan && frames==0){
                        if(n>1 && channel.Internet?.Direct!=true)throw new Exception("Expected direct-only QUIC");
                        Console.WriteLine("PATH "+(channel.Internet==null?"LAN":"DIRECT"));
                    }
                    if(starts==2 && guard!=null){
                        Console.WriteLine("RESUMED");
                        starts++;
                    }
                    if(++frames==60)Console.WriteLine($"VIDEO {n}");
                },token,channel.Internet);
            }
            bool lost=await Session.StreamFrames(channel,height,report,ct,msg=>{
                if(msg is not [11]) throw new InvalidDataException();
                inputs++;
            },Source,()=>true,guard);
            await simulate;
            if(guard!=null && (starts!=3 || inputs!=1))throw new Exception("Unexpected input or encoder count");
            if(inputs<1|| (emulator && frames<60)) throw new Exception("Missing video or touch input");
            Console.WriteLine($"END {n} frames={frames} taps={inputs} dropped={lost}");
            ++ended;
            if(wan && ended==1)localDone.Cancel();
            if(ended==expected)stop.Cancel();
            return lost;
        }
        try
        {
            string id;
            using(var host=new PersonalHost(profile)){
                id=host.Id;
                Console.WriteLine("ID "+id);
                try {
                    if (wan) {
                        using var once=CancellationTokenSource.CreateLinkedTokenSource(localDone.Token,stop.Token);
                        try {await PersonalSession.Run(opt,host,pw,Report,Confirm,once.Token,Share);}
                        catch(OperationCanceledException) when(localDone.IsCancellationRequested){}
                        if(!host.HasInternet || ended!=1)throw new Exception("No internet binding");
                        using var restarted=new PersonalHost(profile);
                        if(!restarted.HasInternet)throw new Exception("Lost internet credential");
                        if(System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners()
                            .Any(ep=>ep.Port==PersonalSession.Port))throw new Exception("Unexpected direct listener");
                        Console.WriteLine("INTERNET ONLY");
                        await using var latency=delayed?new DelayedLoopback():null;
                        await PersonalSession.Run(opt with {Internet=true},restarted,pw,Report,Confirm,stop.Token,Share);
                    } else await PersonalSession.Run(opt,host,pw,Report,Confirm,stop.Token,Share,trust);
                }
                catch(OperationCanceledException) when(ended==expected && stop.IsCancellationRequested) {}
            }
            if(ended!=expected||allowed!=expected||requests!=(emulator?1:2)||attempts!=(emulator?0:4))
                throw new Exception($"Invalid authorization counts {ended}/{allowed}/{requests}/{attempts}");
            using(var reopened=new PersonalHost(profile)){
                if(!reopened.HasPhone||reopened.Id!=id)throw new Exception("Lost persistent identity");
                reopened.Revoke();
            }
            using(var revoked=new PersonalHost(profile)){
                if(revoked.HasPhone||revoked.HasInternet||revoked.Id!=id)throw new Exception("Revoke failure");
            }
            var blob=File.ReadAllBytes(profile);
            blob[^1]^=1;File.WriteAllBytes(profile,blob);
            try {using var broken=new PersonalHost(profile);throw new Exception("Tampered identity loaded");}
            catch(CryptographicException){}
            if(System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners()
                .Any(ep=>ep.Port==PersonalSession.Port&&ep.Address.Equals(IPAddress.Loopback)))
                throw new Exception("Password listener left open");
            if(wan) {
                static bool Bound()=>System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties()
                    .GetActiveUdpListeners().Any(ep=>ep.Port==DirectRoute.Port && IPAddress.IsLoopback(ep.Address));
                for(int i=0;i<50 && Bound();i++)await Task.Delay(100);
                if(Bound())throw new Exception("Direct QUIC listener left open");
            }
            Console.WriteLine("PASS personal "+mode+" trust persisted, revoke, tamper rejection, closed listener");
            return 0;
        }
        finally {File.Delete(profile);File.Delete(secret);}
    }
}
