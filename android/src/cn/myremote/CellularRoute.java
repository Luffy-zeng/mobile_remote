package cn.myremote;

import android.content.Context;
import android.net.*;
import android.os.Handler;
import android.os.Looper;
import java.io.Closeable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

// One explicit foreground session. Iroh creates native UDP sockets on its own
// threads, so the app binding must be established before opening the endpoint.
// Android and the user's VPN decide whether this request is permitted.
final class CellularRoute extends ConnectivityManager.NetworkCallback implements Closeable {
    private final ConnectivityManager manager;
    private final Runnable disconnected;
    private final CountDownLatch ready=new CountDownLatch(1);
    private Network selected;
    private boolean registered, bound, closed, lost;
    CellularRoute(Context app,Runnable onLoss){
        manager=app.getSystemService(ConnectivityManager.class);
        disconnected=onLoss;
    }
    private static DirectPath.Failure denied(){
        return new DirectPath.Failure("无法使用移动数据。请检查流量开关、SIM 卡和 VPN 的网络限制。未切换到其他网络。",true);
    }
    Network acquire() throws DirectPath.Failure,InterruptedException {
        try {
            NetworkRequest request=new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
            synchronized(this){
                if(closed||registered)throw denied();
                manager.requestNetwork(request,this,new Handler(Looper.getMainLooper()),8000);
                registered=true;
            }
            if(!ready.await(9,TimeUnit.SECONDS))throw denied();
            synchronized(this){
                if(closed||lost||selected==null)throw denied();
                NetworkCapabilities caps=manager.getNetworkCapabilities(selected);
                if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)||
                   !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)||
                   caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||
                   !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)||
                   manager.getBoundNetworkForProcess()!=null)throw denied();
                bound=manager.bindProcessToNetwork(selected);
                if(!bound||!selected.equals(manager.getBoundNetworkForProcess()))throw denied();
                return selected;
            }
        }catch(RuntimeException unavailable){throw denied();}
    }
    @Override public synchronized void onLinkPropertiesChanged(Network network,LinkProperties props){
        if(!closed&&!lost&&selected==null&&!props.getLinkAddresses().isEmpty()){
            selected=network;
            ready.countDown();
        }
    }
    @Override public synchronized void onUnavailable(){lost=true;ready.countDown();}
    @Override public synchronized void onLost(Network network){
        if(!closed&&network.equals(selected)){
            lost=true;ready.countDown();
            if(bound)disconnected.run();
        }
    }
    @Override public synchronized void close(){
        if(closed)return;
        closed=true;
        ready.countDown();
        try {
            if(bound && selected.equals(manager.getBoundNetworkForProcess()))
                manager.bindProcessToNetwork(null);
        } finally {
            if(registered)try {manager.unregisterNetworkCallback(this);}
            catch(IllegalArgumentException alreadyReleased){ /* Request timed out. */ }
        }
    }
}
