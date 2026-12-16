package cn.myremote;

import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.text.*;
import android.view.*;
import android.widget.*;

class Ui extends Activity {
    static final int INK=0xff142947, SUB=0xff607493, BLUE=0xff2357d9, CLOUD=0xfff3f6fc, WHITE=Color.WHITE;
    int dp(float n) { return Math.round(getResources().getDisplayMetrics().density*n); }

    void protect(Window window,View v) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(Build.VERSION.SDK_INT>=31) window.setHideOverlayWindows(true);
        v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(Build.VERSION.SDK_INT>=29)
            v.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
    }
    void content(View v, boolean dark) {
        protect(getWindow(),v);
        int flags = dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (!dark && Build.VERSION.SDK_INT >= 27) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        getWindow().setStatusBarColor(dark?Color.BLACK:CLOUD);
        getWindow().setNavigationBarColor(dark?Color.BLACK:CLOUD);
        if (Build.VERSION.SDK_INT >= 35) {
            v.setOnApplyWindowInsetsListener((view, win)->{
                Insets i=win.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime()|WindowInsets.Type.displayCutout());
                view.setPadding(i.left,i.top,i.right,i.bottom); return WindowInsets.CONSUMED;
            });
        }
        setContentView(v);
    }
    LinearLayout stack(boolean row) {
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(row?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        l.setGravity(row?Gravity.CENTER_VERTICAL:Gravity.START);
        return l;
    }
    <T extends View> T add(LinearLayout l,T v,int h,int top) {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,h>0?dp(h):h);
        p.topMargin=dp(top); l.addView(v,p); return v;
    }
    void cell(LinearLayout l,View v,int h,float weight) {
        l.addView(v,new LinearLayout.LayoutParams(0,h>0?dp(h):h,weight));
    }
    GradientDrawable bg(int color,int radius) {
        GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }
    TextView label(String s,int size,int color,boolean bold) {
        TextView v=new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        v.setGravity(Gravity.CENTER_VERTICAL); v.setIncludeFontPadding(false); return v;
    }
    TextView button(String text,int fg,int background,View.OnClickListener click) {
        TextView v=label(text,14,fg,true); v.setGravity(Gravity.CENTER);
        v.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x2296baff),bg(background,10),null));
        v.setOnClickListener(click); v.setFocusable(true); return v;
    }
    EditText field(String hint,int limit,boolean digits) {
        EditText v=new EditText(this);
        v.setHint(hint); v.setHintTextColor(0xff8795ab); v.setSingleLine(true);
        v.setInputType(digits?InputType.TYPE_CLASS_NUMBER:InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        v.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        v.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        v.setTextSize(16); v.setTextColor(INK); v.setPadding(dp(13),0,dp(13),0);
        v.setBackground(bg(CLOUD,10)); v.setSaveEnabled(false); return v;
    }
    void toast(String msg){ Toast.makeText(this,msg,Toast.LENGTH_LONG).show(); }
}
