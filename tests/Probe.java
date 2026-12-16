package cn.myremote;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.*;

// Interoperability test using the unmodified Android protocol on a desktop JVM.
// A loopback pipe duplicates or alters an encrypted configuration in the negative cases.
public final class Probe {
    static volatile boolean exposed;
    static void forward(DataInputStream in, DataOutputStream out, String mode) throws Exception {
        for(int number=1;;number++){
            int size=in.readInt();
            byte[] packet=new byte[size];
            in.readFully(packet);
            if(mode.equals("ok")){
                String wire=new String(packet,StandardCharsets.UTF_8);
                if(wire.contains("中文 ABC")||wire.contains("12345678")||wire.contains("01234567")||
                    wire.contains("001122334455")||wire.contains("192.0.2.255")) exposed=true;
            }
            if(number==2 && mode.equals("proof"))packet[size-1]^=1;
            if(number==3 && mode.equals("alter"))packet[size-1]^=1;
            if(number==4 && mode.equals("input"))packet[size-1]^=1;
            out.writeInt(size);out.write(packet);out.flush();
            if(number==3 && mode.equals("replay")){out.writeInt(size);out.write(packet);out.flush();}
        }
    }

    public static void main(String[] args) throws Exception {
        String mode=args[0];
        if(mode.equals("invalidtls")){
            try(Channel test=new Channel()){
                test.connect("127.0.0.1:"+args[1],"0123ABCDEF");
                throw new AssertionError("Untrusted certificate accepted");
            } catch(javax.net.ssl.SSLHandshakeException expected){
                System.out.println("PASS: Java refused untrusted TLS certificate");
            }
            return;
        }
        try(ServerSocket loop=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
            Channel phone=new Channel()){
            phone.connect("127.0.0.1:"+loop.getLocalPort(),"");
            try(Socket a=loop.accept(); Socket b=new Socket("127.0.0.1",44228)){
                CompletableFuture.runAsync(()->{
                    try{forward(new DataInputStream(a.getInputStream()),new DataOutputStream(b.getOutputStream()),mode);}
                    catch(Exception ignored){}
                });
                CompletableFuture.runAsync(()->{
                    try{forward(new DataInputStream(b.getInputStream()),new DataOutputStream(a.getOutputStream()),
                        mode.equals("ok")?"ok":"pass");}catch(Exception ignored){}
                    finally{try{a.shutdownOutput();}catch(IOException ignored){}}
                });
                try {
                    phone.pair(mode.equals("wrongpc")?"12345670":"12345678",mode.equals("wrong")?"00000000":"01234567");
                    phone.send(new byte[]{3,0});
                    byte[] config=phone.receive();
                    if(config[0]!=4)throw new AssertionError("Config missing");
                    if(mode.equals("ok")){
                        phone.send(new byte[]{10,0,8,0,4});
                        phone.send(new byte[]{11});
                        phone.send(new byte[]{12});
                        phone.send(("\r"+"中文 ABC").getBytes(StandardCharsets.UTF_8));
                        int frames=0;
                        while(frames<90) {
                            byte[] frame=phone.receive();
                            if(frame[0]!=5 || frame.length<15 || !Arrays.equals(
                                Arrays.copyOfRange(frame,9,13),new byte[]{0,0,0,1}) || (frame[13]&31)!=9)
                                throw new AssertionError("Invalid H.264 access unit");
                            frames++;
                        }
                        if(exposed)throw new AssertionError("Plaintext marker on wire");
                        System.out.println("PASS: 90 H.264 access units; no plain codes, text or wake identifiers on wire");
                        return;
                    }
                    if(mode.equals("input"))phone.send(new byte[]{11});
                    for(int i=0;i<90;i++)phone.receive();
                    throw new AssertionError("Invalid traffic accepted");
                }catch(EOFException | SocketException ex){
                    if(mode.equals("ok"))throw ex;
                    System.out.println("PASS: "+mode+" closed");
                }
            }
        }
    }
}
