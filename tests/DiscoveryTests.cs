using System.Buffers.Binary;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Diagnostics;

namespace MyRemote;

internal static class DiscoveryTests
{
    // Hold the actual UDP loopback port across multiple native bind attempts.
    // A temporary identity plus an empty public route keeps discovery offline.
    static async Task Rebind()
    {
        string path=Path.GetFullPath($".work/discovery-test-{Guid.NewGuid():N}.bin");
        try {
            using var host=new PersonalHost(path);
            host.Remember(RandomNumberGenerator.GetBytes(32),RandomNumberGenerator.GetBytes(64));
            using var held=new System.Net.Sockets.UdpClient(System.Net.Sockets.AddressFamily.InterNetwork);
            held.Client.ExclusiveAddressUse=true;
            held.Client.Bind(new IPEndPoint(IPAddress.Loopback,DirectRoute.Port));
            using var stop=new CancellationTokenSource(10000);
            var ready=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            int calls=0;
            var wait=AutoConnect.RetryInternet(()=>{
                Interlocked.Increment(ref calls);
                return InternetStream.Accept(host,new DirectRoute([IPAddress.Loopback],[]),()=>ready.TrySetResult(),stop.Token);
            },_=>{},stop.Token);
            try {
                await Task.Delay(800);
                if(ready.Task.IsCompleted)throw new Exception("Bound an occupied UDP port");
                held.Dispose();
                await ready.Task.WaitAsync(stop.Token);
                if(calls<2)throw new Exception("No native retry");
            } finally {
                stop.Cancel();
                try{using var pipe=await wait;}catch(OperationCanceledException){}
            }
            Console.WriteLine("PASS native QUIC loopback rebind after real UDP port conflict");
        } finally {File.Delete(path);}
    }

    internal static async Task Run()
    {
        const long now=1800000000;
        byte[] secret=Enumerable.Range(0,64).Select(i=>(byte)i).ToArray();
        var box=new DiscoveryBox(secret);
        var pc=IPAddress.Parse("2606:4700:4700::1111");
        var phone=IPAddress.Parse("2001:4860:4860::8888");
        var route=new DirectRoute([pc],[pc]);
        int calls=0;
        void Hint(byte[] b){
            if(!phone.Equals(new IPAddress(b)))throw new Exception("unexpected target");
            calls++;
        }
        var req=new byte[60];
        BinaryPrimitives.WriteInt64BigEndian(req,now);
        RandomNumberGenerator.Fill(req.AsSpan(8,16));
        byte[] packet=box.Seal("request",req);
        if(packet.Length!=88 || packet.AsSpan().IndexOf(req.AsSpan(8,16))>=0 ||
            box.Open("answer",packet,now)!=null || box.Open("request",packet,now-61)!=null ||
            box.Open("request",packet,now+61)!=null || new DiscoveryBox(new byte[64]).Open("request",packet,now)!=null ||
            box.Topic(now/3600)==box.Topic(now/3600+1))throw new Exception("envelope separation");
        for(int i=0;i<packet.Length;i++){
            packet[i]^=1;
            if(box.Answer(packet,now,route,Hint)!=null)throw new Exception("tampered request");
            packet[i]^=1;
        }
        var reply=box.Answer(packet,now,route,Hint)!;
        if(reply==null || reply.AsSpan().IndexOf(pc.GetAddressBytes())>=0)throw new Exception("address disclosure");
        using var proc=Process.Start(new ProcessStartInfo("java"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,
            ArgumentList={"-cp",".work/probe","cn.myremote.DiscoveryProbe",
                Convert.ToBase64String(reply),Convert.ToBase64String(req,8,16),box.Topic(now/3600)}
        })!;
        string line=(await proc.StandardOutput.ReadToEndAsync()).Trim();
        await proc.WaitForExitAsync();
        if(proc.ExitCode!=0)throw new Exception("mobile validation failed");
        byte[] proof=Convert.FromBase64String(line);
        var other=new DiscoveryBox(secret);
        other.Answer(packet,now,route,Hint);
        other.Answer(proof,now,route,Hint);
        proof[^1]^=1;box.Answer(proof,now,route,Hint);proof[^1]^=1;
        box.Answer(proof,now+21,route,Hint);
        if(calls!=0)throw new Exception("proof accepted without matching challenge");
        box.Answer(proof,now,route,Hint);
        box.Answer(proof,now,route,Hint);
        box.Answer(packet,now+1,route,Hint);
        box.Answer(proof,now+1,route,Hint);
        if(calls!=1)throw new Exception("replay or interop error");
        foreach(byte[] frame in new byte[][]{[48,128,0],[48,40,1],[48]}){
            try {await Discovery.Read(new MemoryStream(frame),default);throw new Exception("bad MQTT framing");}
            catch(InvalidDataException){}catch(EndOfStreamException){}
        }
        Console.WriteLine("PASS discovery: Android/Windows GCM, clock, topic rotation, wrong key, 88 mutations, MQTT bounds, challenge and replay");
        var local=IPAddress.Parse("192.168.10.3");
        var mask=IPAddress.Parse("255.255.255.0");
        if(AutoConnect.InSubnet(local,mask,local)||AutoConnect.InSubnet(local,mask,phone)||
            AutoConnect.InSubnet(local,mask,IPAddress.Parse("192.168.1.3"))||
            !AutoConnect.InSubnet(local,mask,IPAddress.Parse("192.168.10.4")))throw new Exception("LAN scope");
        byte[] lan=[.."MR16"u8,..RandomNumberGenerator.GetBytes(16),..new byte[16]];
        if(AutoConnect.Authenticate(lan,secret))throw new Exception("missing LAN MAC accepted");
        HMACSHA256.HashData(secret,lan.AsSpan(0,20)).AsSpan(0,16).CopyTo(lan.AsSpan(20));
        if(!AutoConnect.Authenticate(lan,secret)||lan[3]!='R'||AutoConnect.Authenticate(lan,secret)||
           !CryptographicOperations.FixedTimeEquals(HMACSHA256.HashData(secret,lan.AsSpan(0,20)).AsSpan(0,16),lan.AsSpan(20)))
            throw new Exception("LAN response forgery");
        int attempts=0;
        using var timeout=new CancellationTokenSource(5000);
        using var retried=await AutoConnect.RetryInternet(()=>++attempts<3
            ? Task.FromException<Session.Pipe>(new IOException())
            : Task.FromResult(new Session.Pipe(null,Stream.Null)),_=>{},timeout.Token);
        if(attempts!=3)throw new Exception("QUIC rebind failed");
        using var stop=new CancellationTokenSource(50);
        try{
            using var unexpected=await AutoConnect.RetryInternet(()=>
                Task.FromException<Session.Pipe>(new IOException()),_=>{},stop.Token);
            throw new Exception("Retry did not stop");
        }catch(OperationCanceledException) when(stop.IsCancellationRequested){}
        Console.WriteLine("PASS QUIC transient rebind retry and cancellation");
        await Rebind();
        Console.WriteLine("PASS LAN scope, rejected unsigned request and reflected reply");
    }
}
