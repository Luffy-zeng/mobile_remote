using System.IO;
using System.Runtime.InteropServices;
using System.Security.Cryptography;

namespace MyRemote;

// The QUIC transport is a stream inside this process. It has no local proxy
// port. Only the explicitly enabled, previously authorized MR03 route uses it.
internal sealed class InternetStream : Stream
{
    static class Native
    {
        const string Module = "myremote-internet";
        static Native()
        {
            var assembly = typeof(InternetStream).Assembly;
            NativeLibrary.SetDllImportResolver(assembly, (name, _, _) => name == Module ? Library.Value : IntPtr.Zero);
        }
        static readonly Lazy<IntPtr> Library = new(() =>
        {
            var assembly = typeof(InternetStream).Assembly;
            using var dll = assembly.GetManifestResourceStream("MyRemote.mrnet.dll") ??
                throw new InvalidOperationException("此版本缺少互联网模块，请更新电脑端。");
            byte[] hash = SHA256.HashData(dll);
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "MyRemote","modules");
            Directory.CreateDirectory(dir);
            string path = Path.Combine(dir,Convert.ToHexString(hash)+".dll");
            if (!File.Exists(path))
            {
                string tmp = path+"."+Guid.NewGuid().ToString("N");
                try
                {
                    using (var file = File.Open(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None))
                    { dll.Position=0; dll.CopyTo(file); }
                    try {File.Move(tmp,path);} catch(IOException) when(File.Exists(path)) {}
                }
                finally {if(File.Exists(tmp))File.Delete(tmp);}
            }
            using var check = File.Open(path,FileMode.Open,FileAccess.Read,FileShare.Read);
            if (!CryptographicOperations.FixedTimeEquals(hash,SHA256.HashData(check)))
                throw new InvalidOperationException("互联网模块完整性校验失败，未载入。");
            // The only dependencies of mrnet.dll are Windows system DLLs.
            var module=LoadLibraryExW(path,IntPtr.Zero,0x800);
            if (module==IntPtr.Zero) throw new InvalidOperationException("无法加载内置互联网模块。");
            return module;
        });
        [DllImport("kernel32.dll", ExactSpelling=true, CharSet=CharSet.Unicode)]
        private static extern IntPtr LoadLibraryExW(string path,IntPtr file,uint flags);
        [DllImport(Module)] internal static extern int mr_host([In] byte[] key,int n,[In] byte[] targets,int size);
        [DllImport(Module)] internal static extern int mr_assisted([In] byte[] key,int n,[In] byte[] targets,int size,
            [In] byte[] phone,int len,int seconds);
        [DllImport(Module)] internal static extern void mr_hint(int id,[In] byte[] phone,int n);
        [DllImport(Module)] internal static extern int mr_status(int id);
        [DllImport(Module)] internal static extern int mr_direct(int id);
        [DllImport(Module)] internal static extern void mr_stop(int id);
        [DllImport(Module)] internal static extern int mr_write(int id,IntPtr data,int n);
        [DllImport(Module)] internal static extern int mr_read(int id,IntPtr data,int n);
    }

    int id;
    InternetStream(int handle) => id = handle;
    public bool Direct => Native.mr_direct(Volatile.Read(ref id)) == 1;
    public static async Task<Session.Pipe> Accept(PersonalHost host, DirectRoute route, Action ready, CancellationToken ct, ReturnPath? assist=null,Action<string>? report=null)
    {
        ct.ThrowIfCancellationRequested();
        var bind=DirectRoute.Pack(route.Bind);
        if(bind.Length==0)throw new InvalidOperationException("网卡不可用，请重新选择家庭网卡。");
        var key=host.CopyInternetKey();
        int handle;
        try {
            int seconds=assist?.Seconds??0;
            handle=seconds>0 ? Native.mr_assisted(key,key.Length,bind,bind.Length,assist!.Phone.GetAddressBytes(),16,seconds)
                : Native.mr_host(key,key.Length,bind,bind.Length);
        }
        finally {CryptographicOperations.ZeroMemory(key);}
        if(handle<=0) throw new IOException();
        var transport = new InternetStream(handle);
        using var pending=CancellationTokenSource.CreateLinkedTokenSource(ct);
        Task? discovery=null;
        try
        {
            bool announced=false;
            while(true)
            {
                ct.ThrowIfCancellationRequested();
                int state=Native.mr_status(handle);
                if(state<0) throw new IOException("直连启动失败，请检查家庭网卡和 UDP 44230。");
                if(state>=1 && !announced) {
                    ready();announced=true;
                    if(report!=null && state==1){
                        if(route.Advertise.Length==0)report("没有可直连的公网地址 · 可在局域网连接");
                        else discovery=Discovery.Run(host.CopyInternetKey(),route,
                            ip=>Native.mr_hint(handle,ip,ip.Length),report,pending.Token);
                    }
                }
                if(state==2) return new Session.Pipe(null,transport);
                await Task.Delay(125,ct);
            }
        }
        catch {transport.Dispose(); throw;}
        finally {pending.Cancel();if(discovery!=null)await discovery;}
    }
    void Stop()
    {
        int old=Interlocked.Exchange(ref id,0);
        if(old!=0) Native.mr_stop(old);
    }
    protected override void Dispose(bool disposing) {Stop();base.Dispose(disposing);}
    unsafe int Transfer(ReadOnlyMemory<byte> bytes,bool send,CancellationToken token)
    {
        if(bytes.Length==0)return 0;
        token.ThrowIfCancellationRequested();
        using var cancel=token.Register(Stop);
        using var memory=bytes.Pin();
        int result=send?Native.mr_write(id,(IntPtr)memory.Pointer,bytes.Length):
            Native.mr_read(id,(IntPtr)memory.Pointer,bytes.Length);
        token.ThrowIfCancellationRequested();
        if(result<0 || (send && result!=bytes.Length))throw new IOException("互联网连接已中断");
        return result;
    }
    public override ValueTask<int> ReadAsync(Memory<byte> data,CancellationToken ct=default)=>
        new(Task.Run(()=>Transfer(data,false,ct),ct));
    public override ValueTask WriteAsync(ReadOnlyMemory<byte> data,CancellationToken ct=default)=>
        new(Task.Run(()=>{Transfer(data,true,ct);},ct));
    public override int Read(byte[] b,int offset,int count)=>Transfer(b.AsMemory(offset,count),false,default);
    public override void Write(byte[] b,int offset,int count)=>Transfer(b.AsMemory(offset,count),true,default);
    public override bool CanRead=>true;
    public override bool CanWrite=>true;
    public override bool CanSeek=>false;
    public override long Length=>throw new NotSupportedException();
    public override long Position{get=>throw new NotSupportedException();set=>throw new NotSupportedException();}
    public override void Flush(){}
    public override long Seek(long offset,SeekOrigin origin)=>throw new NotSupportedException();
    public override void SetLength(long length)=>throw new NotSupportedException();
}
