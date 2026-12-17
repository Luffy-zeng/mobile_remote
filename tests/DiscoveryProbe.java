package cn.myremote;

import java.io.*;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.*;

// Disposable keys only. No external sockets are connected during this test.
public final class DiscoveryProbe {
    public static void main(String[] args)throws Exception{
        long now=1800000000;
        byte[] route=new byte[64];
        for(int i=0;i<64;i++)route[i]=(byte)i;
        byte[] reply=Base64.getDecoder().decode(args[0]);
        byte[] nonce=Base64.getDecoder().decode(args[1]);
        try(Discovery client=new Discovery(route)){
            if(!client.topic(now/3600).equals(args[2]))throw new AssertionError("topic");
            byte[] body=client.open(reply,nonce,now);
            byte[] updated=Discovery.updated(route,body);
            if(updated.length!=81||!Arrays.equals(Arrays.copyOfRange(updated,65,81),
                InetAddress.getByName("2606:4700:4700::1111").getAddress()))throw new AssertionError("PC");
            for(int i=0;i<reply.length;i++){
                reply[i]^=1;
                try{client.open(reply,nonce,now);throw new AssertionError("invalid tag");}
                catch(GeneralSecurityException expected){}
                reply[i]^=1;
            }
            nonce[0]^=1;
            try{client.open(reply,nonce,now);throw new AssertionError("wrong phone challenge");}
            catch(GeneralSecurityException expected){}
            nonce[0]^=1;
            try{client.open(reply,nonce,now+61);throw new AssertionError("stale");}
            catch(GeneralSecurityException expected){}
            try{Discovery.read(new DataInputStream(new ByteArrayInputStream(new byte[]{48,-1})),48);
                throw new AssertionError("bad MQTT length");}catch(IOException expected){}
            byte[] proof=ByteBuffer.allocate(60).putLong(now).put(body,8,32)
                .put(InetAddress.getByName("2001:4860:4860::8888").getAddress()).array();
            System.out.println(Base64.getEncoder().encodeToString(client.seal("proof",proof)));
        }
    }
}
