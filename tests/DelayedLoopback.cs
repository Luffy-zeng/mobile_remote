using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Threading.Channels;

namespace MyRemote;

// Test fixture only. The Android emulator maps 10.0.2.2 to loopback.
// Limit each direction to 20 Mbit/s and delay every datagram by at least
// 20 ms. Never bind or send outside the test machine.
internal sealed class DelayedLoopback : IAsyncDisposable
{
    internal static readonly IPAddress Host=IPAddress.Parse("127.0.0.2");
    static readonly IPEndPoint Destination=new(Host, DirectRoute.Port);
    readonly UdpClient wire=new(new IPEndPoint(IPAddress.Loopback, DirectRoute.Port));
    readonly CancellationTokenSource timeout=new();
    readonly Task worker;
    long sent, received;
    record Packet(IPEndPoint To,byte[] Bytes,long Due);
    public DelayedLoopback()
    {
        wire.Client.ReceiveBufferSize=2*1024*1024;
        worker=Run(timeout.Token);
    }
    async Task Deliver(ChannelReader<Packet> queue,CancellationToken cancel)
    {
        await foreach(var p in queue.ReadAllAsync(cancel)){
            while(p.Due>Stopwatch.GetTimestamp()){
                int ms=(int)Math.Ceiling((p.Due-Stopwatch.GetTimestamp())*1000.0/Stopwatch.Frequency);
                await Task.Delay(Math.Max(ms,1),cancel);
            }
            await wire.SendAsync(p.Bytes,p.To,cancel);
            if(p.To.Equals(Destination))received+=p.Bytes.Length;
            else sent+=p.Bytes.Length;
        }
    }
    async Task Run(CancellationToken cancel)
    {
        var q=System.Threading.Channels.Channel.CreateBounded<Packet>(1024);
        var pump=Deliver(q.Reader,cancel);
        IPEndPoint? phone=null;
        long[] next=new long[2];
        try {
            while(!pump.IsCompleted){
                var d=await wire.ReceiveAsync(cancel);
                bool video=d.RemoteEndPoint.Equals(Destination);
                if(!video){
                    if(!d.RemoteEndPoint.Address.Equals(IPAddress.Loopback))continue;
                    phone=d.RemoteEndPoint;
                }
                if(phone==null)continue;
                int i=video?0:1;
                long now=Stopwatch.GetTimestamp();
                next[i]=Math.Max(now,next[i])+d.Buffer.Length*Stopwatch.Frequency/2500000;
                await q.Writer.WriteAsync(new Packet(video?phone:Destination,d.Buffer,
                    next[i]+Stopwatch.Frequency/50),cancel);
            }
        } finally { q.Writer.TryComplete();await pump; }
    }
    public async ValueTask DisposeAsync()
    {
        timeout.Cancel();
        try {await worker;} catch(OperationCanceledException){}
        finally {wire.Dispose();timeout.Dispose();}
        Console.WriteLine($"DELAYED LOOPBACK downstream={sent} upstream={received}");
        if(sent<1024*1024||received<1024)throw new Exception("Insufficient delayed traffic");
    }
}
