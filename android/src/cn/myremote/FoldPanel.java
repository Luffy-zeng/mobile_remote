package cn.myremote;

import android.view.*;
import android.widget.*;

// Float over the decoder surface. Reserve the edge gesture locally before
// dispatch so a reveal or dismissal cannot click or drag the remote desktop.
final class FoldPanel extends FrameLayout {
    private final Ui owner;
    private final int side;
    private final View body,handle;
    private final Runnable closing;
    private final Runnable folding=()->setOpen(false);
    private boolean open,held,tracking,drag;
    private float x0,y0;
    private int edge;
    FoldPanel(Ui owner,boolean upper,View body,Runnable closing){
        super(owner);
        this.owner=owner;this.body=body;this.closing=closing;
        side=upper?-1:1;
        edge=owner.dp(36);
        int gravity=upper?Gravity.TOP:Gravity.BOTTOM;
        addView(body,new LayoutParams(-1,-2,gravity));
        body.setVisibility(INVISIBLE);
        handle=new View(owner);
        handle.setBackground(owner.bg(0x99dae4f9,2));
        handle.setContentDescription(upper?"展开连接状态和断开按钮":"展开键盘和控制工具");
        handle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        handle.setOnClickListener(v->setOpen(true));
        LayoutParams p=new LayoutParams(owner.dp(38),owner.dp(3),gravity|Gravity.CENTER_HORIZONTAL);
        if(upper)p.topMargin=owner.dp(12);else p.bottomMargin=owner.dp(12);
        addView(handle,p);
        setMinimumHeight(edge);
    }
    boolean opened(){return open;}
    void hold(boolean on){held=on;arm();}
    void arm(){
        removeCallbacks(folding);
        if(open&&!held)postDelayed(folding,5500);
    }
    void setOpen(boolean show){
        removeCallbacks(folding);
        if(open==show){arm();return;}
        open=show;
        if(!show&&closing!=null)closing.run();
        body.animate().cancel();handle.animate().cancel();
        float offset=side*Math.max(getHeight(),body.getHeight());
        if(show){
            handle.setVisibility(INVISIBLE);
            if(body.getVisibility()!=VISIBLE)body.setTranslationY(offset);
            body.setVisibility(VISIBLE);
            body.animate().translationY(0).setDuration(170).start();
        }else{
            body.animate().translationY(offset).setDuration(150).withEndAction(()->{
                if(!open)body.setVisibility(INVISIBLE);
            }).start();
            handle.setVisibility(VISIBLE);handle.setAlpha(1);
            handle.animate().alpha(.34f).setStartDelay(1900).setDuration(400).start();
        }
        arm();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int a=e.getActionMasked();
        if(a==MotionEvent.ACTION_DOWN){
            float inset=side<0?e.getY():getHeight()-e.getY();
            if(!open&&inset>edge)return false;
            removeCallbacks(folding);
            x0=e.getX();y0=e.getY();tracking=open;drag=false;
        }
        if(a==MotionEvent.ACTION_CANCEL||e.getPointerCount()>1){
            if(tracking)cancelChild(e);
            tracking=false;drag=true;arm();return true;
        }
        float dx=e.getX()-x0,dy=(e.getY()-y0)*side;
        if(!drag&&(a==MotionEvent.ACTION_MOVE||a==MotionEvent.ACTION_UP)
                &&Math.abs(dy)>owner.dp(17)&&Math.abs(dy)>Math.abs(dx)){
            if(tracking)cancelChild(e);
            tracking=false;drag=true;setOpen(dy<0);
        }
        if(tracking)super.dispatchTouchEvent(e);
        if(a==MotionEvent.ACTION_UP){
            if(!drag&&!tracking&&Math.hypot(dx,dy)<owner.dp(10))handle.performClick();
            arm();
        }
        return true;
    }
    private void cancelChild(MotionEvent src){
        MotionEvent cancel=MotionEvent.obtain(src);
        cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
    }
    @Override protected void onDetachedFromWindow(){removeCallbacks(folding);super.onDetachedFromWindow();}
}
