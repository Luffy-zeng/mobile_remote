package cn.myremote;

import android.content.*;
import android.app.AlertDialog;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.Arrays;

public final class MainActivity extends Ui {
    // Only the foreground pairing screen can hand off a new, single-use invitation.
    static final class Invitation {
        final boolean qhd;
        volatile boolean internet;
        Invitation(boolean high,boolean online){qhd=high;internet=online;}
    }
    private static Invitation invitation;
    static Invitation consumeInvitation(){
        Invitation next=invitation;invitation=null;return next;
    }
    private TextView title,instruction,change,local,internetTab,small,high,status,wake;
    private AlertDialog passwordDialog;
    private boolean internet,qhd;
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
        LinearLayout banner=add(body,stack(false),-2,22);
        GradientDrawable hero=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff193a7d,0xff275fdc});
        hero.setCornerRadius(dp(20));banner.setBackground(hero);
        banner.setPadding(dp(20),dp(19),dp(20),dp(21));
        add(banner,label("我的电脑",13,0xffd3e3ff,false),-2,0);
        LinearLayout row=add(banner,stack(true),42,6);
        title=label("",22,WHITE,true);
        cell(row,title,-1,1);
        change=button("忘记",WHITE,0x36ffffff,v->new AlertDialog.Builder(this).setTitle("忘记电脑？")
            .setMessage("将清除电脑身份和地址。撤销手机权限请在电脑端点「解除授权」。")
            .setNegativeButton("取消",null).setPositiveButton("忘记",(d,i)->{
                PersonalIdentity.forget(prefs);mode(false);status.setText("已忘记电脑");
            }).show());
        row.addView(change,dp(68),dp(34));
        instruction=add(banner,label("",13,0xffe4eeff,false),-2,8);
        instruction.setLineSpacing(dp(5),1);
        LinearLayout card=add(body,stack(false),-2,15);
        card.setPadding(dp(17),dp(17),dp(17),dp(18)); card.setBackground(bg(WHITE,20));
        LinearLayout tabs=add(card,stack(true),44,0);
        tabs.setBackground(bg(CLOUD,12)); tabs.setPadding(dp(4),dp(4),dp(4),dp(4));
        local=button("局域网",INK,CLOUD,v->mode(false));
        internetTab=button("互联网",INK,CLOUD,v->mode(true));
        cell(tabs,local,-1,1);cell(tabs,internetTab,-1,1);
        LinearLayout res=add(card,stack(true),38,15);
        cell(res,label("画质",14,INK,true),-1,0.7f);
        small=button("1080p",INK,CLOUD,v->quality(false));
        high=button("2K",INK,CLOUD,v->quality(true));
        cell(res,small,-1,1); res.addView(new View(this),dp(8),1); cell(res,high,-1,1);
        add(card,button("连接电脑",WHITE,BLUE,v->connect()),50,17);
        status=add(body,label("",13,SUB,false),-2,14);
        status.setGravity(Gravity.CENTER);
        wake=add(body,button("唤醒局域网电脑",BLUE,Color.TRANSPARENT,v->wake()),44,4);
        quality(prefs.getBoolean("qhd",false));
        mode(bound() && !prefs.getBoolean("lanOnly",false));
        content(scroll,false);
    }
    private boolean bound(){return prefs.contains("pcPin")&&prefs.contains("route");}
    private void mode(boolean online){
        internet=online && bound();
        if(online&&!bound())status.setText("先在同一局域网连接一次，并在电脑上授权");
        title.setText(bound()?"已授权此手机":"首次连接");
        instruction.setText(!bound()?"两端设置相同的个人密码，在同一局域网连接。请在电脑上核对并确认授权。":internet?
            "自动优先使用局域网。跨网时公共服务只交换加密地址，可见出口 IP 和访问时间。画面和操作始终直连。":
            "仅在当前局域网内查找已授权电脑，不访问公共发现服务。");
        choose(local,internetTab,internet,true);
        change.setVisibility(prefs.contains("pcPin")?View.VISIBLE:View.GONE);
        wake.setVisibility(!internet&&prefs.contains("wake")?View.VISIBLE:View.GONE);
    }
    private void quality(boolean highRes){qhd=highRes;choose(small,high,qhd,false);}
    private void connect(){
        try{if(PersonalPassword.isFactory(prefs)){password();return;}}
        catch(Exception invalid){password();return;}
        if(bound())prefs.edit().putBoolean("lanOnly",!internet).apply();
        invitation=new Invitation(qhd,internet);
        startActivityForResult(new Intent(this,RemoteActivity.class),1);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        invitation=null;
        mode(bound()&&!prefs.getBoolean("lanOnly",false));
        status.setText(data==null?"已断开":data.getStringExtra("reason"));
    }
    @Override protected void onStop(){
        super.onStop();
        if(passwordDialog!=null)passwordDialog.dismiss();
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
        try {note=PersonalPassword.isFactory(prefs)?"出厂密码不能连接，请先更换。":"已自定义密码。";}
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
    private void wake(){
        wake.setEnabled(false); status.setText("正在请求唤醒…");
        new Thread(()->{
            String result;
            try { result=Wake.send(this); }
            catch(Exception e){result="发送失败，请检查局域网连接";}
            String text=result;
            runOnUiThread(()->{wake.setEnabled(true);status.setText(text);});
        },"wake").start();
    }
}
