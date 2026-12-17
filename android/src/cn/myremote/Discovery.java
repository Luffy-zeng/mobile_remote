package cn.myremote;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import javax.net.ssl.*;

// A short-lived client on the default network. Only encrypted address envelopes
// reach the broker. A public service can still see connection IPs and timings.
final class Discovery implements Closeable {
    private static final String BROKER="broker.emqx.io";
    private static final SecureRandom rng=new SecureRandom();
    private final Socket socket=new Socket();
    private final byte[] route;
    Discovery(byte[] route){this.route=route;}
    public void close(){try{socket.close();}catch(IOException ignored){}}
    private static byte[] random(int length){byte[] b=new byte[length];rng.nextBytes(b);return b;}
    private static long now(){return System.currentTimeMillis()/1000;}
    private static byte[] ascii(String value){return value.getBytes(StandardCharsets.US_ASCII);}
    private static String hex(byte[] data,int length){
        StringBuilder value=new StringBuilder();
        for(int i=0;i<length;i++)value.append(String.format(Locale.US,"%02X",data[i]));
        return value.toString();
    }
    private byte[] derive(String label)throws GeneralSecurityException {
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(route,0,64,"HmacSHA256"));
        return mac.doFinal(ascii("MyRemote/discovery/1/"+label));
    }
    String topic(long slot)throws GeneralSecurityException{return hex(derive("topic/"+slot),16);}
    byte[] seal(String leg,byte[] data)throws GeneralSecurityException {
        if(data.length!=60)throw new GeneralSecurityException();
        byte[] key=derive(leg);
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,random(12)));
            return ByteBuffer.allocate(88).put(c.getIV()).put(c.doFinal(data)).array();
        }finally{Arrays.fill(key,(byte)0);}
    }
    byte[] open(byte[] data,byte[] challenge,long time)throws GeneralSecurityException {
        if(data.length!=88 || challenge.length!=16)throw new GeneralSecurityException();
        byte[] key=derive("answer");
        try {
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,data,0,12));
            byte[] body=c.doFinal(data,12,76);
            long stamp=ByteBuffer.wrap(body).getLong();
            if(stamp<time-60 || stamp>time+60 || !MessageDigest.isEqual(challenge,Arrays.copyOfRange(body,8,24)))
                throw new GeneralSecurityException();
            return body;
        } finally {Arrays.fill(key,(byte)0);}
    }
    static byte[] updated(byte[] route,byte[] response)throws IOException {
        ByteBuffer next=ByteBuffer.allocate(97).put(route,0,64).put((byte)2);
        if((response[40]&0xe0)==0x20)next.put(response,40,16);
        byte[] v4=Arrays.copyOfRange(response,56,60);
        InetAddress ip=InetAddress.getByAddress(v4);
        if(!ip.isAnyLocalAddress()&&!ip.isLoopbackAddress()&&!ip.isLinkLocalAddress()&&!ip.isSiteLocalAddress()
            &&(v4[0]&255)<224 && v4[0]!=0 && !(v4[0]==100&&(v4[1]&192)==64))
            next.put(new byte[10]).putShort((short)-1).put(v4);
        if(next.position()==65)throw new IOException();
        return Arrays.copyOf(next.array(),next.position());
    }
    private static byte[] field(String s){return ByteBuffer.allocate(2+s.length()).putShort((short)s.length()).put(ascii(s)).array();}
    private static void send(OutputStream out,int type,byte[]... fields)throws IOException {
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        for(byte[] b:fields)body.write(b);
        if(body.size()>=128)throw new IOException();
        out.write(ByteBuffer.allocate(2+body.size()).put((byte)type).put((byte)body.size()).put(body.toByteArray()).array());
        out.flush();
    }
    static byte[] read(DataInputStream in,int type)throws IOException {
        if(in.readUnsignedByte()!=type)throw new IOException();
        int size=in.readUnsignedByte();
        if(size>=128)throw new IOException();
        byte[] data=new byte[size];in.readFully(data);return data;
    }
    byte[] find(byte[] local)throws Exception {
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        timer.schedule(this::close,12,TimeUnit.SECONDS);
        try {
            // Leave DNS, TLS trust and routing under system control, including any VPN.
            socket.connect(new InetSocketAddress(BROKER,8883),5000);
            socket.setSoTimeout(5000);
            SSLSocketFactory factory=(SSLSocketFactory)SSLSocketFactory.getDefault();
            try(SSLSocket ssl=(SSLSocket)factory.createSocket(socket,BROKER,8883,true)){
                SSLParameters p=ssl.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");ssl.setSSLParameters(p);
                List<String> protocols=Arrays.asList(ssl.getSupportedProtocols());
                ssl.setEnabledProtocols(protocols.contains("TLSv1.3")?new String[]{"TLSv1.3","TLSv1.2"}:new String[]{"TLSv1.2"});
                ssl.startHandshake();
                DataInputStream in=new DataInputStream(ssl.getInputStream());
                OutputStream out=ssl.getOutputStream();
                send(out,16,field("MQTT"),new byte[]{4,2,0,50},field(hex(random(10),10)));
                if(!Arrays.equals(read(in,32),new byte[]{0,0}))throw new IOException();
                String name=topic(now()/3600);
                byte[] inbox=field(name+"B"),pc=field(name+"A");
                send(out,130,new byte[]{0,1},inbox,new byte[]{0});
                if(!Arrays.equals(read(in,144),new byte[]{0,1,0}))throw new IOException();
                byte[] nonce=random(16);
                for(int attempt=0;attempt<2;attempt++){
                    send(out,48,pc,seal("request",ByteBuffer.allocate(60).putLong(now()).put(nonce).array()));
                    ssl.setSoTimeout(2600);
                    for(int i=0;i<8;i++){
                        byte[] data;
                        try{data=read(in,48);}catch(SocketTimeoutException idle){break;}
                        if(data.length!=inbox.length+88||!Arrays.equals(Arrays.copyOf(data,inbox.length),inbox))continue;
                        byte[] reply;
                        try{reply=open(Arrays.copyOfRange(data,inbox.length,data.length),nonce,now());}
                        catch(GeneralSecurityException ignored){continue;}
                        if(local!=null && (reply[40]&0xe0)==0x20){
                            byte[] proof=ByteBuffer.allocate(60).putLong(now()).put(reply,8,32).put(local).array();
                            send(out,48,pc,seal("proof",proof));
                        }
                        send(out,224);
                        return updated(route,reply);
                    }
                }
                throw new IOException();
            }
        } finally {timer.shutdownNow();close();}
    }
}
