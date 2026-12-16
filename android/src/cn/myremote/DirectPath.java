package cn.myremote;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import java.io.*;
import java.net.*;
import java.util.*;

// Parse only literal addresses received inside the signed, encrypted LAN
// session. DNS resolution is opt-in, for the owner's own explicitly entered name.
final class DirectPath {
    static final class Failure extends IOException {
        final boolean networkHelp;
        Failure(String hint){this(hint,false);}
        Failure(String hint,boolean help){super(hint);networkHelp=help;}
    }
    static boolean vpn(ConnectivityManager cm,Network net){
        NetworkCapabilities cap=net==null?null:cm.getNetworkCapabilities(net);
        return cap!=null && cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }
    // A hint for the UI and candidate ordering only. Tunnels can provide a route
    // without publishing a 2000::/3 address in Android's LinkProperties.
    static boolean hasIPv6(ConnectivityManager cm,Network net){
        LinkProperties props=net==null?null:cm.getLinkProperties(net);
        if(props==null)return false;
        for(android.net.RouteInfo route:props.getRoutes()){
            if(route.isDefaultRoute() && route.getDestination().getAddress() instanceof Inet6Address)return true;
        }
        for(android.net.LinkAddress item:props.getLinkAddresses()){
            InetAddress ip=item.getAddress();
            if(ip instanceof Inet6Address && (ip.getAddress()[0]&0xe0)==0x20)return true;
        }
        return false;
    }
    static boolean hasV4(byte[] targets){
        for(int i=0;i<targets.length;i+=16){
            boolean mapped=targets[i+10]==-1 && targets[i+11]==-1;
            for(int j=0;j<10;j++)mapped&=targets[i+j]==0;
            if(mapped)return true;
        }
        return false;
    }
    // UDP connect selects a local source in the kernel without sending a probe.
    // Never treat its result as proof that the remote endpoint is reachable.
    static boolean sourceAvailable(byte[] targets){
        for(int i=0;i<targets.length;i+=16){
            try(DatagramSocket probe=new DatagramSocket()){
                InetAddress ip=InetAddress.getByAddress(Arrays.copyOfRange(targets,i,i+16));
                probe.connect(new InetSocketAddress(ip,44230));
                InetAddress src=probe.getLocalAddress();
                if(src!=null&&!src.isAnyLocalAddress()&&!src.isLinkLocalAddress())return true;
            }catch(IOException|RuntimeException unavailable){ /* Try the other family. */ }
        }
        return false;
    }
    static Failure failed(boolean cellular,boolean vpn,boolean onlyV6,boolean source){
        if(vpn&&!cellular)return new Failure("当前连接经过 VPN，未能直连。VPN 可能未提供 IPv6 路由，或限制了 UDP。",true);
        if(onlyV6&&!source)return new Failure("家庭目标只有 IPv6，本次网络找不到可用的 IPv6 路由。请检查移动网络或添加家庭公网 IPv4。",true);
        if(cellular)return new Failure("移动数据直连未建立。请检查 VPN 的网络限制、家庭地址及 UDP 44230 入站设置。",true);
        return new Failure("直连未建立。确认电脑等待直连，检查家庭地址是否变化、路由器和 Windows 是否允许 UDP 44230。",true);
    }
    static boolean valid(String name) {
        if(name.isEmpty())return true;
        if(name.length()>253)return false;
        if(name.contains(":")){
            if(!name.matches("[0-9A-Fa-f:]+"))return false;
            try{return InetAddress.getByName(name) instanceof Inet6Address;}
            catch(UnknownHostException e){return false;}
        }
        if(name.matches("[0-9.]+")){
            String[] parts=name.split("\\.",-1);
            if(parts.length!=4)return false;
            for(String s:parts)if(!s.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(s)>255)return false;
            return true;
        }
        if(!name.contains(".")||!name.substring(name.lastIndexOf('.')+1).matches("[A-Za-z]{2,63}"))return false;
        for(String label:name.split("\\.",-1))
            if(!label.matches("[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"))return false;
        return true;
    }
    static byte[] resolve(byte[] route,String manual,boolean v6)throws Failure {
        return resolve(route,manual,v6,null);
    }
    static byte[] resolve(byte[] route,String manual,boolean v6,Network mobile)throws Failure {
        if(route.length!=64 && (route.length<65 || route.length>97 || route[64]!=2 || (route.length-65)%16!=0))
            throw new Failure("绑定资料无效，请在局域网重新连接");
        List<InetAddress> list=new ArrayList<>();
        try{
            if(manual.isEmpty()){
                if(route.length==64)throw new Failure("首次升级需在家用新版局域网个人密码连接一次，同步直连地址");
                for(int i=65;i<route.length;i+=16)list.add(InetAddress.getByAddress(Arrays.copyOfRange(route,i,i+16)));
            }else{
                if(!valid(manual))throw new Failure("请填写自家公网地址或 DDNS 域名，不需要端口");
                list.addAll(Arrays.asList(mobile==null?InetAddress.getAllByName(manual):mobile.getAllByName(manual)));
            }
        }catch(UnknownHostException ex){throw new Failure("直连地址解析失败，请核对自家域名和网络");}
        if(list.isEmpty())throw new Failure("电脑未同步公网地址。请在电脑查看「跨网帮助」，有公网 IPv4 时点「直连地址」填写",true);
        List<InetAddress> v4s=new ArrayList<>(),v6s=new ArrayList<>();
        for(InetAddress ip:list){
            if(ip.isAnyLocalAddress()||ip.isMulticastAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress())continue;
            if(ip instanceof Inet6Address){
                if((ip.getAddress()[0]&0xe0)!=0x20)continue;
                if(!v6s.contains(ip))v6s.add(ip);
            } else {
                byte[] b=ip.getAddress();
                if((b[0]&255)>=224||b[0]==0)continue;
                if(!manual.isEmpty() && (ip.isSiteLocalAddress() || (b[0]==100 && (b[1]&0xc0)==64)))continue;
                if(!v4s.contains(ip))v4s.add(ip);
            }
        }
        // Interleave families so several AAAA records cannot displace the only
        // usable A record in the four candidates accepted by the native layer.
        ByteArrayOutputStream targets=new ByteArrayOutputStream();
        for(int i=0;i<4;i++){
            append(targets,v6?v6s:v4s,i);
            append(targets,v6?v4s:v6s,i);
        }
        if(targets.size()==0)throw new Failure("地址不可用于公网直连。请检查家庭公网 IP 或 DDNS 设置",true);
        return targets.toByteArray();
    }
    private static void append(ByteArrayOutputStream dest,List<InetAddress> list,int index){
        if(dest.size()>=64||index>=list.size())return;
        byte[] b=list.get(index).getAddress();
        if(b.length==4){
            byte[] prefix=new byte[12];prefix[10]=prefix[11]=(byte)255;
            dest.write(prefix,0,12);
        }
        dest.write(b,0,b.length);
    }
}
