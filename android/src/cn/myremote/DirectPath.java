package cn.myremote;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import java.io.*;
import java.net.*;
import java.util.*;

// Parse only literal addresses received inside the signed, encrypted LAN
// session. DNS resolution is opt-in, for the owner's own explicitly entered name.
final class DirectPath {
    static final class Failure extends IOException {
        Failure(String hint){super(hint);}
    }
    static boolean hasIPv6(Context context){
        ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);
        LinkProperties props=cm.getLinkProperties(cm.getActiveNetwork());
        if(props==null)return false;
        for(android.net.LinkAddress item:props.getLinkAddresses()){
            InetAddress ip=item.getAddress();
            if(ip instanceof Inet6Address && (ip.getAddress()[0]&0xe0)==0x20)return true;
        }
        return false;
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
        if(route.length!=64 && (route.length<65 || route.length>97 || route[64]!=2 || (route.length-65)%16!=0))
            throw new Failure("绑定资料无效，请在局域网重新连接");
        List<InetAddress> list=new ArrayList<>();
        try{
            if(manual.isEmpty()){
                if(route.length==64)throw new Failure("首次升级需在家用新版局域网个人密码连接一次，同步直连地址");
                for(int i=65;i<route.length;i+=16)list.add(InetAddress.getByAddress(Arrays.copyOfRange(route,i,i+16)));
            }else{
                if(!valid(manual))throw new Failure("请填写自家公网地址或 DDNS 域名，不需要端口");
                list.addAll(Arrays.asList(InetAddress.getAllByName(manual)));
            }
        }catch(UnknownHostException ex){throw new Failure("直连地址解析失败，请核对自家域名和网络");}
        if(list.isEmpty())throw new Failure("电脑未同步公网地址。请在电脑查看「跨网帮助」，有公网 IPv4 时点「直连地址」填写");
        ByteArrayOutputStream targets=new ByteArrayOutputStream();
        boolean needsV6=false;
        for(InetAddress ip:list){
            if(ip.isAnyLocalAddress()||ip.isMulticastAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress())continue;
            if(ip instanceof Inet6Address){
                if((ip.getAddress()[0]&0xe0)!=0x20)continue;
                if(!v6){needsV6=true;continue;}
            } else {
                byte[] b=ip.getAddress();
                if((b[0]&255)>=224||b[0]==0)continue;
                if(!manual.isEmpty() && (ip.isSiteLocalAddress() || (b[0]==100 && (b[1]&0xc0)==64)))continue;
                byte[] prefix=new byte[12]; prefix[10]=prefix[11]=(byte)255;
                targets.write(prefix,0,prefix.length);
            }
            byte[] b=ip.getAddress();targets.write(b,0,b.length);
            if(targets.size()==64)break;
        }
        if(targets.size()==0)throw new Failure(needsV6?
            "手机当前没有公网 IPv6。请切换支持 IPv6 的网络，或配置家庭公网 IPv4 直连":
            "地址不可用于公网直连。请检查家庭公网 IP 或 DDNS 设置");
        return targets.toByteArray();
    }
}
