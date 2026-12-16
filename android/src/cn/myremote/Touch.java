package cn.myremote;

import android.view.*;

final class Touch implements View.OnTouchListener {
    interface Target { void move(int x,int y); void click(int kind); void edge(); default void updateFit(){} }
    private final View view, image;
    private final Target target;
    private final int height,slop,edge;
    private float zoom=1,panX,panY,fit=1,downX,downY,lastX,lastY,distance,cx,cy,resX,resY;
    private boolean moved,multi,edgeStart,sent,aborted,fill=true;
    private long start;
    private final Runnable hold;

    Touch(View view,View image,int height,Target target) {
        this.view=view; this.image=image; this.height=height; this.target=target;
        slop=ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        edge=Math.round(view.getResources().getDisplayMetrics().density*25);
        hold=()->{if(!moved&&!multi&&!sent&&!aborted){sent=true;target.click(12);}};
        view.setOnTouchListener(this);
        view.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(fill&&(r-l!=or-ol||b-t!=ob-ot))panX=panY=0;
            transform();
        });
    }
    void reset(){setFill(true);}
    void setFill(boolean cover){fill=cover; zoom=1;panX=panY=0;transform();}
    boolean filling(){return fill;}
    private static float bound(float v,float max){ return Math.max(-max,Math.min(max,v)); }
    private void transform(){
        float w=view.getWidth(),h=view.getHeight();
        if(w==0||h==0) return;
        if(android.os.Build.VERSION.SDK_INT>=29){
            int middle=(int)h/2,zone=4*edge;
            view.setSystemGestureExclusionRects(java.util.Arrays.asList(
                new android.graphics.Rect(0,middle-zone,edge,middle+zone),
                new android.graphics.Rect((int)w-edge,middle-zone,(int)w,middle+zone)));
        }
        float sx=w/(height*16/9),sy=h/height;
        fit=Math.min(sx,sy);
        if(fill)zoom=Math.max(sx,sy)/fit;
        float dw=height*16/9*fit*zoom,dh=height*fit*zoom;
        panX=bound(panX,Math.max(0,(dw-w)/2));
        panY=bound(panY,Math.max(0,(dh-h)/2));
        image.setScaleX(dw/w);image.setScaleY(dh/h);
        image.setTranslationX(panX);image.setTranslationY(panY);
    }
    private float span(MotionEvent e){
        return (float)Math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1));
    }
    private void pinch(MotionEvent e){
        float x=(e.getX(0)+e.getX(1))/2,y=(e.getY(0)+e.getY(1))/2,d=span(e);
        if(!moved && Math.abs(d-distance)<slop && Math.hypot(x-cx,y-cy)<slop) return;
        moved=true;
        float previous=zoom;
        if(fill&&Math.abs(d-distance)>.5f){fill=false;target.updateFit();}
        zoom=Math.max(1,Math.min(Math.max(5,previous),zoom*d/Math.max(1,distance)));
        panX+=x-cx+(cx-view.getWidth()/2f-panX)*(1-zoom/previous);
        panY+=y-cy+(cy-view.getHeight()/2f-panY)*(1-zoom/previous);
        distance=d; cx=x; cy=y; transform();
    }
    @Override public boolean onTouch(View v, MotionEvent e) {
        float x=e.getX(), y=e.getY();
        switch(e.getActionMasked()){
        case MotionEvent.ACTION_DOWN:
            start=e.getEventTime(); moved=multi=sent=aborted=false;
            lastX=downX=x;lastY=downY=y;resX=resY=0;
            edgeStart=x<edge||x>v.getWidth()-edge;
            v.postDelayed(hold,ViewConfiguration.getLongPressTimeout());break;
        case MotionEvent.ACTION_POINTER_DOWN:
            v.removeCallbacks(hold);
            if(e.getPointerCount()!=2||multi){aborted=true;break;}
            multi=true; distance=span(e);
            cx=(x+e.getX(1))/2;cy=(y+e.getY(1))/2;break;
        case MotionEvent.ACTION_MOVE:
            if(aborted||sent)break;
            if(multi){ if(e.getPointerCount()==2)pinch(e);break; }
            if(!moved && Math.hypot(x-downX,y-downY)<slop)break;
            moved=true;v.removeCallbacks(hold);
            if(edgeStart && Math.abs(x-downX)>Math.abs(y-downY)){
                if(Math.abs(x-downX)>edge*1.5){sent=true;target.edge();}
                break;
            }
            edgeStart=false;
            float gain=1/Math.max(.25f,fit*zoom);
            resX+=(x-lastX)*gain;resY+=(y-lastY)*gain;
            int dx=Math.round(resX),dy=Math.round(resY);resX-=dx;resY-=dy;
            lastX=x; lastY=y;
            if(dx!=0||dy!=0)target.move(dx,dy);
            break;
        case MotionEvent.ACTION_UP:
            v.removeCallbacks(hold);
            if(!aborted&&!sent&&!moved)
                target.click(multi||e.getEventTime()-start>=ViewConfiguration.getLongPressTimeout()?12:11);
            break;
        case MotionEvent.ACTION_CANCEL: aborted=true;v.removeCallbacks(hold);break;
        }
        return true;
    }
}
