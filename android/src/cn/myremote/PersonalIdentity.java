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
        if(!internet)save.putBoolean("useRelay",relay).putString(relay?"personalRelay":"personalIP",address);
        if(route!=null){
            if(internet||relay||route.length!=65||route[0]!=7)throw new GeneralSecurityException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,Wake.key(ROUTE_KEY));
            cipher.updateAAD(pin.getBytes(StandardCharsets.US_ASCII));
            byte[] sealed=cipher.doFinal(route,1,64);
            byte[] blob=ByteBuffer.allocate(12+sealed.length).put(cipher.getIV()).put(sealed).array();
            save.putString("route",Base64.encodeToString(blob,Base64.NO_WRAP));
        }
        if(!save.commit())throw new IOException("无法保存电脑身份");
    }
    static byte[] loadRoute(SharedPreferences prefs,String pin) throws Exception {
        byte[] blob=Base64.decode(prefs.getString("route",""),Base64.NO_WRAP);
        if(!pin.matches("[A-F0-9]{64}")||blob.length!=92)throw new GeneralSecurityException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,Wake.key(ROUTE_KEY),new GCMParameterSpec(128,blob,0,12));
        cipher.updateAAD(pin.getBytes(StandardCharsets.US_ASCII));
        return cipher.doFinal(blob,12,blob.length-12);
    }
    static void forget(SharedPreferences prefs){
        prefs.edit().remove("pcPin").remove("personalRelay").remove("personalIP").remove("useRelay")
            .remove("useInternet").remove("route").remove("wake").apply();
    }
}
