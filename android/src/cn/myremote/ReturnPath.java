package cn.myremote;

import android.content.SharedPreferences;
import android.net.*;
import java.util.Base64;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

// This is a route hint, never an authorization. No address or transport key
// is stored in plaintext. The pinned, signed session remains mandatory.
final class ReturnPath {
    static final String UNTIL="returnPathUntil";
    static final long TTL=43200;
    static final String PREFIX="MR5-";
    static byte[] update(String code,byte[] route,long now)throws Exception{
        if(!code.matches("MRH-[A-Za-z0-9_-]{70}")||route.length<64)throw new GeneralSecurityException();
        byte[] box=Base64.getUrlDecoder().decode(code.substring(4));
        if(box.length!=52||!code.substring(4).equals(Base64.getUrlEncoder().withoutPadding().encodeToString(box)))
            throw new GeneralSecurityException();
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(route,0,64,"HmacSHA256"));
        byte[] key=mac.doFinal("My Remote home address v1".getBytes(StandardCharsets.US_ASCII));
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new javax.crypto.spec.GCMParameterSpec(128,box,0,12));
            c.updateAAD("MRH-".getBytes(StandardCharsets.US_ASCII));
            byte[] data=c.doFinal(box,12,40);
            long expires=ByteBuffer.wrap(data).getLong();
            if(expires<=now||expires>now+720||(data[8]&0xe0)!=0x20)throw new GeneralSecurityException();
            byte[] v4=null;
            for(int i=65;i+16<=route.length;i+=16){
                byte[] addr=Arrays.copyOfRange(route,i,i+16);
                if(InetAddress.getByAddress(addr) instanceof Inet4Address)v4=addr;
            }
            ByteBuffer next=ByteBuffer.allocate(v4==null?81:97).put(route,0,64).put((byte)2).put(data,8,16);
            if(v4!=null)next.put(v4);
            return next.array();
        }finally{Arrays.fill(key,(byte)0);}
    }
    static byte[] phone(ConnectivityManager cm,Network network,byte[] pc) throws DirectPath.Failure {
        if(network==null||DirectPath.vpn(cm,network))
            throw new DirectPath.Failure("双向直连需要当前网络直接提供 IPv6。使用 VPN 时请先确认网络策略，仍可使用普通直连。");
        // Obtain the kernel-selected source without transmitting any data.
        // Some builds only expose a default route in LinkProperties.
        try(DatagramSocket s=new DatagramSocket()){
            s.connect(new InetSocketAddress(InetAddress.getByAddress(pc),44230));
            InetAddress ip=s.getLocalAddress();
            if(ip instanceof Inet6Address&&(ip.getAddress()[0]&0xe0)==0x20)return ip.getAddress();
        }catch(Exception noRoute){ /* Also try interface addresses. */ }
        LinkProperties props=cm.getLinkProperties(network);
        byte[] fallback=null;
        if(props!=null)for(LinkAddress item:props.getLinkAddresses()){
            InetAddress ip=item.getAddress();
            // Linux IFA_F_DADFAILED, DEPRECATED and TENTATIVE.
            if(!(ip instanceof Inet6Address)||(item.getFlags()&0xe8)!=0) continue;
            byte[] b=ip.getAddress();
            if((b[0]&0xe0)!=0x20) continue;
            if((item.getFlags()&1)==0)return b;
            fallback=b;
        }
        if(fallback!=null)return fallback;
        if(props!=null&&props.getInterfaceName()!=null)try{
            NetworkInterface nic=NetworkInterface.getByName(props.getInterfaceName());
            if(nic!=null)for(InetAddress ip:java.util.Collections.list(nic.getInetAddresses()))
                if(ip instanceof Inet6Address&&(ip.getAddress()[0]&0xe0)==0x20)return ip.getAddress();
        }catch(SocketException|SecurityException ignored){}
        throw new DirectPath.Failure("当前网络没有可用的公网 IPv6。请检查热点或家庭公网 IPv4 入口。");
    }
    static byte[] computer(byte[] route)throws DirectPath.Failure {
        byte[] all=DirectPath.resolve(route,"",true);
        if((all[0]&0xe0)!=0x20)throw new DirectPath.Failure("电脑没有同步公网 IPv6，请在家重新用个人密码连接。");
        return Arrays.copyOf(all,16);
    }
    static String seal(byte[] route,byte[] local,long expires) throws Exception {
        if(local.length!=16||route.length<64)throw new GeneralSecurityException();
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(route,0,64,"HmacSHA256"));
        byte[] key=mac.doFinal("My Remote return address v1".getBytes(StandardCharsets.US_ASCII));
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"));
            c.updateAAD(PREFIX.getBytes(StandardCharsets.US_ASCII));
            byte[] data=ByteBuffer.allocate(40).putLong(expires).put(local).put(computer(route)).array();
            byte[] box=c.doFinal(data);
            return PREFIX+Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(68).put(c.getIV()).put(box).array());
        }finally{Arrays.fill(key,(byte)0);}
    }
    static String create(SharedPreferences prefs,ConnectivityManager cm) throws Exception {
        if(!PersonalIdentity.overrideHost(prefs).isEmpty())
            throw new DirectPath.Failure("双向直连使用已绑定的电脑 IPv6，请先将「直连地址」恢复自动。");
        byte[] route=PersonalIdentity.loadRoute(prefs,prefs.getString("pcPin",""));
        try{
            byte[] local=phone(cm,cm.getActiveNetwork(),computer(route));
            long expiry=System.currentTimeMillis()/1000+TTL;
            String code=seal(route,local,expiry);
            prefs.edit().putLong(UNTIL,expiry).apply();
            return code;
        }finally{Arrays.fill(route,(byte)0);}
    }
    static boolean enabled(SharedPreferences prefs){
        long left=prefs.getLong(UNTIL,0)-System.currentTimeMillis()/1000;
        return left>0 && left<=TTL;
    }
}
