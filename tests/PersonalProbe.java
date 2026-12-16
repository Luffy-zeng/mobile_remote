package cn.myremote;

import java.net.*;
import java.io.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;

final class PersonalProbe {
    private static Channel open() throws Exception {
        for(int i=0;i<70;i++){
            Channel c=new Channel();
            try{c.connect("127.0.0.1","",44229);return c;}
            catch(ConnectException e){c.close();Thread.sleep(70);}
        }
        throw new AssertionError("Missing password listener");
    }
    private static String login(KeyPair signing,byte[] key,String pin,boolean allowed) throws Exception {
        try(Channel c=open()){
            c.personal(key,signing,pin,"");
            c.send(new byte[]{3,0,3});
            byte[] cfg=c.receive();
            if(!allowed)throw new AssertionError("Unapproved peer received configuration");
            if(cfg[0]!=4||cfg[1]!=3)throw new AssertionError("Wrong mode");
            c.send(new byte[]{6});
            if(c.receive()[0]!=5)throw new AssertionError("Missing media");
            c.send(new byte[]{11});
            c.send(new byte[]{17});
            return c.peerIdentity;
        }catch(IOException|GeneralSecurityException e){
            if(allowed)throw e;
            return "";
        }
    }
    public static void main(String[] args) throws Exception {
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair first=gen.generateKeyPair(),other=gen.generateKeyPair();
        byte[] pw=PersonalPassword.derive("Test-Remote-专题321".toCharArray());
        login(first,new byte[32],"",false);
        login(first,pw,"",false); // Desktop denies initial request.
        String pin=login(first,pw,"",true);
        login(other,pw,pin,false); // Correct password on another phone.
        login(first,pw,"00",false); // Another computer cannot acquire trust.
        if(!pin.equals(login(first,pw,pin,true)))throw new AssertionError("Changed PC identity");
        Arrays.fill(pw,(byte)0);
        System.out.println("PASS wrong password, declined authorization, untrusted phone and changed PC rejected");
    }
}
