package cn.myremote;

import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.util.Arrays;

// Crypto interop only. These fixture addresses are parsed, never contacted.
public final class AddressCodeProbe {
    private static final long NOW=1800000000L;
    private static void reject(String code,byte[] route,long now)throws Exception {
        try{ReturnPath.update(code,route,now);throw new AssertionError("Invalid home code accepted");}
        catch(GeneralSecurityException expected){}
    }
    public static void main(String[] args)throws Exception{
        byte[] route=new byte[64];
        for(int i=0;i<64;i++)route[i]=(byte)i;
        String code=args[0];
        byte[] next=ReturnPath.update(code,route,NOW);
        if(!Arrays.equals(ReturnPath.computer(next),InetAddress.getByName("2606:4700:4700::1111").getAddress()))
            throw new AssertionError("Wrong home address");
        reject(code,route,NOW+600);
        reject(code,route,NOW-121);
        reject(code.substring(0,5)+(code.charAt(5)=='A'?'B':'A')+code.substring(6),route,NOW);
        route[6]^=1;
        reject(code,route,NOW);
        for(String ip:new String[]{"2001:4860:4860::8888","::1","fc00::1","2606:4700:4700::1111"})
            System.out.println(ReturnPath.seal(next,InetAddress.getByName(ip).getAddress(),NOW+ReturnPath.TTL));
    }
}
