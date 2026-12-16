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
    private CellularRoute mobile;
    private volatile boolean networkHelp;
    private boolean resuming;
    private volatile boolean recoverable, graceful;
    private LinearLayout toolbar, compose;
    private FoldPanel upper,lower;
    private TextView fitButton;
    private EditText editor;
    private SurfaceView screen;
    private static final int BG=0xff101c31;

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(saved!=null || (invitation=MainActivity.consumeInvitation())==null){finish();return;}
        if(invitation.internet && invitation.cellular){
            mobile=new CellularRoute(getApplicationContext(),()->{
                networkHelp=true;
                end("所选移动网络已断开，请重新连接");
            });
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        resuming=invitation.ticket!=null;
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
        hint=label(invitation.personal?"正在验证个人密码和电脑身份…":
            resuming?"正在验证个人密码和上次连接…":"正在验证双方的配对码…",15,WHITE,false);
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
        String reason="连接已结束，请重新配对";
        boolean retry=resuming, verifying=false, connected=false, enroll=false;
        try {
            String host=invitation.address,room=invitation.room;
            android.content.SharedPreferences prefs=getSharedPreferences("remote",0);
            if(invitation.personal){
                byte[] key;
                try {
                    boolean factory=PersonalPassword.isFactory(prefs);
                    if(factory && invitation.internet){reason="请在两端设置相同的自定义密码";return;}
                    enroll=!factory && room.isEmpty() && !invitation.internet;
                    key=PersonalPassword.load(prefs);
                }
                catch(Exception ex){reason="无法读取个人密码，请重新设置";return;}
                try {
                    String pin=prefs.getString("pcPin","");
                    if(invitation.internet){
                        ui.post(()->hint.setText("正在直连家庭电脑 · UDP 44230…"));
                        byte[] route;
                        try{route=PersonalIdentity.loadRoute(prefs,pin);}
                        catch(Exception ex){reason="绑定资料失效，请回到局域网重新连接";return;}
                        byte[] secret=java.util.Arrays.copyOf(route,64);
                        try{
                            String manual;
                            try{manual=PersonalIdentity.overrideHost(prefs);}
                            catch(Exception ex){throw new DirectPath.Failure("无法读取直连地址，请在「直连地址」重新保存");}
                            android.net.ConnectivityManager cm=getSystemService(android.net.ConnectivityManager.class);
                            if(mobile!=null)ui.post(()->hint.setText("正在请求本次使用移动数据…"));
                            android.net.Network net=mobile==null?cm.getActiveNetwork():mobile.acquire();
                            boolean vpn=DirectPath.vpn(cm,net);
                            if(closed)return;
                            byte[] targets=DirectPath.resolve(route,manual,DirectPath.hasIPv6(cm,net),mobile==null?null:net);
                            byte[] local=null;
                            if(mobile==null&&!vpn&&manual.isEmpty()&&ReturnPath.enabled(prefs)){
                                try{
                                    byte[] pc=ReturnPath.computer(route);
                                    byte[] src=ReturnPath.phone(cm,net,pc);
                                    local=src;
                                }catch(DirectPath.Failure unavailable){ /* Keep the regular candidates. */ }
                            }
                            boolean v6Only=!DirectPath.hasV4(targets);
                            // Allow addresses and routes to settle after Wi-Fi is turned off.
                            // A missing Android address or route is never a hard rejection.
                            for(int i=0;i<6&&!closed&&!DirectPath.sourceAvailable(targets);i++)
                                Thread.sleep(250);
                            if(closed)return;
                            ui.post(()->hint.setText((mobile!=null?"移动数据":vpn?"系统 VPN":"系统网络")+" · 正在直连家庭电脑…"));
                            try{channel.connect(new InternetLink(this,secret,targets,local));}
                            catch(DirectPath.Failure failure){
                                if(!failure.networkHelp)throw failure;
                                if(local!=null)throw new DirectPath.Failure("双向直连超时。更换热点或地址变化后，请生成新的双向码并在电脑更新。",true);
                                throw DirectPath.failed(mobile!=null,vpn,v6Only,DirectPath.sourceAvailable(targets));
                            }
                            ui.post(()->hint.setText("直连已建立，正在核验密码和设备签名…"));
                        } finally {java.util.Arrays.fill(route,(byte)0);java.util.Arrays.fill(secret,(byte)0);}
                    } else channel.connect(host,room,44229);
                    connected=true;
                    channel.personal(key,PersonalIdentity.load(),pin,room);
                } finally {java.util.Arrays.fill(key,(byte)0);}
                channel.allowConfirmation(true);
                if(!invitation.internet)
                    ui.post(()->hint.setText("若电脑提示授权，请核对校验值\n\n"+channel.checkCode+"\n\n只在两端一致时允许"));
            } else if(resuming){
                if(SystemClock.elapsedRealtime()>=invitation.expires){retry=false;reason="重连已过期，请重新配对";return;}
                byte[] key;
                try {key=PersonalPassword.load(getSharedPreferences("remote",0));}
                catch(Exception ex){reason="无法读取个人密码，请重新设置";return;}
                try {
                    byte[] prior=invitation.ticket;
                    channel.connect(host,room.isEmpty()?"":Channel.resumeRoom(prior));
                    verifying=true;
                    channel.resume(prior,key);
                    verifying=false;
                    retry=false;
                } finally {java.util.Arrays.fill(key,(byte)0);}
            } else {
                channel.connect(host,room);
                try {channel.pair(invitation.pc,invitation.phone);}
                finally {invitation.pc=invitation.phone=null;}
            }
            channel.send(new byte[]{3,(byte)(height==1440?1:0),(byte)(enroll?5:invitation.personal?3:1)});
            byte[] route=null, config;
            try{
                if(enroll){
                    route=channel.receive();
                    if((route.length!=66&&route.length!=82&&route.length!=98)||route[0]!=7||route[65]!=2)throw new GeneralSecurityException();
                }
                config=channel.receive();
                if(config[0]!=4) throw new IOException();
                if(invitation.personal){
                    if(config.length<3||config[1]!=3)throw new GeneralSecurityException();
                    if(invitation.internet && (config.length!=3 || config[2]!=2))throw new GeneralSecurityException();
                    channel.allowConfirmation(false);
                    PersonalIdentity.remember(prefs,channel.peerIdentity,host,!room.isEmpty(),invitation.qhd,invitation.internet,route);
                }
            }finally{if(route!=null)java.util.Arrays.fill(route,(byte)0);}
            if(config.length>=2&&config[1]==(invitation.personal?3:1)){
                config[1]=4;
                byte[] record=java.util.Arrays.copyOfRange(config,1,config.length);
                java.util.Arrays.fill(config,(byte)0);
                config=record;
                channel.send(new byte[]{6});
                recoverable=!invitation.personal;
            }
            try {
                if(!invitation.internet){
                    prefs.edit().remove("wake").apply();
                    Wake.remember(this,room.isEmpty()?"":host,config);
                }
            }
            catch(Exception skip) { ui.post(()->toast("当前网卡或系统不支持保存唤醒资料")); }
            finally {java.util.Arrays.fill(config,(byte)0);}
            if(closed)return;
            ui.post(()->hint.setText("已配对，正在接收桌面…"));
            writer=new Thread(this::sendEvents,"input"); writer.start();
            while(!closed){
                byte[] frame=channel.receive();
                if(frame.length==1&&frame[0]==17){reason="电脑已停止共享";recoverable=false;return;}
                if((frame.length==2&&frame[0]==18&&frame[1]==0)||
                   (frame.length==18&&frame[0]==18&&frame[1]==1)){
                    pauseDesktop(frame);
                    continue;
                }
                if(frame[0]!=5||frame.length<14){recoverable=false;throw new IOException();}
                paused=false;
                enqueueFrame(frame);
            }
        } catch(Channel.IdentityMismatch ex){reason="电脑身份或 ID 不匹配，已拒绝连接。请先核实电脑。";}
          catch(DirectPath.Failure ex){reason=ex.getMessage();networkHelp=ex.networkHelp;}
          catch(ConnectException|UnknownHostException ex) { reason=invitation.personal?"请检查地址和网络，并在电脑开启密码通道":"连接失败，请核对地址并先在电脑允许连接"; }
          catch(SocketTimeoutException ex){ reason="连接超时，请检查网络后重新配对"; }
          catch(GeneralSecurityException ex){ recoverable=false;reason=invitation.personal?"身份验证失败，请检查个人密码和手机授权":"身份校验失败，请重新交换配对码"; }
          catch(EOFException ex){ reason=ready?"电脑已停止共享":"对端未通过配对或编码器未就绪，请检查电脑端"; }
          catch(javax.net.ssl.SSLException ex){reason="中继安全连接失败，请检查证书和域名";}
          catch(IOException ex){reason="连接已关闭，请核对地址和电脑端状态";}
          catch(LinkageError ex){reason="当前设备无法加载互联网模块，请更新安装包";}
          catch(Exception ex){ reason="连接或视频格式异常，请检查设备兼容性"; }
        finally {
            if(invitation.personal && !reason.equals("电脑已停止共享") &&
                (reason.startsWith("对端")||reason.startsWith("连接已关闭")||reason.startsWith("连接超时")))
                reason=ready?"连接已中断，可再次点击个人密码连接":"请核对个人密码、电脑授权和通道状态";
            if(invitation.internet&&!connected&&reason.startsWith("请核对个人密码"))
                reason="直连未建立，请检查手机网络及电脑「跨网帮助」";
            if(enroll && !ready && reason.startsWith("请核对个人密码"))
                reason="绑定未完成，请核对密码和授权，并将电脑端更新至 1.4.0 或以上";
            boolean allow=retry||recoverable, failed=verifying;
            String message=failed?"验证未通过，请核对两端的个人密码和电脑状态":
                retry?"重连未完成，请检查网络、个人密码和电脑状态":reason;
            ui.post(()->{
                if(closed)return;
                if(failed)invitation.failures++;
                finishSession(message,allow);
            });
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
            stats.setText((mobile!=null?"移动直连  ":invitation.internet?"直连  ":"")+height+"p  ·  "+fps+" fps  ·  "+ping+" ms");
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
        if(invitation!=null){
            if(allowRetry&&recoverable){
                invitation.clear();
                invitation.ticket=channel.copyTicket();
                invitation.expires=SystemClock.elapsedRealtime()+120000;
                invitation.failures=0;
                reason="连接中断，电脑仍在等待时可用个人密码重连";
            }
            if(allowRetry&&invitation.ticket!=null&&invitation.failures<3&&SystemClock.elapsedRealtime()<invitation.expires)
                MainActivity.remember(invitation);
            else {
                if(invitation.failures>=3)reason="验证失败 3 次，请重新配对";
                invitation.clear();
            }
        }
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
        if(mobile!=null)mobile.close();
        setResult(RESULT_OK,new Intent().putExtra("reason",reason).putExtra("networkHelp",networkHelp)
            .putExtra("cellular",mobile!=null));
        finish();
    }
    @Override protected void onStop(){super.onStop();end("已离开远程桌面，连接已关闭");}
    @Override protected void onDestroy(){
        if(mobile!=null)mobile.close();
        super.onDestroy();
    }
    @Override public void onBackPressed(){
        if(compose.getVisibility()==View.VISIBLE)keyboard();
        else if(upper.opened()&&ready)upper.setOpen(false);
        else if(lower.opened())lower.setOpen(false);
        else end("已主动断开");
    }
}
