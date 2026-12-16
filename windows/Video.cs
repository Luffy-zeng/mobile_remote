using System.Diagnostics;
using System.IO;
using System.Runtime.CompilerServices;

namespace MyRemote;

internal static class Video
{
    // Use an explicit executable from the application directory or installed PATH.
    static string Encoder()
    {
        var paths = new[] { AppContext.BaseDirectory }.Concat(
            (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';'));
        foreach (var dir in paths.Where(Path.IsPathFullyQualified))
        {
            string path = Path.Combine(dir, "ffmpeg.exe");
            if (File.Exists(path)) return path;
        }
        throw new FileNotFoundException("未找到 ffmpeg.exe，请将它放在 MyRemote.exe 旁。");
    }

    // The bitstream filter inserts an AUD before every access unit. Split on the
    // next AUD, even when the Annex B prefix straddles two pipe reads.
    internal static async IAsyncEnumerable<byte[]> Frames(Stream pipe,
        [EnumeratorCancellation] CancellationToken ct)
    {
        byte[] buffer = new byte[65536];
        using var frame = new MemoryStream(262144);
        int zeros = 0, prefix = 0;
        while (true)
        {
            int n = await pipe.ReadAsync(buffer, ct);
            if (n == 0) break;
            int start = 0;
            for (int i = 0; i < n; i++)
            {
                byte b = buffer[i];
                if (prefix != 0 && (b & 31) == 9)
                {
                    frame.Write(buffer, start, i - start);
                    if (frame.Length > prefix)
                    {
                        frame.SetLength(frame.Length - prefix);
                        yield return frame.ToArray();
                    }
                    frame.SetLength(0);
                    frame.Write(new byte[] {0, 0, 0, 1});
                    start = i;
                }
                prefix = b == 1 && zeros >= 2 ? Math.Min(zeros, 3) + 1 : 0;
                zeros = b == 0 ? zeros + 1 : 0;
            }
            frame.Write(buffer, start, n - start);
            if (frame.Length > 2097152) throw new InvalidDataException("编码帧超过上限");
        }
        if (frame.Length > 5) yield return frame.ToArray();
    }

    public static async Task Run(int height, int sourceW, int sourceH, bool testPattern,
        Func<byte[],string,Task> push, CancellationToken ct, InternetStream? internet = null)
    {
        // A slower path sheds bitrate without changing the decoder dimensions.
        var pressure=new SendPressure();
        while (true) {
            ct.ThrowIfCancellationRequested();
            try {
                await Encode(height, sourceW, sourceH, testPattern, push, ct, internet, pressure);
                return;
            } catch (Reconfigure) { ct.ThrowIfCancellationRequested(); }
        }
    }
    sealed class Reconfigure : Exception { }
    internal sealed class SendPressure
    {
        public int Step {get;private set;}
        int samples,slow,good;
        public bool Observe(double ms)
        {
            if(ms>=25)slow++;
            if(++samples<60)return false;
            int old=Step;
            if(slow>=12){Step=Math.Min(2,Step+1);good=0;}
            else if(slow<=1 && ++good>=30){Step=Math.Max(0,Step-1);good=0;}
            else if(slow>1)good=0;
            samples=slow=0;
            return old!=Step;
        }
    }
    static async Task Encode(int height, int sourceW, int sourceH, bool testPattern,
        Func<byte[],string,Task> push, CancellationToken ct, InternetStream? internet, SendPressure pressure)
    {
        string file = Encoder();
        int width = height * 16 / 9;
        string rate = height == 1440 ? "22M" : "12M";
        int fps=pressure.Step==2 ? 40 : 60;
        if(internet!=null) rate=(height==1440 ? 12 : 8)/(1<<pressure.Step)+"M";
        bool native = width == sourceW && height == sourceH;
        string scale = native ? "" :
            $"scale={width}:{height}:force_original_aspect_ratio=decrease:force_divisible_by=2:flags=fast_bilinear,pad={width}:{height}:(ow-iw)/2:(oh-ih)/2,";
        string capture = testPattern
            ? $"-re -f lavfi -i testsrc2=size={width}x{height}:rate={fps} "
            : $"-f lavfi -i ddagrab=framerate={fps}:draw_mouse=1 ";
        string filter = testPattern ? "" : $"-vf hwdownload,format=bgra,{scale}format=nv12 ";
        string nv = "-c:v h264_nvenc -preset p2 -tune ull -zerolatency 1 -delay 0 ";
        string sw = "-c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p ";
        var modes = new List<(string label, string options)>();
        if (native || testPattern) modes.Add(("NVENC", capture + nv));
        if (!testPattern)
        {
            modes.Add(("NVENC", capture + filter + nv));
            modes.Add(("Quick Sync", capture + filter + "-c:v h264_qsv -preset veryfast -async_depth 1 -look_ahead 0 "));
            modes.Add(("AMF", capture + filter + "-c:v h264_amf -usage ultralowlatency -quality speed "));
        }
        modes.Add(("x264", capture + filter + sw));
        if (!testPattern)
            modes.Add(("GDI · x264", $"-f gdigrab -framerate {fps} -draw_mouse 1 -offset_x 0 -offset_y 0 -video_size {sourceW}x{sourceH} -i desktop -vf {scale}format=yuv420p " + sw));

        foreach (var mode in modes)
        {
            ct.ThrowIfCancellationRequested();
            var args = "-nostdin -hide_banner -loglevel error " + mode.options +
                $"-g 30 -bf 0 -b:v {rate} -maxrate {rate} -bufsize 1M "+
                "-bsf:v h264_metadata=aud=insert -flush_packets 1 -f h264 pipe:1";
            var start = new ProcessStartInfo(file, args) {
                CreateNoWindow = true, UseShellExecute = false,
                RedirectStandardOutput = true, RedirectStandardError = true
            };
            using var proc = Process.Start(start) ?? throw new IOException("无法启动编码器");
            proc.BeginErrorReadLine();
            using var timer = CancellationTokenSource.CreateLinkedTokenSource(ct);
            using var stop = timer.Token.Register(() => { try { proc.Kill(); } catch (InvalidOperationException) { } });
            bool streaming = false;
            try
            {
                timer.CancelAfter(TimeSpan.FromSeconds(5));
                await foreach (var frame in Frames(proc.StandardOutput.BaseStream, ct))
                {
                    timer.CancelAfter(TimeSpan.FromSeconds(6));
                    streaming = true;
                    long started=Stopwatch.GetTimestamp();
                    await push(frame, internet==null ? mode.label : $"互联网直连 · {rate}");
                    if(internet!=null && pressure.Observe(Stopwatch.GetElapsedTime(started).TotalMilliseconds))
                        throw new Reconfigure();
                }
                ct.ThrowIfCancellationRequested();
                if (streaming) throw new IOException("桌面采集中断，请检查显示器和登录状态。");
            }
            finally
            {
                if (!proc.HasExited) { try { proc.Kill(); } catch (InvalidOperationException) { } }
                await proc.WaitForExitAsync();
            }
        }
        throw new IOException("无法获取 H.264 视频，请检查 FFmpeg、显卡驱动和桌面状态。");
    }
}
