package cn.myremote;

import android.content.*;
import android.app.AlertDialog;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.Arrays;
import java.util.Locale;

public final class MainActivity extends Ui {
    // Only the foreground pairing screen can hand off a new, single-use invitation.
    static final class Invitation {
        final String address, room;
        final boolean qhd;
        String pc, phone;
        boolean personal, internet, cellular;
        byte[] ticket;
        long expires;
        int failures;
        Invitation(String address,String room,boolean qhd,String pc,String phone){
            this.address=address;this.room=room;this.qhd=qhd;this.pc=pc;this.phone=phone;
        }
        void clear(){
            pc=phone=null;
            if(ticket!=null)Arrays.fill(ticket,(byte)0);
            ticket=null;
        }
    }
    // All transfers happen on the main thread. Nothing is placed in an Intent or saved state.
    private static Invitation invitation, pending;
    static Invitation consumeInvitation() {
        Invitation once=invitation;invitation=null;return once;
    }
    static void remember(Invitation prior) {
        discard();
        pending=prior;
    }
    private static void discard(){
        if(pending!=null)pending.clear();
        pending=null;
    }
    private LinearLayout recovery;
    private TextView retry;
    private AlertDialog passwordDialog;
    private String phone;
    private EditText address, pc, room;
    private TextView local, relay, small, high, code, hostLabel, status, wake;
    private boolean online, qhd, personalMode;
    private boolean internet;
    private TextView internetTab, internetInfo, directHost, twoWay;
    private LinearLayout routeActions;
    private TextView pairTab, personalTab, pcLabel, connectButton, change, instruction;
    private SharedPreferences prefs;
    private static final int MUTED=0xffe8effb;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences("remote",0);
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(CLOUD);
        LinearLayout body=stack(false);
        int gap=Math.max(dp(20),(getResources().getDisplayMetrics().widthPixels-dp(450))/2);
        body.setPadding(gap,dp(21),gap,dp(24));
        scroll.addView(body);
        LinearLayout brand=add(body,stack(true),36,0);
        ImageView mark=new ImageView(this); mark.setImageResource(R.drawable.remote);
        brand.addView(mark,dp(34),dp(34));
        cell(brand,label("  My Remote",21,INK,true),-1,1);
        brand.addView(button("设置密码",BLUE,MUTED,v->password()),dp(88),dp(36));
        recovery=add(body,stack(true),48,16);
        retry=button("",WHITE,BLUE,v->resumePrevious());
        cell(recovery,retry,-1,1);
        recovery.addView(button("放弃",SUB,Color.TRANSPARENT,v->{
            discard();updateRecovery();status.setText("已放弃重连，请重新配对");
        }),dp(62),dp(46));
        recovery.setVisibility(View.GONE);
        LinearLayout banner=add(body,stack(false),-2,20);
        GradientDrawable hero=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff193a7d,0xff275fdc});
        hero.setCornerRadius(dp(20)); banner.setBackground(hero);
        banner.setPadding(dp(20),dp(10),dp(20),dp(9));
        LinearLayout methods=add(banner,stack(true),36,0);
        pairTab=button("配对码连接",WHITE,0,v->method(false));
        personalTab=button("个人密码连接",WHITE,0,v->method(true));
        cell(methods,pairTab,-1,1);
        cell(methods,personalTab,-1,1);
        LinearLayout row=add(banner,stack(true),51,1);
        code=label("",32,WHITE,true);
        code.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
        cell(row,code,-1,1);
        change=button("换一组",WHITE,0x36ffffff,v->{
            if(!personalMode){reset();return;}
            new AlertDialog.Builder(this).setTitle("忘记电脑？")
                .setMessage("将清除电脑身份和地址。撤销手机权限请在电脑端点「解除授权」。")
                .setNegativeButton("取消",null).setPositiveButton("忘记",(d,i)->{
                    PersonalIdentity.forget(prefs);method(true);
                }).show();
        });
        row.addView(change,dp(72),dp(34));
        instruction=add(banner,label("",12,0xffd3e3ff,false),-2,3);

        LinearLayout card=add(body,stack(false),-2,15);
        card.setPadding(dp(17),dp(17),dp(17),dp(18)); card.setBackground(bg(WHITE,20));
        LinearLayout tabs=add(card,stack(true),44,0);
        tabs.setBackground(bg(CLOUD,12)); tabs.setPadding(dp(4),dp(4),dp(4),dp(4));
        local=button("局域网",INK,CLOUD,v->mode(false));
        internetTab=button("互联网",INK,CLOUD,v->internetMode());
        relay=button("自建中继",INK,CLOUD,v->mode(true));
        cell(tabs,local,-1,1);cell(tabs,internetTab,-1,1); cell(tabs,relay,-1,1);
        hostLabel=add(card,label("电脑地址",14,INK,true),-2,17);
        internetInfo=add(card,label("",13,SUB,false),-2,8);
        internetInfo.setLineSpacing(dp(4),1);
        routeActions=add(card,stack(true),44,8);
        directHost=button("直连地址 · 自动",BLUE,CLOUD,v->editHost());
        cell(routeActions,directHost,-1,1);
        routeActions.addView(new View(this),dp(7),1);
        twoWay=button("双向直连码",BLUE,CLOUD,v->returnCode());
        cell(routeActions,twoWay,-1,1);
        if(hasDataSim()){
            routeActions.addView(new View(this),dp(7),1);
            cell(routeActions,button("用移动数据直连",BLUE,MUTED,v->confirmMobile()),-1,1);
        }
        address=add(card,field("",255,false),46,7);
        room=add(card,field("电脑端的 10 位房间号",32,false),46,8);
        pcLabel=add(card,label("电脑配对码",14,INK,true),-2,14);
        pc=add(card,field("输入电脑上显示的 8 位数字",8,true),46,7);
        LinearLayout res=add(card,stack(true),38,15);
        cell(res,label("画质",14,INK,true),-1,0.7f);
        small=button("1080p",INK,CLOUD,v->quality(false));
        high=button("2K",INK,CLOUD,v->quality(true));
        cell(res,small,-1,1); res.addView(new View(this),dp(8),1); cell(res,high,-1,1);
        connectButton=add(card,button("连接电脑",WHITE,BLUE,v->connect()),50,17);
        status=add(body,label("",13,SUB,false),-2,14);
        status.setGravity(Gravity.CENTER);
        wake=add(body,button("唤醒上次配对的电脑",BLUE,Color.TRANSPARENT,v->wake()),44,4);
        wake.setOnLongClickListener(v->{
            prefs.edit().remove("wake").apply(); toast("已清除唤醒记录"); return true;
        });
        add(body,button("不同网络怎么连？",SUB,Color.TRANSPARENT,v->networkHelp()),42,0);
        method(prefs.getBoolean("personalMode",false));
        quality(prefs.getBoolean("qhd",false));
        content(scroll,false);
    }
    private void editHost(){
        EditText input=field("留空使用电脑同步的地址",253,false);
        input.setSaveEnabled(false);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        try{input.setText(PersonalIdentity.overrideHost(prefs));}
        catch(Exception ex){status.setText("保存的地址已失效，请重新保存");}
        LinearLayout panel=stack(false);
        panel.setPadding(dp(22),dp(14),dp(22),dp(8));
        add(panel,label("电脑地址变化时粘贴已绑定电脑生成的 MRH- 地址码。也可填写自家公网 IP 或 DDNS 域名，不填端口。使用热点双向直连时请选择自动地址或地址码。",14,SUB,false),-2,0);
        add(panel,input,48,10);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("直连地址 · UDP 44230")
            .setView(panel).setPositiveButton("保存",null).setNegativeButton("取消",null)
            .setNeutralButton("恢复自动",null).create();
        protect(dialog.getWindow(),panel);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->input.setText(""));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
          String value=input.getText().toString().trim();
          if(value.startsWith("MRH-")){
              try{
                  PersonalIdentity.updateHome(prefs,value);
                  dialog.dismiss();internetMode();status.setText("已核验并更新电脑地址，可生成双向直连码。");
              }catch(Exception ex){input.setError("地址码无效或过期，请从已绑定电脑重新生成。");}
              return;
          }
            if(!DirectPath.valid(value)){input.setError("只填公网地址或域名");return;}
            try{
                PersonalIdentity.overrideHost(prefs,value);
                dialog.dismiss();internetMode();
            }catch(Exception ex){input.setError("保存失败，请重新绑定");}
        });
    }
    private boolean hasDataSim(){
        try{
            android.telephony.TelephonyManager t=getSystemService(android.telephony.TelephonyManager.class);
            if(t==null)return false;
            for(int i=0;i<t.getPhoneCount();i++)
                if(t.getSimState(i)!=android.telephony.TelephonyManager.SIM_STATE_ABSENT)return true;
            return false;
        }catch(RuntimeException unavailable){return true;}
    }
    private void returnCode(){
        if(!internet||!bound()||invitation!=null)return;
        twoWay.setEnabled(false);
        new Thread(()->{
            try{
                String code=ReturnPath.create(prefs,getSystemService(android.net.ConnectivityManager.class));
                runOnUiThread(()->{if(!isFinishing()&&!isDestroyed()&&hasWindowFocus()&&internet&&bound())showReturnCode(code);});
            }catch(DirectPath.Failure e){runOnUiThread(()->{status.setText(e.getMessage());toast(e.getMessage());});}
            catch(Exception e){runOnUiThread(()->status.setText("未能生成双向码，请检查绑定和系统网络。"));}
            finally{runOnUiThread(()->twoWay.setEnabled(true));}
        },"return-address").start();
    }
    private void showReturnCode(String code){
        try{
            refreshInternetHint();
            LinearLayout panel=stack(false);
            panel.setPadding(dp(22),dp(12),dp(22),dp(8));
            add(panel,label("把下方加密码粘贴到已绑定电脑的「互联网 → 双向直连」，开启通道后回到这里点「通过互联网连接」。\n\n可以用自己的微信文件传输助手转发。12 小时内有效，热点或地址改变后需更新。",14,SUB,false),-2,0);
            TextView value=label(code,14,BLUE,false);
            value.setTypeface(Typeface.MONOSPACE);
            add(panel,value,-2,12);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("双向直连码").setView(panel)
                .setPositiveButton("复制加密码",(d,w)->{
                    ClipData clip=ClipData.newPlainText("My Remote",code);
                    if(android.os.Build.VERSION.SDK_INT>=33){
                        android.os.PersistableBundle extras=new android.os.PersistableBundle();
                        extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
                        clip.getDescription().setExtras(extras);
                    }
                    getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);
                    toast("已复制，请仅粘贴到已绑定的电脑");
                }).setNegativeButton("完成",null)
                .setNeutralButton("停用双向",(d,w)->{prefs.edit().remove(ReturnPath.UNTIL).apply();refreshInternetHint();})
                .create();
            protect(dialog.getWindow(),panel);
            dialog.show();
        }catch(RuntimeException e){status.setText("未能显示双向码，请重新进入互联网模式。");}
    }
    private void confirmMobile(){
        if(!internet||!bound()||invitation!=null)return;
        new AlertDialog.Builder(this).setTitle("本次使用移动数据？")
            .setMessage("仅本次为 My Remote 请求移动网络。若系统允许，连接和自填域名的解析将通过运营商网络，不经过 VPN。视频仍加密，可能产生流量费用。\n\n不会关闭 VPN 或影响其他应用。若 VPN 要求所有流量经过它，连接可能失败。断开后恢复跟随系统。")
            .setNegativeButton("取消",null)
            .setPositiveButton("本次使用",(d,w)->connectInternet(true)).show();
    }
    private void connectionHelp(String reason,boolean mobile){
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("检查直连网络")
            .setMessage(reason+"\n\n连接另一部手机的热点时，请保留 Wi-Fi。两端都有 IPv6 但连接超时，可在手机生成「双向直连码」，在电脑上启用双向直连。\n\n使用 VPN 时请检查它是否支持 IPv6 和 UDP。有家庭公网 IPv4 时也可转发 UDP 44230 并填写地址。")
            .setNegativeButton("关闭",null).setNeutralButton("直连地址",(d,w)->editHost());
        if(!mobile&&!hasDataSim())dialog.setPositiveButton("双向直连码",(d,w)->returnCode());
        else if(!mobile)dialog.setPositiveButton("用移动数据",(d,w)->confirmMobile());
        else dialog.setPositiveButton("网络设置",(d,w)->{
            try{startActivity(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS));}
            catch(ActivityNotFoundException|SecurityException unsupported){toast("请在系统设置中检查移动网络和 VPN");}
        });
        dialog.show();
    }
    private void networkHelp(){
        new AlertDialog.Builder(this).setTitle("只用自家网络直连")
            .setMessage("在家设置相同的自定义密码，用「个人密码连接 → 局域网」连一次。手机会加密保存电脑同步的公网地址。\n\n断开后电脑关闭局域网通道，再开启「互联网」直连。点电脑「跨网帮助」查看所选网卡与 UDP 44230 入站设置。\n\n使用 VPN 时，主按钮跟随系统网络。连接其他手机的热点时请保留 Wi-Fi。普通直连超时可尝试双向直连码。家庭地址仍需能从所选网络访问。")
            .setPositiveButton("知道了",null).show();
    }
    private void method(boolean personal){
        personalMode=personal;
        prefs.edit().putBoolean("personalMode",personal).apply();
        TextView selected=personal?personalTab:pairTab, other=personal?pairTab:personalTab;
        selected.setTextColor(BLUE);selected.setBackground(bg(WHITE,9));
        other.setTextColor(0xffd6e7ff);other.setBackgroundColor(Color.TRANSPARENT);
        pcLabel.setVisibility(personal?View.GONE:View.VISIBLE);
        pc.setVisibility(pcLabel.getVisibility());
        connectButton.setText(personal?"用个人密码连接":"连接电脑");
        reset();
        mode(prefs.getBoolean(personal?"useRelay":"relay",false));
        if(personal && prefs.getBoolean("useInternet",false))internetMode();
    }
    private void reset(){
        pc.setText("");
        if(personalMode){
            phone=null;
            boolean known=prefs.contains("pcPin");
            code.setTextSize(21);
            code.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
            code.setText(known?"已记住电脑":"首次连接");
            change.setText("忘记");
            change.setVisibility(known?View.VISIBLE:View.GONE);
            instruction.setText(known?"使用保存的个人密码，退出后仍可连接。":"两端设置相同的密码，首次连接需电脑确认。");
            status.setText("请先在电脑端开启密码通道");
            return;
        }
        code.setTextSize(32);
        code.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
        change.setText("换一组");change.setVisibility(View.VISIBLE);
        instruction.setText("请在电脑端输入这组手机配对码，然后允许连接。");
        phone=Channel.code(); code.setText(phone.substring(0,4)+" "+phone.substring(4));
        pc.setText(""); status.setText("只与受信任的电脑交换配对码");
    }
    private final Runnable tick=this::updateRecovery;
    private void updateRecovery(){
        retry.removeCallbacks(tick);
        if(pending!=null){
            long left=pending.expires-SystemClock.elapsedRealtime();
            if(left>0 && pending.failures<3){
                recovery.setVisibility(View.VISIBLE);
                retry.setText("个人密码重连  ·  "+((left+999)/1000)+" 秒");
                retry.postDelayed(tick,Math.min(1000,left));
                return;
            }
            status.setText("重连已失效，请重新配对");
            discard();
        }
        recovery.setVisibility(View.GONE);
    }
    private final android.net.ConnectivityManager.NetworkCallback networks =
        new android.net.ConnectivityManager.NetworkCallback(){
            @Override public void onCapabilitiesChanged(android.net.Network n,android.net.NetworkCapabilities c){
                runOnUiThread(()->refreshInternetHint());
            }
            @Override public void onLinkPropertiesChanged(android.net.Network n,android.net.LinkProperties p){
                runOnUiThread(()->refreshInternetHint());
            }
            @Override public void onLost(android.net.Network n){runOnUiThread(()->refreshInternetHint());}
        };
    private boolean observing;
    @Override protected void onStart(){
        super.onStart();
        try {
            getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(networks);
            observing=true;
        }catch(RuntimeException unavailable){observing=false;}
    }
    @Override protected void onStop(){
        if(observing){
            getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(networks);
            observing=false;
        }
        super.onStop();
    }
    private void refreshInternetHint(){
        if(!internet || isDestroyed() || !bound())return;
        android.net.ConnectivityManager manager=getSystemService(android.net.ConnectivityManager.class);
        android.net.Network current=manager.getActiveNetwork();
        boolean vpn=DirectPath.vpn(manager,current);
        String network=current==null?"正在等待网络":
            (vpn?"当前使用 VPN":isCellular()?"移动数据":"当前网络")+
            (DirectPath.hasIPv6(manager,current)?" · 检测到 IPv6":" · IPv6 待试连");
        internetInfo.setText(network+"\n"+(vpn?"主按钮跟随 VPN，请确认支持 IPv6 和 UDP。":
            ReturnPath.enabled(prefs)?"双向模式已启用，热点地址改变后需更新双向码。":"用其他手机的热点请保持 Wi-Fi，超时可试双向直连。"));
    }
    @Override protected void onResume(){super.onResume();updateRecovery();refreshInternetHint();}
    @Override protected void onDestroy(){
        retry.removeCallbacks(tick);
        if(passwordDialog!=null)passwordDialog.dismiss();
        if(isFinishing())discard();
        super.onDestroy();
    }
    private void resumePrevious(){
        updateRecovery();
        if(pending==null||invitation!=null)return;
        Invitation next=pending;
        pending=null;
        launch(next);
    }
    private EditText secretField(String hint){
        EditText box=field(hint,129,false);
        box.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                |android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        return box;
    }
    private void password(){
        LinearLayout panel=stack(false);
        panel.setPadding(dp(22),dp(20),dp(22),dp(8));
        String note;
        try {note=PersonalPassword.isFactory(prefs)?"正在使用出厂密码，建议更换。":"已自定义密码。";}
        catch(Exception ex){note="本机密码无法读取，请重新设置。";}
        TextView info=add(panel,label(note+"请在电脑上设置相同的密码，最多 128 个字符，区分大小写和空格。",14,SUB,false),-2,0);
        EditText first=add(panel,secretField("新密码"),48,16);
        EditText second=add(panel,secretField("再次输入"),48,10);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("个人密码").setView(panel)
            .setPositiveButton("保存密码",null).setNegativeButton("取消",null).create();
        passwordDialog=dialog;
        protect(dialog.getWindow(),panel);
        dialog.setOnDismissListener(d->{first.setText("");second.setText("");passwordDialog=null;});
        dialog.show();
        Button save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(v->{
            int n=first.length();
            if(n<1||n>128){info.setText("请输入 1 到 128 个字符");return;}
            if(!TextUtils.equals(first.getText(),second.getText())){info.setText("两次输入不一致，请核对");return;}
            char[] value=new char[n];
            first.getText().getChars(0,n,value,0);
            first.setText("");second.setText("");
            first.setEnabled(false);second.setEnabled(false);
            save.setEnabled(false);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            dialog.setCancelable(false);info.setText("正在加密保存…");
            new Thread(()->{
                boolean ok=false;
                try {PersonalPassword.save(prefs,value);ok=true;}
                catch(Exception ignored){}
                finally {Arrays.fill(value,'\0');}
                boolean saved=ok;
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    dialog.dismiss();
                    status.setText(saved?"密码已保存，请在电脑端设置相同密码":"保存失败，请检查密码和本机存储");
                    toast(status.getText().toString());
                });
            },"save-password").start();
        });
    }
    private void choose(TextView a,TextView b,boolean second,boolean tabs){
        TextView selected=second?b:a,other=second?a:b;
        selected.setTextColor(BLUE); selected.setBackground(bg(tabs?WHITE:MUTED,9));
        other.setTextColor(SUB); other.setBackground(bg(CLOUD,9));
    }
    private void mode(boolean relayMode){
        internet=false;
        internetTab.setBackground(bg(CLOUD,9));internetTab.setTextColor(SUB);
        internetInfo.setVisibility(View.GONE);
        routeActions.setVisibility(View.GONE);
        address.setVisibility(View.VISIBLE);
        connectButton.setText(personalMode?"用个人密码连接":"连接电脑");
        online=relayMode; choose(local,relay,online,true);
        hostLabel.setText(online?"中继地址":"电脑地址");
        address.setHint(online?"域名:端口":"例如 192.168.1.25");
        String key=online?"host":"ip";
        String fallback=prefs.getString(key,"");
        address.setText(personalMode?prefs.getString(online?"personalRelay":"personalIP",fallback):fallback);
        room.setHint(personalMode?"电脑上固定的 16 位 ID":"电脑端的 10 位房间号");
        String pin=prefs.getString("pcPin","");
        room.setText(personalMode&&pin.length()==64?pin.substring(0,16):"");
        room.setVisibility(online?View.VISIBLE:View.GONE);
    }
    private boolean bound(){return prefs.contains("route")&&prefs.contains("pcPin");}
    private void internetMode(){
        if(!personalMode){method(true);if(internet)return;}
        internet=true; online=false;
        for(TextView item:new TextView[]{local,relay}){
            item.setTextColor(SUB); item.setBackground(bg(CLOUD,9));
        }
        internetTab.setTextColor(BLUE);internetTab.setBackground(bg(WHITE,9));
        address.setVisibility(View.GONE);room.setVisibility(View.GONE);
        boolean manual=prefs.contains("directHost");
        hostLabel.setText(bound()?(manual?"已绑定电脑  ·  手动地址":"已绑定电脑  ·  自动选路"):"首次使用，请先绑定电脑");
        routeActions.setVisibility(bound()?View.VISIBLE:View.GONE);
        directHost.setText(manual?"直连地址 · 已指定":"直连地址 · 自动");
        internetInfo.setVisibility(View.VISIBLE);
        internetInfo.setText(bound()?"手机直接连接家中电脑，无服务器、无中继。请确认电脑显示「等待直连」。"
            :"两端设置相同的自定义密码，在家用新版局域网个人密码连接一次。");
        refreshInternetHint();
        status.setText(bound()?"无服务器、无中继 · 可使用其他手机的热点":"出厂密码无法用于互联网连接");
        connectButton.setText(bound()?"通过互联网连接":"转到局域网绑定");
    }
    private void quality(boolean highRes){ qhd=highRes; choose(small,high,qhd,false); }
    private void connectInternet(boolean mobile){
        if(invitation!=null||!internet||!bound())return;
        Invitation next=new Invitation("","",qhd,null,null);
        next.personal=true;next.internet=true;next.cellular=mobile;
        discard();launch(next);
    }
    private void connect(){
        if(invitation!=null)return;
        if(internet){
            if(!bound()){mode(false);status.setText("请先修改两端密码，填写电脑局域网地址并连接");return;}
            connectInternet(false);return;
        }
        String host=address.getText().toString().trim();
        if(host.isEmpty()){address.setError("请填写地址");return;}
        if(!online&&isCellular()&&host.matches("(10\\.|192\\.168\\.|172\\.(1[6-9]|2[0-9]|3[01])\\.).*")){
            new AlertDialog.Builder(this).setTitle("当前使用移动网络")
                .setMessage("这个局域网地址通常只能在家里使用。"+(bound()?"请确认电脑已开启互联网通道。":"首次使用需要在家里用个人密码绑定。"))
                .setNegativeButton("取消",null).setPositiveButton("转到互联网",(d,w)->internetMode())
                .setNeutralButton("仍尝试直连",(d,w)->proceed(host)).show();
            return;
        }
        proceed(host);
    }
    private boolean isCellular(){
        android.net.ConnectivityManager manager=getSystemService(android.net.ConnectivityManager.class);
        android.net.NetworkCapabilities caps=manager.getNetworkCapabilities(manager.getActiveNetwork());
        return caps!=null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
            && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
    }
    private void proceed(String host){
        String id=online?room.getText().toString().trim().toUpperCase(Locale.ROOT):"";
        String digits=pc.getText().toString();
        if(personalMode){
            id=id.replace(" ","").replace("-","");
            if(online&&!id.matches("[0-9A-F]{16}")){room.setError("请填写 16 位固定电脑 ID");return;}
            Invitation next=new Invitation(host,id,qhd,null,null);
            next.personal=true;
            discard();
            launch(next);
            return;
        }
        if(online&&!id.matches("[0-9A-F]{10}")){room.setError("请核对电脑端房间号");return;}
        if(!digits.matches("[0-9]{8}")){pc.setError("需要 8 位数字");return;}
        prefs.edit().putBoolean("relay",online).putBoolean("qhd",qhd).putString(online?"host":"ip",host).apply();
        discard();
        launch(new Invitation(host,id,qhd,digits,phone));
    }
    private void launch(Invitation next){
        invitation=next;
        updateRecovery();
        pc.setText("");
        phone=null;
        code.setText("•••• ••••");
        startActivityForResult(new Intent(this,RemoteActivity.class),1);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        Invitation unused=consumeInvitation();
        if(unused!=null)unused.clear();
        reset();
        if(!personalMode)room.setText("");
        status.setText(data==null?"已断开，配对码已更新":data.getStringExtra("reason"));
        if(internet&&bound()&&data!=null&&data.getBooleanExtra("networkHelp",false))
            connectionHelp(data.getStringExtra("reason"),data.getBooleanExtra("cellular",false));
        updateRecovery();
    }
    private void wake(){
        wake.setEnabled(false); status.setText("正在请求唤醒…");
        new Thread(()->{
            String result;
            try { result=Wake.send(this); }
            catch(Exception e){result="发送失败，请检查网络、唤醒桥或重新配对";}
            String text=result;
            runOnUiThread(()->{wake.setEnabled(true);status.setText(text);});
        },"wake").start();
    }
}
