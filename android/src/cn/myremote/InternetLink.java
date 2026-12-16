package cn.myremote;

import android.content.Context;
import android.os.SystemClock;
import java.io.*;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

// JNI exposes just a single QUIC stream. The app's signed MR03 handshake and
// record encryption are still mandatory before any frame or control message.
final class InternetLink extends InputStream implements Channel.Link {
    static {System.loadLibrary("mrnet");}
    private static native int open(Context application,byte[] secret,byte[] addresses);
    private static native int status(int id);
    private static native int transfer(int id,byte[] bytes,int from,int len,int timeout);
    private static native void stop(int id);

    private final AtomicInteger id;
    private volatile int timeout=12000;
    InternetLink(Context ctx,byte[] secret,byte[] addresses) throws IOException {
        int handle=open(ctx.getApplicationContext(),secret,addresses);
        if(handle==0)throw new DirectPath.Failure("无法启动直连，请核对地址并更新两端");
        id=new AtomicInteger(handle);
    }
    public void connect() throws Exception {
        long deadline=SystemClock.elapsedRealtime()+13000;
        while(SystemClock.elapsedRealtime()<deadline){
            int state=status(id.get());
            if(state==2)return;
            if(state==-1)throw new DirectPath.Failure("本机无法启用 UDP，请检查手机网络权限");
            if(state<0)throw unreachable();
            Thread.sleep(100);
        }
        throw unreachable();
    }
    private static DirectPath.Failure unreachable(){
        return new DirectPath.Failure("直连未建立。确认电脑等待直连，检查家庭地址是否变化、路由器和 Windows 是否允许 UDP 44230。");
    }
    public InputStream input(){return this;}
    public OutputStream output(){return new OutputStream(){
        @Override public void write(int value) throws IOException {write(new byte[]{(byte)value},0,1);}
        @Override public void write(byte[] bytes,int from,int len) throws IOException {
            if(len==0)return;
            if(transfer(id.get(),bytes,from,len,0)!=len)throw new IOException("互联网中断");
        }
    };}
    public void timeout(int ms){timeout=ms;}
    @Override public int read() throws IOException {
        byte[] one=new byte[1];
        return read(one,0,1)<0?-1:one[0]&255;
    }
    @Override public int read(byte[] bytes,int from,int len) throws IOException {
        if(len==0)return 0;
        int n=transfer(id.get(),bytes,from,len,timeout);
        if(n==-2)throw new SocketTimeoutException();
        if(n<0)throw new IOException("互联网中断");
        return n==0?-1:n;
    }
    @Override public void close(){
        int old=id.getAndSet(0);
        if(old!=0)stop(old);
    }
}
