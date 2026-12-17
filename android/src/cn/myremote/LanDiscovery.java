package cn.myremote;

import android.net.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class LanDiscovery {
    private static byte[] tag(byte[] route,byte[] packet)throws GeneralSecurityException{
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(route,0,64,"HmacSHA256"));
        mac.update(packet,0,20);
        return Arrays.copyOf(mac.doFinal(),16);
    }
    static String find(ConnectivityManager cm,Network net,byte[] route)throws Exception {
        if(net==null)return null;
        NetworkCapabilities caps=cm.getNetworkCapabilities(net);
        LinkProperties props=cm.getLinkProperties(net);
        if(caps==null||props==null||caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ||!(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))return null;
        for(LinkAddress addr:props.getLinkAddresses()){
            InetAddress ip=addr.getAddress();
            int prefix=addr.getPrefixLength();
            if(!(ip instanceof Inet4Address)||prefix<1||prefix>30)continue;
            int mask=-1<<(32-prefix), subnet=ByteBuffer.wrap(ip.getAddress()).getInt()&mask;
            InetAddress broadcast=InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(subnet|~mask).array());
            byte[] data=new byte[36];new SecureRandom().nextBytes(data);
            ByteBuffer.wrap(data).putInt(0x4d523136);
            if(route!=null)System.arraycopy(tag(route,data),0,data,20,16);
            byte[] expected=data.clone();expected[3]='R';
            if(route!=null)System.arraycopy(tag(route,expected),0,expected,20,16);
            try(DatagramSocket s=new DatagramSocket(0,ip)){
                net.bindSocket(s);
                s.setBroadcast(true);
                for(int i=0;i<3;i++){
                    s.send(new DatagramPacket(data,data.length,broadcast,44229));
                    long end=System.nanoTime()+300000000L;
                    for(int k=0;k<12;k++){
                        long left=end-System.nanoTime();
                        if(left<=0)break;
                        s.setSoTimeout(1+(int)(left/1000000L));
                        DatagramPacket reply=new DatagramPacket(new byte[37],37);
                        try{s.receive(reply);}catch(SocketTimeoutException timeout){break;}
                        InetAddress from=reply.getAddress();
                        if(reply.getPort()!=44229 || reply.getLength()!=36 || !(from instanceof Inet4Address)
                            || (ByteBuffer.wrap(from.getAddress()).getInt()&mask)!=subnet || from.equals(ip))continue;
                        if(MessageDigest.isEqual(expected,Arrays.copyOf(reply.getData(),36)))return from.getHostAddress();
                    }
                }
            }
        }
        return null;
    }
}
