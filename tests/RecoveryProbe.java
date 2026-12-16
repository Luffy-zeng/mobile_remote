package cn.myremote;

import java.io.*;
import java.net.*;
import java.security.*;
import java.util.Arrays;
import java.nio.file.*;
import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import javax.net.ssl.*;
import java.security.cert.CertificateFactory;

final class RecoveryProbe {
    private static Channel connect() throws Exception {
        for(int attempt=0;attempt<50;attempt++){
            Channel c=new Channel();
            try { c.connect("127.0.0.1","");return c; }
            catch(ConnectException ex){c.close();Thread.sleep(50);}
        }
        throw new AssertionError("Missing listener");
    }

    private static byte[] join(byte[] ticket,byte[] key,boolean end) throws Exception {
        try(Channel c=connect()){
            if(ticket==null)c.pair("12345678","01234567");
            else c.resume(ticket,key);
            c.send(new byte[]{3,1,1});
            byte[] wake=c.receive();
            if(wake[0]!=4||wake[1]!=1) throw new AssertionError("Missing capabilities");
            c.send(new byte[]{6});
            if(c.receive()[0]!=5)throw new AssertionError("No frame");
            c.send(new byte[]{11});
            if(end)c.send(new byte[]{17});
            return c.copyTicket();
        }
    }

    private static void reject(byte[] ticket,byte[] key) throws Exception {
        try(Channel c=connect()){
            c.resume(ticket,key);
            throw new AssertionError("Invalid credentials authorized");
        } catch(EOFException|SocketException|GeneralSecurityException expected) {}
    }

    public static void main(String[] args) throws Exception {
        String mode=args[0];
        if(mode.equals("relay")){
            KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());
            trust.load(null,null);
            try(InputStream file=Files.newInputStream(Paths.get(".work/test.crt"))){
                trust.setCertificateEntry("test-only",CertificateFactory.getInstance("X.509").generateCertificate(file));
            }
            TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tm.init(trust);
            SSLContext ctx=SSLContext.getInstance("TLS");
            ctx.init(null,tm.getTrustManagers(),new SecureRandom());
            SSLContext.setDefault(ctx);
            byte[] old=new byte[32];
            for(int i=0;i<old.length;i++)old[i]=(byte)i;
            try(Channel c=new Channel()){
                c.connect("localhost:"+args[1],Channel.resumeRoom(old));
                c.resume(old,PersonalPassword.derive("春天 🌱 ABC-900".toCharArray()));
                c.send(new byte[]{3,1,1});
                if(!Arrays.equals(c.receive(),new byte[]{4,1}))throw new AssertionError("Missing config");
                c.send(new byte[]{17});
            }
            System.out.println("PASS relay resume");
            return;
        }
        // A fresh installation has no preference entry. Exercise the Android
        // loader on the JVM without access to the original product brief.
        SharedPreferences empty=(SharedPreferences)Proxy.newProxyInstance(
            RecoveryProbe.class.getClassLoader(),new Class<?>[]{SharedPreferences.class},
            (proxy,method,params)->{
                if(method.getName().equals("getString"))return params[1];
                throw new AssertionError("Unexpected preferences method");
            });
        byte[] key=mode.equals("factory")?PersonalPassword.load(empty):
            PersonalPassword.derive("春天 🌱 ABC-900".toCharArray());
        byte[] wrong=PersonalPassword.derive("bad-password".toCharArray());
        byte[] ticket=join(null,null,false);
        if(mode.equals("expired")||mode.equals("cancel"))return;
        reject(ticket,wrong);
        reject(new byte[32],key);
        if(mode.equals("locked")){reject(ticket,wrong);return;}
        byte[] next=join(ticket,key,false);
        if(Arrays.equals(next,ticket)||Channel.resumeRoom(next).equals(Channel.resumeRoom(ticket)))
            throw new AssertionError("No rotation");
        reject(ticket,key);
        join(next,key,true);
        System.out.println("PASS incorrect password, missing ticket, rotated ticket, graceful stop");
    }
}
