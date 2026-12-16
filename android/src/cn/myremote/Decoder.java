package cn.myremote;

import android.media.*;
import android.os.Build;
import android.view.Surface;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

final class Decoder implements Closeable {
    private final MediaCodec codec;
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private long nextPresentation;
    private final boolean internet;
    private static final String AVC="video/avc";

    // An access unit starts at offset 9, following type and the echoed timestamp.
    private static ByteBuffer parameter(byte[] frame,int kind) throws IOException {
        int start=-1;
        for(int i=9;i+3<frame.length;i++){
            if(frame[i]!=0 || frame[i+1]!=0 || frame[i+2]!=1) continue;
            if(start>=0){
                int end=frame[i-1]==0?i-1:i;
                byte[] bytes=Arrays.copyOfRange(frame,start-4,end);
                bytes[0]=bytes[1]=bytes[2]=0; bytes[3]=1;
                return ByteBuffer.wrap(bytes);
            }
            if ((frame[i+3]&31)==kind) start=i+3;
        }
        throw new IOException("缺少 H.264 配置，请检查编码器");
    }

    Decoder(byte[] first,int height,Surface surface,android.os.Handler ui,Runnable rendered,boolean internet) throws Exception {
        this.internet=internet;
        MediaFormat fmt=MediaFormat.createVideoFormat(AVC,height*16/9,height);
        fmt.setByteBuffer("csd-0",parameter(first,7));
        fmt.setByteBuffer("csd-1",parameter(first,8));
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,2097152);
        codec=MediaCodec.createDecoderByType(AVC);
        try {
            if(Build.VERSION.SDK_INT>=30 && codec.getCodecInfo().getCapabilitiesForType(AVC)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))
                fmt.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
            codec.configure(fmt,surface,null,0);
            codec.setOnFrameRenderedListener((c,pts,ns)->rendered.run(),ui);
            codec.start();
        } catch(Exception ex){ codec.release(); throw ex; }
    }

    // On a WAN multiple decoder outputs may become available in the same poll.
    // Preserve a short burst at display cadence, with a hard scheduling ceiling
    // so that older pictures never accumulate into a seconds-long input delay.
    void drain(){
        int latest=-1;
        while(true){
            int index=codec.dequeueOutputBuffer(info,0);
            if(index==MediaCodec.INFO_TRY_AGAIN_LATER) break;
            if(index>=0) {
                if(info.size==0){ codec.releaseOutputBuffer(index,false);continue; }
                if(internet){
                    long now=System.nanoTime();
                    if(nextPresentation<now-16000000L)nextPresentation=now+10000000L;
                    long present=Math.min(now+44000000L,Math.max(now+2000000L,nextPresentation));
                    codec.releaseOutputBuffer(index,present);
                    nextPresentation=present+16666667L;
                    continue;
                }
                if(latest>=0)codec.releaseOutputBuffer(latest,false);
                latest=index;
            }
        }
        if(latest>=0){
            // Give SurfaceFlinger a small scheduling margin for bursty arrivals.
            // Limit the extra delay and resync immediately after a stall.
            long now=System.nanoTime();
            if(nextPresentation<now-16000000L)nextPresentation=now+18000000L;
            long present=Math.min(now+32000000L,Math.max(now+2000000L,nextPresentation));
            codec.releaseOutputBuffer(latest,present);
            nextPresentation=present+16666667L;
        }
    }
    void feed(byte[] frame) throws IOException {
        long until=System.nanoTime()+2000000000L;
        while(System.nanoTime()<until) {
            drain();
            int i=codec.dequeueInputBuffer(3000);
            if(i<0) continue;
            ByteBuffer b=codec.getInputBuffer(i);
            if(b==null || b.capacity()<frame.length-9) throw new IOException("解码缓冲区不足");
            b.clear(); b.put(frame,9,frame.length-9);
            codec.queueInputBuffer(i,0,frame.length-9,System.nanoTime()/1000,0);
            drain();
            return;
        }
        throw new IOException("解码器超时，请尝试 1080p");
    }
    public void close(){ codec.release(); }
}
