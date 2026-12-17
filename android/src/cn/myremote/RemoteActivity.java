package cn.myremote;

import android.content.Intent;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.concurrent.*;

public final class RemoteActivity extends Ui implements SurfaceHolder.Callback, Touch.Target {
    private final Channel channel=new Channel();
    private final BlockingQueue<byte[]> events=new ArrayBlockingQueue<>(128);
    private final Handler ui=new Handler(Looper.getMainLooper());
    private boolean started;
    private volatile boolean closed, ready;
    private volatile long ping;
    private volatile boolean paused;
    private volatile int generation;
    private byte[] resumeRequest;
    private static final byte[] RESET=new byte[0];
    private long lastStamp, window;
    private int frames;
    private volatile int height;
    private Thread writer;
    private TextView stats, hint;
    private Touch gestures;
    private MainActivity.Invitation invitation;
    private volatile Discovery discovery;
    private volatile boolean graceful;
    private LinearLayout toolbar, compose;
    private FoldPanel upper,lower;
    private TextView fitButton;
    private EditText editor;
    private SurfaceView screen;
    private static final int BG=0xff101c31;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(saved!=null || (invitation=MainActivity.consumeInvitation())==null){finish();return;}
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        height=invitation.qhd?1440:1080;
        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(Color.BLACK);
        LinearLayout header=stack(false),footer=stack(false);
        header.setBackgroundColor(BG);footer.setBackgroundColor(BG);
        LinearLayout top=add(header,stack(true),46,0); top.setBackgroundColor(BG);
        top.setPadding(dp(13),0,dp(6),0);
        stats=label("正在连接…",13,WHITE,false);
        cell(top,stats,-1,1);
        top.addView(button("断开",0xffff9a9c,BG,v->end("已停止共享")),dp(59),dp(40));
        FrameLayout stage=new FrameLayout(this);
        root.addView(stage,new FrameLayout.LayoutParams(-1,-1));
        screen=new SurfaceView(this);
        screen.setSecure(true);
        screen.getHolder().setFixedSize(height*16/9,height);
        stage.addView(screen,new FrameLayout.LayoutParams(-1,-1));
        hint=label("正在查找电脑…",15,WHITE,false);
        hint.setGravity(Gravity.CENTER);
        stage.addView(hint,new FrameLayout.LayoutParams(-1,-1));
        gestures=new Touch(stage,screen,height,this);
        screen.getHolder().addCallback(this);
        compose=add(footer,stack(true),54,0);compose.setBackgroundColor(BG);
        compose.setPadding(dp(6),0,dp(4),0);
        editor=field("输入文字后发送到电脑",1024,false);
        editor.setInputType(InputType.TYPE_CLASS_TEXT);
        editor.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        editor.setOnEditorActionListener((v,id,event)->{sendText();return true;});
        cell(compose,editor,42,1);
        compose.addView(button("发送",WHITE,BLUE,v->sendText()),dp(60),dp(42));
        compose.setVisibility(View.GONE);
        toolbar=add(footer,stack(true),52,0);toolbar.setBackgroundColor(BG);
        cell(toolbar,button("键盘",WHITE,BG,v->keyboard()),-1,1);
        cell(toolbar,button("退格",WHITE,BG,v->click(14)),-1,1);
        cell(toolbar,button("回车",WHITE,BG,v->click(15)),-1,1);
        fitButton=button("完整",0xff8de7cd,BG,v->{gestures.setFill(!gestures.filling());updateFit();});
        cell(toolbar,fitButton,-1,1);
        cell(toolbar,button("复位",WHITE,BG,v->{gestures.reset();updateFit();}),-1,1);
        cell(toolbar,button("手势",WHITE,BG,v->toast("顶部下滑看状态，底部上滑打开工具。双指缩放、平移，点「完整」看全桌面。单击左键，长按或双指轻点右键。")),-1,1);
        upper=new FoldPanel(this,true,header,null);
        lower=new FoldPanel(this,false,footer,()->{if(compose.getVisibility()==View.VISIBLE)keyboard();});
        root.addView(upper,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        root.addView(lower,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        protect(getWindow(),root);
        if(Build.VERSION.SDK_INT>=28){
            WindowManager.LayoutParams p=getWindow().getAttributes();
            p.layoutInDisplayCutoutMode=Build.VERSION.SDK_INT>=30?WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS:
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(p);
        }
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,win)->{
                Insets safe=win.getInsets(WindowInsets.Type.displayCutout()|WindowInsets.Type.systemBars());
                int ime=win.getInsets(WindowInsets.Type.ime()).bottom;
                header.setPadding(safe.left,safe.top,safe.right,0);
                footer.setPadding(safe.left,0,safe.right,Math.max(0,safe.bottom-ime));
                FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)lower.getLayoutParams();
                if(p.bottomMargin!=ime){p.bottomMargin=ime;lower.setLayoutParams(p);}
                return win;
            });
        }
        setContentView(root);
        upper.hold(true);upper.setOpen(true);
        immersive();
    }
    private void immersive(){
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController controller=getWindow().getInsetsController();
            if(controller!=null){
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            }
        }else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
            View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE|
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);
        if(focus&&compose!=null&&compose.getVisibility()!=View.VISIBLE)immersive();
    }
    @Override public void updateFit(){fitButton.setText(gestures.filling()?"完整":"铺满");}
    private void keyboard(){
        InputMethodManager ime=getSystemService(InputMethodManager.class);
        if(compose.getVisibility()==View.VISIBLE){
            ime.hideSoftInputFromWindow(editor.getWindowToken(),0); compose.setVisibility(View.GONE);
            lower.hold(false);immersive();
        } else {
            lower.hold(true);
            compose.setVisibility(View.VISIBLE); editor.requestFocus();
            editor.post(()->ime.showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT));
        }
    }
    private void sendText(){
        if(!ready || editor.length()==0)return;
        byte[] data=editor.getText().toString().getBytes(StandardCharsets.UTF_8);
        offer(ByteBuffer.allocate(data.length+1).put((byte)13).put(data).array());
        editor.setText("");
    }
    @Override public void edge(){
        lower.setOpen(!lower.opened());
    }
    @Override public void click(int kind){ offer(new byte[]{(byte)kind}); }
    @Override public void move(int x,int y){
        offer(ByteBuffer.allocate(5).put((byte)10).putShort((short)x).putShort((short)y).array());
    }
    private void offer(byte[] msg){
        if(ready&&!paused&&!events.offer(msg)) finishSession("网络阻塞，已停止控制",true);
    }
    private void sendEvents(){
        try {
            long next=0;
            while(!closed) {
                long now=SystemClock.elapsedRealtime();
                if(now>=next){
                    channel.send(ByteBuffer.allocate(9).put((byte)16).putLong(now).array());
                    next=now+500;
                }
                byte[] msg=events.poll(Math.max(1,next-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
                if(!closed && msg!=null && (!paused||msg[0]==19))channel.send(msg);
            }
            if(graceful)channel.send(new byte[]{17});
        } catch(Exception e){ ui.post(()->finishSession("网络连接中断",true)); }
    }
    // Reading the network must continue even when the video surface stalls.
    private final BlockingQueue<byte[]> video=new ArrayBlockingQueue<>(30);
    private boolean waitingForIdr;
    private Thread renderer;
    private static boolean isIdr(byte[] frame){
        for(int i=9;i+3<frame.length;i++){
            if(frame[i]==0&&frame[i+1]==0&&frame[i+2]==1){
                int kind=frame[i+3]&31;
                if(kind==5)return true;
                if(kind==1)return false;
            }
        }
        return false;
    }
    private void enqueueFrame(byte[] frame){
        if(waitingForIdr||video.size()>=5){
            if(isIdr(frame)){
                video.clear();
                waitingForIdr=false;
            } else if(waitingForIdr)return;
        }
        if(!video.offer(frame))waitingForIdr=true;
    }
    private void play(Surface surface){
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            int cycle=0;
            while(!closed){
                byte[] frame=video.take();
                if(frame==RESET){cycle=generation;continue;}
                final int session=cycle;
                try(Decoder decoder=new Decoder(frame,height,surface,ui,()->{
                    if(session==generation&&!paused)frameRendered();
                },invitation.internet)){
                    while(!closed && frame!=RESET){
                        long time=ByteBuffer.wrap(frame,1,8).getLong();
                        if(time!=0&&time!=lastStamp){ping=SystemClock.elapsedRealtime()-time; lastStamp=time;}
                        decoder.feed(frame);
                        // A network gap should not leave an already decoded picture
                        // waiting for the next packet. Bound polling even on outages.
                        if(invitation.internet){
                            for(int i=0;i<8;i++){
                                frame=video.poll(4,TimeUnit.MILLISECONDS);
                                if(frame!=null)break;
                                decoder.drain();
                            }
                            if(frame!=null)continue;
                        }
                        frame=video.take();
                    }
                    cycle=generation;
                }
            }
        } catch(InterruptedException ignored){Thread.currentThread().interrupt();}
          catch(Exception ex){ui.post(()->end("解码失败，请检查画质和设备的 H.264 支持"));}
    }
    private void pauseDesktop(byte[] status){
        if(!paused){
            paused=true;
            ready=false;
            generation++;
            events.clear();
            video.clear();
            video.offer(RESET);
            waitingForIdr=false;
        }
        ui.post(()->{
            if(closed||!paused)return;
            ui.removeCallbacks(metrics);
            frames=0;
            ready=false;
            if(compose.getVisibility()==View.VISIBLE)keyboard();
            editor.setText("");
            lower.setOpen(false);
            lower.setVisibility(View.GONE);
            upper.hold(true);
            upper.setOpen(true);
            stats.setText("共享已暂停");
            hint.setBackgroundColor(BG);
            hint.setVisibility(View.VISIBLE);
            if(status[1]==0){
                resumeRequest=null;
                hint.setOnClickListener(null);
                hint.setClickable(true);
                hint.setText("电脑已锁屏或切换到安全桌面\n\n画面和输入已暂停，请在电脑上正常解锁");
            }else{
                if(java.util.Arrays.equals(resumeRequest,status))return;
                resumeRequest=status;
                hint.setText("电脑已解锁\n\n点此继续远控");
                hint.setOnClickListener(v->{
                    if(!paused||resumeRequest!=status)return;
                    byte[] request=java.util.Arrays.copyOfRange(status,1,status.length);
                    request[0]=19;
                    if(events.offer(request)){
                        hint.setText("正在恢复桌面…");
                        hint.setOnClickListener(null);
                        hint.setClickable(true);
                    }
                });
            }
        });
    }
    private void viewSession(){
        String reason="连接已结束";
        byte[] key=null,route=null,fresh=null,enrollment=null;
        boolean verifying=false;
        try {
            android.content.SharedPreferences prefs=getSharedPreferences("remote",0);
            String pin=prefs.getString("pcPin","");
            if(PersonalPassword.isFactory(prefs)){reason="请先在两端设置个人密码";return;}
            key=PersonalPassword.load(prefs);
            if(prefs.contains("route")){
                try{route=PersonalIdentity.loadRoute(prefs,pin);}
                catch(Exception e){reason="授权记录无法读取，请核实电脑后重新授权";return;}
            }
            android.net.ConnectivityManager cm=getSystemService(android.net.ConnectivityManager.class);
            android.net.Network net=cm.getActiveNetwork();
            String host=null;
            try{host=LanDiscovery.find(cm,net,route);}catch(IOException unavailable){}
            if(closed)return;
            if(host!=null){
                invitation.internet=false;
                channel.connect(host,"",44229);
            }else if(!invitation.internet || route==null){
                reason="局域网未找到电脑。请检查两端是否在同一网络、电脑已开启连接，并允许家庭网络访问。";
                return;
            }else{
                ui.post(()->hint.setText("正在获取已授权电脑的加密地址…"));
                byte[] local=null;
                if(!DirectPath.vpn(cm,net)){
                    try{
                        byte[] target=route.length>=81&&(route[65]&0xe0)==0x20?
                            java.util.Arrays.copyOfRange(route,65,81):InetAddress.getByName("2001:4860:4860::8888").getAddress();
                        local=ReturnPath.phone(cm,net,target);
                    }catch(DirectPath.Failure noV6){}
                }
                try(Discovery client=new Discovery(route)){
                    discovery=client;
                    if(closed)return;
                    fresh=client.find(local);
                }catch(Exception offline){
                    if(closed)return;
                    ui.post(()->hint.setText("自动发现未响应，正在尝试上次的直连地址…"));
                }finally{discovery=null;}
                if(closed)return;
                byte[] current=fresh!=null?fresh:route;
                if(current.length<81){reason="未获取到公网地址，请确认电脑已开启互联网连接，并有可直连的网络。";return;}
                byte[] targets=DirectPath.resolve(current,"",DirectPath.hasIPv6(cm,net));
                if((targets[0]&0xe0)!=0x20 && targets.length==16)local=null;
                if(fresh!=null)ui.post(()->hint.setText("已找到电脑，正在建立加密直连…"));
                byte[] secret=java.util.Arrays.copyOf(route,64);
                try {channel.connect(new InternetLink(this,secret,targets,local));}
                catch(DirectPath.Failure failure){
                    reason=fresh==null?"自动发现和直连均未成功，请确认电脑已开启互联网连接，稍后重试。":
                        DirectPath.vpn(cm,net)?"已找到电脑，当前 VPN 路由未能直连。":
                        "已找到电脑，但网络未能直连。请检查两端是否有可达的公网地址，以及路由器是否允许 UDP 44230。";
                    return;
                }finally{java.util.Arrays.fill(secret,(byte)0);}
            }
            if(closed)return;
            verifying=true;
            ui.post(()->hint.setText("正在核对个人密码与设备身份…"));
            channel.personal(key,PersonalIdentity.load(),pin,"");
            channel.allowConfirmation(true);
            if(!invitation.internet && pin.isEmpty())
                ui.post(()->hint.setText("请在电脑上核对以下校验值\n\n"+channel.checkCode+"\n\n只在两端一致时授权"));
            channel.send(new byte[]{3,(byte)(height==1440?1:0),(byte)(invitation.internet?3:5)});
            if(!invitation.internet){
                enrollment=channel.receive();
                if((enrollment.length!=66&&enrollment.length!=82&&enrollment.length!=98)||enrollment[0]!=7||enrollment[65]!=2)
                    throw new GeneralSecurityException();
            }
            byte[] config=channel.receive();
            if(config.length<3||config[0]!=4||config[1]!=3||
                (invitation.internet&&(config.length!=3||config[2]!=2)))throw new GeneralSecurityException();
            channel.allowConfirmation(false);
            PersonalIdentity.remember(prefs,channel.peerIdentity,"",false,invitation.qhd,invitation.internet,enrollment);
            if(fresh!=null)PersonalIdentity.updateRoute(prefs,pin,fresh);
            channel.send(new byte[]{6});
            if(!invitation.internet){
                prefs.edit().remove("wake").apply();
                try{Wake.remember(this,"",java.util.Arrays.copyOfRange(config,1,config.length));}
                catch(Exception ignored){}
            }
            java.util.Arrays.fill(config,(byte)0);
            for(byte[] value:new byte[][]{key,route,fresh,enrollment})if(value!=null)java.util.Arrays.fill(value,(byte)0);
            verifying=false;
            if(closed)return;
            ui.post(()->hint.setText("已验证身份，正在接收桌面…"));
            writer=new Thread(this::sendEvents,"input");writer.start();
            while(!closed){
                byte[] frame=channel.receive();
                if(frame.length==1&&frame[0]==17){reason="电脑已停止共享";return;}
                if((frame.length==2&&frame[0]==18&&frame[1]==0)||(frame.length==18&&frame[0]==18&&frame[1]==1)){
                    pauseDesktop(frame);continue;
                }
                if(frame.length<14||frame[0]!=5)throw new IOException();
                paused=false;
                enqueueFrame(frame);
            }
        }catch(Channel.IdentityMismatch ex){reason="电脑身份不匹配，已拒绝连接。";}
        catch(GeneralSecurityException ex){reason="验证失败，请检查个人密码和手机授权。";}
        catch(DirectPath.Failure ex){reason="电脑地址不可用于直连，请检查网络。";}
        catch(IOException ex){reason=verifying?"验证未完成，请检查个人密码和电脑授权。":"连接中断，可再次点「连接电脑」。";}
        catch(LinkageError ex){reason="当前设备无法加载直连模块，请更新安装包。";}
        catch(Exception ex){reason="未能连接，请检查网络或更新两端。";}
        finally {
            for(byte[] value:new byte[][]{key,route,fresh,enrollment})if(value!=null)java.util.Arrays.fill(value,(byte)0);
            String message=reason;
            ui.post(()->{if(!closed)end(message);});
        }
    }

    @Override public void surfaceCreated(SurfaceHolder holder){
        if(started||closed)return;
        started=true;
        Surface surface=holder.getSurface();
        renderer=new Thread(()->play(surface),"decoder");
        renderer.start();
        new Thread(this::viewSession,"video").start();
    }
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int w,int h){}
    @Override public void surfaceDestroyed(SurfaceHolder holder){end("显示已关闭");}
    private void frameRendered(){
        if(closed)return;
        if(!ready){
            resumeRequest=null;
            hint.setOnClickListener(null);
            lower.setVisibility(View.VISIBLE);
            ui.removeCallbacks(metrics);
            upper.hold(false);upper.setOpen(false);lower.setOpen(false);immersive();
            ready=true; hint.setVisibility(View.GONE); window=SystemClock.elapsedRealtime();
            stats.setText("已连接  ·  "+height+"p");
            ui.postDelayed(metrics,1000);
        }
        frames++;
    }
    private final Runnable metrics=new Runnable(){
        public void run(){
            if(closed||paused)return;
            long now=SystemClock.elapsedRealtime();
            int fps=Math.round(1000f*frames/(now-window));
            stats.setText((invitation.internet?"互联网  ":"局域网  ")+height+"p  ·  "+fps+" fps  ·  "+ping+" ms");
            if(android.util.Log.isLoggable("MyRemotePerf",android.util.Log.DEBUG))
                android.util.Log.d("MyRemotePerf",height+","+frames+","+(now-window)+","+ping);
            stats.setTextColor(fps>30?0xff8de7cd:0xffffd495);
            window=now;frames=0;ui.postDelayed(this,1000);
        }
    };
    private void end(String reason){finishSession(reason,false);}
    private void finishSession(String reason,boolean allowRetry){
        if(closed)return;
        graceful=!allowRetry&&writer!=null;
        closed=true;ready=false;
        Discovery pending=discovery;
        if(pending!=null)pending.close();
        ui.removeCallbacksAndMessages(null);
        if(renderer!=null)renderer.interrupt();
        events.clear();
        video.clear();
        if(editor!=null)editor.setText("");
        if(graceful){
            events.offer(new byte[]{17});
            ui.postDelayed(channel::close,600);
        } else {
            if(writer!=null)writer.interrupt();
            channel.close();
        }
        setResult(RESULT_OK,new Intent().putExtra("reason",reason));
        finish();
    }
    @Override protected void onStop(){super.onStop();end("已离开远程桌面，连接已关闭");}
    @Override public void onBackPressed(){
        if(compose.getVisibility()==View.VISIBLE)keyboard();
        else if(upper.opened()&&ready)upper.setOpen(false);
        else if(lower.opened())lower.setOpen(false);
        else end("已主动断开");
    }
}
