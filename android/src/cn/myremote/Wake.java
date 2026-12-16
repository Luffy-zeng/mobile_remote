package cn.myremote;

import android.content.Context;
import android.security.keystore.*;
import android.util.Base64;
import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

final class Wake {
    private static final String ALIAS = "MyRemote.wake";
    static synchronized SecretKey key(String alias) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(alias)) return (SecretKey)store.getKey(alias,null);
        KeyGenerator generator = KeyGenerator.getInstance("AES","AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    static void remember(Context ctx, String target, byte[] msg) throws Exception {
        String[] data = new String(msg,1,msg.length-1,StandardCharsets.US_ASCII).split("\\|",-1);
        if (data.length!=3 || !data[0].matches("[A-F0-9]{12}") || !data[1].matches("[0-9.]{7,15}")
            || !data[2].matches("([A-Fa-f0-9]{64})?")) throw new IOException();
        String record = data[0]+"|"+data[1]+"|"+data[2]+"|"+target;
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key(ALIAS));
        byte[] sealed=c.doFinal(record.getBytes(StandardCharsets.UTF_8));
        byte[] blob=ByteBuffer.allocate(12+sealed.length).put(c.getIV()).put(sealed).array();
        ctx.getSharedPreferences("remote",0).edit().putString("wake", Base64.encodeToString(blob,Base64.NO_WRAP)).apply();
    }
    private static byte[] hex(String s) {
        byte[] out = new byte[s.length()/2];
        for(int i=0;i<out.length;i++) out[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);
        return out;
    }
    static String send(Context ctx) throws Exception {
        String saved=ctx.getSharedPreferences("remote",0).getString("wake",null);
        if (saved==null) return "请先完成一次配对";
        byte[] blob=Base64.decode(saved, Base64.NO_WRAP);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(ALIAS),new GCMParameterSpec(128,blob,0,12));
        String[] data=new String(c.doFinal(blob,12,blob.length-12),StandardCharsets.UTF_8).split("\\|",-1);
        if (!data[3].isEmpty()) {
            if (data[2].isEmpty()) return "上次跨网连接未配置唤醒桥，请在电脑端设置";
            byte[] key=hex(data[2]);
            StringBuilder room=new StringBuilder();
            byte[] id=MessageDigest.getInstance("SHA-256").digest(key);
            for(int i=0;i<16;i++) room.append(String.format(java.util.Locale.US,"%02X",id[i]));
            try(Channel bridge=new Channel()) {
                bridge.connect(data[3],room.toString()); bridge.wakeBridge(key);
            }
            return "唤醒桥已发送魔术包，请等待电脑恢复";
        }
        byte[] mac=hex(data[0]);
        ByteBuffer magic=ByteBuffer.allocate(102);
        for(int i=0;i<6;i++) magic.put((byte)0xff);
        for(int i=0;i<16;i++) magic.put(mac);
        try(DatagramSocket socket=new DatagramSocket()) {
            socket.setBroadcast(true);
            DatagramPacket p=new DatagramPacket(magic.array(),102,InetAddress.getByName(data[1]),9);
            for(int i=0;i<3;i++) socket.send(p);
        }
        return "已向上次配对的局域网发送唤醒包";
    }
}
