package cn.myremote;

import android.app.*;
import android.content.*;
import java.nio.charset.StandardCharsets;
import android.graphics.*;
import android.os.*;
import android.view.*;
import java.util.*;

public final class GestureTest extends Instrumentation implements Touch.Target {
    private final ArrayList<Integer> received=new ArrayList<>();
    private View view;
    private Touch touch;
    private long start;
    private boolean resetDemo,checkCellular;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        resetDemo=b!=null&&"true".equals(b.getString("resetDemo"));
        checkCellular=b!=null&&"true".equals(b.getString("cellular"));
        start();
    }
    @Override public void click(int type){received.add(type);}
    @Override public void move(int x,int y){received.add(10);}
    @Override public void edge(){received.add(20);}
    private void send(int action,int ms,float... xs){
        int n=xs.length;
        MotionEvent.PointerProperties[] properties=new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[n];
        for(int i=0;i<n;i++){
            properties[i]=new MotionEvent.PointerProperties();
            properties[i].id=i;properties[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            coords[i]=new MotionEvent.PointerCoords();
            coords[i].x=xs[i];coords[i].y=500;coords[i].pressure=1;coords[i].size=1;
        }
        MotionEvent event=MotionEvent.obtain(start,start+ms,action,n,properties,coords,0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        touch.onTouch(view,event);event.recycle();
    }
    private void exercise(){
        view=new View(getTargetContext());
        SurfaceView image=new SurfaceView(getTargetContext());
        touch=new Touch(view,image,1080,this);
        view.layout(0,0,1000,1000);start=SystemClock.uptimeMillis();
        if(Math.abs(image.getScaleY()-1)>.01f||Math.abs(image.getScaleX()-16f/9)>.01f)
            throw new AssertionError("Default cover");
        view.layout(0,0,2300,1000);
        if(Math.abs(image.getScaleX()-1)>.01f||image.getScaleY()<1.29f)
            throw new AssertionError("Landscape cover");
        view.layout(0,0,1000,1000);touch.setFill(false);
        if(Math.abs(image.getScaleX()-1)>.01f||Math.abs(image.getScaleY()-9f/16)>.01f)
            throw new AssertionError("Original aspect ratio");
        send(0,0,500);send(1,50,500);
        send(0,0,500);send(2,50,800);send(1,100,800);
        send(0,0,500);send(1,ViewConfiguration.getLongPressTimeout()+30,500);
        send(0,0,330);send(261,15,330,670);send(262,60,330,670);send(1,80,330);
        send(0,0,330);send(261,15,330,670);send(2,34,160,840);send(262,60,160,840);send(1,80,160);
        if(Math.abs(image.getScaleX()-2)>0.01f)throw new AssertionError("Zoom "+image.getScaleX());
        send(0,0,330);send(261,15,330,670);send(2,34,415,585);send(262,60,415,585);send(1,80,415);
        if(Math.abs(image.getScaleX()-1)>0.01f)throw new AssertionError("Restore "+image.getScaleX());
        send(0,0,5);send(2,80,390);send(1,90,390);
        if(!received.equals(Arrays.asList(11,10,12,12,20))) throw new AssertionError(received.toString());
    }
    private void privacy() throws Exception {
        Context isolated=new ContextWrapper(getTargetContext()){
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return super.getSharedPreferences("myremote_instrumentation_only",mode);
            }
        };
        SharedPreferences prefs=isolated.getSharedPreferences("remote",0);
        try {
            if(!PersonalPassword.isFactory(prefs))throw new AssertionError("Factory setting missing");
            String sample="春天 🌱 ABC-900";
            PersonalPassword.save(prefs,sample.toCharArray());
            byte[] key=PersonalPassword.derive(sample.toCharArray());
            if(!Base64.getEncoder().encodeToString(key).equals("ktSGb9TzjhW9gs7B1S6jqUXSseeknsAB4AoI/jsBwcA="))
                throw new AssertionError("Android and Windows Unicode key mismatch");
            String record=prefs.getString("personal","");
            if(record.isEmpty()||record.contains(sample)||record.contains(Base64.getEncoder().encodeToString(key))||
               !Arrays.equals(key,PersonalPassword.load(prefs))||PersonalPassword.isFactory(prefs))
                throw new AssertionError("Personal password protection");
            prefs.edit().putString("personal",(record.startsWith("A")?"B":"A")+record.substring(1)).commit();
            try{PersonalPassword.load(prefs);throw new AssertionError("Corrupt password accepted");}
            catch(java.security.GeneralSecurityException expected){}
            byte[] route=new byte[65];
            new java.security.SecureRandom().nextBytes(route);
            route[0]=7;
            String fingerprint=Channel.hex(java.security.MessageDigest.getInstance("SHA-256").digest(route));
            PersonalIdentity.remember(prefs,fingerprint,"10.0.2.2",false,false,false,route);
            byte[] payload=Arrays.copyOfRange(route,1,65);
            String sealed=prefs.getString("route","");
            if(sealed.contains(Base64.getEncoder().encodeToString(payload))||
                !Arrays.equals(PersonalIdentity.loadRoute(prefs,fingerprint),payload))
                throw new AssertionError("Route key privacy");
            String other=(fingerprint.startsWith("A")?"B":"A")+fingerprint.substring(1);
            try{PersonalIdentity.loadRoute(prefs,other);throw new AssertionError("Changed PC accepted");}
            catch(java.security.GeneralSecurityException expected){}
            prefs.edit().putString("route",(sealed.startsWith("A")?"B":"A")+sealed.substring(1)).commit();
            try{PersonalIdentity.loadRoute(prefs,fingerprint);throw new AssertionError("Tampered route accepted");}
            catch(java.security.GeneralSecurityException expected){}
            byte[] direct=Arrays.copyOf(route,82);direct[65]=2;
            byte[] ip=java.net.InetAddress.getByName("2001:db8::1").getAddress();
            System.arraycopy(ip,0,direct,66,16);
            PersonalIdentity.remember(prefs,fingerprint,"10.0.2.2",false,false,false,direct);
            byte[] receivedRoute=PersonalIdentity.loadRoute(prefs,fingerprint);
            if(!Arrays.equals(ip,DirectPath.resolve(receivedRoute,"",true)))throw new AssertionError("IPv6 delivery");
            if(!Arrays.equals(ip,DirectPath.resolve(receivedRoute,"",false)))
                throw new AssertionError("Missing network hint must not suppress an IPv6 attempt");
            byte[] dual=Arrays.copyOf(receivedRoute,97);
            byte[] v4=DirectPath.resolve(receivedRoute,"192.0.2.6",false);
            System.arraycopy(v4,0,dual,81,16);
            byte[] targets=DirectPath.resolve(dual,"",false);
            if(targets.length!=32||!DirectPath.hasV4(targets)||
                !Arrays.equals(v4,Arrays.copyOf(targets,16))||
                !Arrays.equals(ip,Arrays.copyOfRange(targets,16,32)))
                throw new AssertionError("Dual-stack candidate loss");
            if(!Arrays.equals(ip,Arrays.copyOf(DirectPath.resolve(dual,"",true),16))||
                DirectPath.hasV4(ip)||!DirectPath.failed(false,true,true,false).getMessage().contains("VPN")||
                !DirectPath.failed(true,false,true,false).getMessage().contains("IPv6 路由"))
                throw new AssertionError("VPN / IPv6 diagnostics");
            try{DirectPath.resolve(payload,"",true);throw new AssertionError("Legacy route should require sync");}
            catch(DirectPath.Failure expected){}
            for(String value:new String[]{"10.0.2.2","127.0.0.1","100.64.1.1","fc00::1","fe80::1","ff02::1"}){
                try{DirectPath.resolve(receivedRoute,value,true);throw new AssertionError("Nonpublic override");}
                catch(DirectPath.Failure expected){}
            }
            for(String value:new String[]{"https://a.example","1.2.3.4:443","u@host.com","256.1.1.1","127.1","::1%test","-x.com"})
                if(DirectPath.valid(value))throw new AssertionError("Accepted invalid target");
            if(!DirectPath.valid("home.example.org")||!DirectPath.valid("2001:db8::23")||
                DirectPath.resolve(receivedRoute,"192.0.2.6",false).length!=16)throw new AssertionError("Manual IP or name");
            PersonalIdentity.overrideHost(prefs,"home.example.org");
            if(prefs.getString("directHost","").contains("home.example.org")||
               !PersonalIdentity.overrideHost(prefs).equals("home.example.org"))throw new AssertionError("Host override privacy");
            prefs.edit().putString("pcPin",other).commit();
            try{PersonalIdentity.overrideHost(prefs);throw new AssertionError("Wrong pin accepted");}
            catch(java.security.GeneralSecurityException expected){}
            PersonalIdentity.forget(prefs);
            if(prefs.contains("directHost")||prefs.contains("route")||prefs.contains("pcPin"))throw new AssertionError("Forgotten route retained");
            byte[] marker=("\u0004"+"001122334455|192.0.2.255|").getBytes(StandardCharsets.US_ASCII);
            Wake.remember(isolated,"relay.invalid",marker);
            String stored=prefs.getString("wake","");
            if(stored.isEmpty()||stored.contains("001122334455")||stored.contains("relay.invalid"))
                throw new AssertionError("Plaintext wake record");
            if(!Wake.send(isolated).contains("未配置"))throw new AssertionError("Wrong record");
            prefs.edit().putString("wake",(stored.charAt(0)=='A'?"B":"A")+stored.substring(1)).apply();
            try{Wake.send(isolated);throw new AssertionError("Altered wake record accepted");}
            catch(java.security.GeneralSecurityException expected){}
        } finally { prefs.edit().clear().commit(); }
    }
    private void cellular()throws Exception{
        Context app=getTargetContext();
        android.net.ConnectivityManager cm=app.getSystemService(android.net.ConnectivityManager.class);
        if(cm.getBoundNetworkForProcess()!=null)throw new AssertionError("Test process already bound");
        for(int i=0;i<2;i++){
            try(CellularRoute request=new CellularRoute(app,()->{})){
                android.net.Network net=request.acquire();
                if(!net.equals(cm.getBoundNetworkForProcess())||
                    !cm.getNetworkCapabilities(net).hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)||
                    DirectPath.vpn(cm,net))throw new AssertionError("Did not select mobile network");
            }
            if(cm.getBoundNetworkForProcess()!=null)throw new AssertionError("Binding leaked after close");
        }
        CellularRoute cancelled=new CellularRoute(app,()->{});
        cancelled.close(); cancelled.close();
        try{cancelled.acquire();throw new AssertionError("Late bind after cancellation");}
        catch(DirectPath.Failure expected){}
        if(cm.getBoundNetworkForProcess()!=null)throw new AssertionError("Cancelled binding leaked");
    }
    @Override public void onStart(){
        Bundle b=new Bundle();
        if(resetDemo){
            try {
                SharedPreferences prefs=getTargetContext().getSharedPreferences("remote",0);
                if(!Arrays.equals(PersonalPassword.load(prefs),PersonalPassword.derive("DemoSession953".toCharArray())))
                    throw new AssertionError("Not the test password");
                if(!prefs.edit().remove("personal").commit()||!PersonalPassword.isFactory(prefs))
                    throw new AssertionError("Unable to clear fixture");
                b.putString("result","PASS removed temporary emulator password");
                finish(Activity.RESULT_OK,b);
            }catch(Throwable e){b.putString("result","FAIL "+e);finish(Activity.RESULT_CANCELED,b);}
            return;
        }
        runOnMainSync(()->{
            try { exercise(); b.putString("result","PASS tap, drag, hold, two fingers, zoom in/out, edge"); }
            catch(Throwable t){b.putString("result","FAIL "+t);}
        });
        try {
            privacy();
            b.putString("result",b.getString("result")+", password, dual stack, VPN hints, route binding, forget, wake encryption and tamper rejection");
            if(checkCellular){
                cellular();
                b.putString("result",b.getString("result")+", cellular selection, restoration, cancellation");
            }
        }
        catch(Throwable e){ b.putString("result","FAIL "+e); }
        finish(b.getString("result").startsWith("PASS")?Activity.RESULT_OK:Activity.RESULT_CANCELED,b);
    }
}
