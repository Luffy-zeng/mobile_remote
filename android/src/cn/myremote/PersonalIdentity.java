package cn.myremote;

import android.content.SharedPreferences;
import android.security.keystore.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.io.IOException;
import android.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;

// Only the public fingerprint and connection preferences leave the Keystore.
final class PersonalIdentity {
    private static final String ALIAS="MyRemote.signing.v3";
    static synchronized KeyPair load() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if(store.containsAlias(ALIAS))
            return new KeyPair(store.getCertificate(ALIAS).getPublicKey(),(PrivateKey)store.getKey(ALIAS,null));
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC","AndroidKeyStore");
        gen.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256).build());
        return gen.generateKeyPair();
    }
    private static final String ROUTE_KEY="MyRemote.route.v1";
    static void remember(SharedPreferences prefs,String pin,String address,boolean relay,boolean high,
                         boolean internet,byte[] route) throws Exception {
        if(!pin.matches("[A-F0-9]{64}"))throw new GeneralSecurityException();
        SharedPreferences.Editor save=prefs.edit().putString("pcPin",pin)
            .putBoolean("personalMode",true).putBoolean("useInternet",internet).putBoolean("qhd",high);
        save.remove("personalIP").remove("personalRelay").remove("useRelay");
        if(route!=null){
            if(internet||relay||!(route.length==65 || ((route.length==66||route.length==82||route.length==98)&&route[65]==2))||route[0]!=7)throw new GeneralSecurityException();
            save.putString("route",sealRoute(pin,route,1)).remove("returnPathUntil");
        }
        if(!save.commit())throw new IOException("无法保存电脑身份");
    }
    private static String sealRoute(String pin,byte[] route,int offset)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,Wake.key(ROUTE_KEY));
        cipher.updateAAD(pin.getBytes(StandardCharsets.US_ASCII));
        byte[] sealed=cipher.doFinal(route,offset,route.length-offset);
        byte[] blob=ByteBuffer.allocate(12+sealed.length).put(cipher.getIV()).put(sealed).array();
        return Base64.encodeToString(blob,Base64.NO_WRAP);
    }
    static void updateRoute(SharedPreferences prefs,String pin,byte[] route)throws Exception{
        if(!pin.equals(prefs.getString("pcPin",""))||!(route.length==81||route.length==97)||route[64]!=2)
            throw new GeneralSecurityException();
        if(!prefs.edit().putString("route",sealRoute(pin,route,0)).remove("directHost").remove("returnPathUntil").commit())
            throw new IOException();
    }
    static void updateHome(SharedPreferences prefs,String code)throws Exception{
        String pin=prefs.getString("pcPin","");
        byte[] route=loadRoute(prefs,pin);
        try{
            byte[] next=ReturnPath.update(code,route,System.currentTimeMillis()/1000);
            try{
                if(!prefs.edit().putString("route",sealRoute(pin,next,0)).remove("directHost")
                    .remove("returnPathUntil").commit())throw new IOException();
            }finally{java.util.Arrays.fill(next,(byte)0);}
        }finally{java.util.Arrays.fill(route,(byte)0);}
    }
    static byte[] loadRoute(SharedPreferences prefs,String pin) throws Exception {
        byte[] blob=Base64.decode(prefs.getString("route",""),Base64.NO_WRAP);
        if(!pin.matches("[A-F0-9]{64}")||!(blob.length==92||blob.length==93||blob.length==109||blob.length==125))throw new GeneralSecurityException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,Wake.key(ROUTE_KEY),new GCMParameterSpec(128,blob,0,12));
        cipher.updateAAD(pin.getBytes(StandardCharsets.US_ASCII));
        return cipher.doFinal(blob,12,blob.length-12);
    }
    static String overrideHost(SharedPreferences prefs)throws Exception {
        String stored=prefs.getString("directHost","");
        if(stored.isEmpty())return "";
        byte[] blob=Base64.decode(stored,Base64.NO_WRAP);
        if(blob.length<29||blob.length>281)throw new GeneralSecurityException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,Wake.key(ROUTE_KEY),new GCMParameterSpec(128,blob,0,12));
        c.updateAAD(("domain:"+prefs.getString("pcPin","")).getBytes(StandardCharsets.US_ASCII));
        return new String(c.doFinal(blob,12,blob.length-12),StandardCharsets.US_ASCII);
    }
    static void overrideHost(SharedPreferences prefs,String host)throws Exception {
        SharedPreferences.Editor edit=prefs.edit();
        if(host.isEmpty())edit.remove("directHost");
        else {
            String pin=prefs.getString("pcPin","");
            if(!pin.matches("[A-F0-9]{64}")||host.length()>253)throw new GeneralSecurityException();
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,Wake.key(ROUTE_KEY));
            c.updateAAD(("domain:"+pin).getBytes(StandardCharsets.US_ASCII));
            byte[] sealed=c.doFinal(host.getBytes(StandardCharsets.US_ASCII));
            byte[] blob=ByteBuffer.allocate(12+sealed.length).put(c.getIV()).put(sealed).array();
            edit.putString("directHost",Base64.encodeToString(blob,Base64.NO_WRAP));
        }
        if(!edit.commit())throw new IOException("无法保存直连地址");
    }
    static void forget(SharedPreferences prefs){
        prefs.edit().remove("lanOnly").remove("pcPin").remove("personalRelay").remove("personalIP").remove("useRelay")
            .remove("useInternet").remove("route").remove("directHost").remove("wake").remove("returnPathUntil").apply();
    }
}
