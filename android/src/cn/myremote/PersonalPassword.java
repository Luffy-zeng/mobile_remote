package cn.myremote;

import android.content.SharedPreferences;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

final class PersonalPassword {
    // Public factory value. Only a holder of the live session ticket can use it.
    private static final String FACTORY="/TNa/tKinufW9xb7KTpd4wIe14lhbXgO35FF0ebIR3Y=";
    private static final String ALIAS="MyRemote.personal";
    private static final byte[] PURPOSE="MyRemote/password/v1".getBytes(StandardCharsets.US_ASCII);

    static byte[] derive(char[] value) throws GeneralSecurityException {
        if(value.length<1||value.length>128)throw new IllegalArgumentException();
        for(char c:value)if(c=='\0'||c=='\r'||c=='\n')throw new IllegalArgumentException();
        PBEKeySpec spec=new PBEKeySpec(value,PURPOSE,600000,256);
        try {return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}
        finally {spec.clearPassword();}
    }
    static void save(SharedPreferences prefs,char[] value) throws Exception {
        byte[] key=derive(value);
        try {
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,Wake.key(ALIAS));
            c.updateAAD(PURPOSE);
            byte[] blob=ByteBuffer.allocate(60).put(c.getIV()).put(c.doFinal(key)).array();
            if(!prefs.edit().putString("personal",Base64.getEncoder().encodeToString(blob)).commit())
                throw new IOException();
        } finally {Arrays.fill(key,(byte)0);}
    }
    static byte[] load(SharedPreferences prefs) throws Exception {
        String stored=prefs.getString("personal",null);
        if(stored==null)return Base64.getDecoder().decode(FACTORY);
        byte[] blob=Base64.getDecoder().decode(stored);
        if(blob.length!=60)throw new GeneralSecurityException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,Wake.key(ALIAS),new GCMParameterSpec(128,blob,0,12));
        c.updateAAD(PURPOSE);
        return c.doFinal(blob,12,blob.length-12);
    }
    static boolean isFactory(SharedPreferences prefs) throws Exception {
        byte[] key=load(prefs);
        try{return MessageDigest.isEqual(key,Base64.getDecoder().decode(FACTORY));}
        finally {Arrays.fill(key,(byte)0);}
    }
}
