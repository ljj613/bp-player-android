package com.yamada.embypocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.LinearLayout;

/** A single translucent selector drawn behind the glyphs; no second backdrop capture. */
class NavBubbleStrip extends LinearLayout {
    interface Ink {void draw(Canvas canvas);}
    interface Selection {
        View selected();
        boolean canDrag();
        void preview(View target);
        void commit(View target);
    }
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline=new Path(), railMask=new Path(), resting=new Path();
    private final Outline railOutline=new Outline();
    private final Rect railBounds=new Rect();
    private NavBubbleOptics optics;
    private WallpaperView wallpaper;
    private boolean opticsFailed;
    private boolean fitSelectionToEnds;
    private final NavBubbleStrip.Ink drawInk=this::drawUnwarpedChildren;
    private View previousSelection;
    private float trail, slideDirection, dragOffset, shaderHeight=-1;
    private int shaderAccent;
    private LinearGradient fill, rim;
    private boolean committing;
    private final int slop;
    private boolean moved;
    private long moveTime;
    private Selection selection;
    private View down, hover;
    private boolean dragging, consumeUntilUp;
    private int pointer=-1;
    private float x0,y0,center=Float.NaN,lift;
    private ValueAnimator motion;
    private final Runnable relax=new Runnable(){
        public void run(){
            if(!dragging||trail<=.5f)return;
            if(android.os.SystemClock.uptimeMillis()-moveTime>45){trail*=.93f;invalidate();}
            postOnAnimation(this);
        }
    };

    NavBubbleStrip(Context context){
        super(context);slop=ViewConfiguration.get(context).getScaledTouchSlop();
        setClipChildren(false);setClipToPadding(false);
    }
    void bind(Selection value){selection=value;invalidate();}
    void setFitSelectionToEnds(boolean fit){fitSelectionToEnds=fit;invalidate();}
    void selectionChanged(){
        View next=selection==null?null:selection.selected(), old=previousSelection;
        previousSelection=next;
        if(dragging||committing)return;
        if(next==null||!selection.canDrag()){settle(false);return;}
        if(next==old)return;
        if(old==null||old.getWidth()==0||next.getWidth()==0){settle(false);return;}
        if(Float.isNaN(center))center=mid(old);
        settle(true);
    }
    private View targetAt(float px){
        View best=null;float distance=Float.MAX_VALUE;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);
            if(child.getVisibility()!=VISIBLE||!child.isEnabled()||!child.isClickable()||child.getWidth()==0)continue;
            float d=Math.abs(px-mid(child));if(d<distance){distance=d;best=child;}
        }
        return best;
    }
    private static float mid(View v){return v.getX()+v.getWidth()*.5f;}
    private boolean beginDrag(View hit,long time){
        if(hit==null||selection==null||!selection.canDrag())return false;
        if(motion!=null){motion.cancel();motion=null;}
        View old=selection.selected();
        if(Float.isNaN(center))center=old!=null&&old.getWidth()>0?mid(old):mid(hit);
        dragging=true;down=hover=hit;lift=1;
        moved=false;moveTime=time;dragOffset=hit==old?center-x0:0;
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        selection.preview(hover);invalidate();return true;
    }
    private float tailLimit(View target){return Math.min(Ui.dp(getContext(),168),target.getWidth()*1.95f);}
    private void move(float px,long time){
        View next=targetAt(px);if(next==null)return;
        float nextCenter=clampCenter(px+dragOffset,next), delta=nextCenter-center;
        if(Math.abs(delta)>.25f){
            float speed=delta/Math.max(8,Math.min(80,time-moveTime));
            float signed=trail*slideDirection*.73f+delta*.92f+speed*53f;
            slideDirection=Math.signum(signed);trail=Math.min(Math.abs(signed),tailLimit(next));
            moveTime=time;removeCallbacks(relax);postOnAnimation(relax);
        }
        center=nextCenter;
        if(next!=hover){hover=next;selection.preview(next);}invalidate();
    }
    private void finish(boolean commit){
        removeCallbacks(relax);View target=hover;boolean was=dragging;
        float from=center, enlarged=lift;
        dragging=false;hover=null;down=null;pointer=-1;
        if(was&&getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
        if(was&&selection!=null){
            selection.preview(null);
            committing=true;
            try{if(commit&&target!=null&&selection.canDrag()){
                if(moved)selection.commit(target);else target.performClick();
            }}
            finally{committing=false;}
        }
        if(was){center=from;lift=enlarged;settle(true);}
    }
    private float clampCenter(float position,View target){
        float half=Math.min(getWidth()*.5f,target.getWidth()*.43f);
        return Math.max(half,Math.min(getWidth()-half,position));
    }
    private void settle(boolean animate){
        if(motion!=null){motion.cancel();motion=null;}
        View target=selection==null?null:selection.selected();
        if(!animate||target==null||target.getWidth()==0||!NavIconMotion.enabled(Theme.get().style)||!isAttachedToWindow()){
            center=Float.NaN;lift=trail=slideDirection=0;invalidate();return;
        }
        float end=mid(target), start=Float.isNaN(center)?end:center, amount=lift, existingTrail=trail;
        float distance=end-start;
        float direction=Math.abs(distance)>1?Math.signum(distance):slideDirection;
        float carried=direction==slideDirection?existingTrail:0;
        float peak=Math.min(Math.abs(distance)*.85f,tailLimit(target));
        motion=ValueAnimator.ofFloat(0,1);motion.setDuration(NavIconMotion.duration(480,Theme.get().style));
        motion.addUpdateListener(a->{
            float t=a.getAnimatedFraction();
            float travel=Math.min(1,t/.72f);
            float f=1f+(travel-1f)*(travel-1f)*(2.02f*(travel-1f)+1.02f);
            slideDirection=direction;
            float wave=(float)Math.sin(Math.PI*t);
            float tailIn=Math.min(1f,t/.25f), tailOut=1f-Math.max(0f,(t-.25f)/.75f);
            trail=Math.min(tailLimit(target),carried*tailOut+peak*tailIn*tailOut);
            center=t>=1?Float.NaN:clampCenter(start+distance*f,target);
            lift=t>=1?0:amount*(1-t)*(1-t)+.20f*wave;
            if(t>=1)trail=0;
            invalidate();
        });
        motion.setInterpolator(new android.view.animation.LinearInterpolator());motion.start();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            finish(false);consumeUntilUp=false;
            x0=event.getX();y0=event.getY();pointer=event.getPointerId(0);
            View hit=targetAt(x0);
            if(hit!=null&&x0>=hit.getX()&&x0<hit.getX()+hit.getWidth()&&beginDrag(hit,event.getEventTime()))return true;
        }
        if(consumeUntilUp){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)consumeUntilUp=false;
            return true;
        }
        if(!dragging)return super.dispatchTouchEvent(event);
        if(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_CANCEL){
            finish(false);consumeUntilUp=action==MotionEvent.ACTION_POINTER_DOWN;return true;
        }
        int i=event.findPointerIndex(pointer);
        if(i<0||!selection.canDrag()){finish(false);consumeUntilUp=action!=MotionEvent.ACTION_UP;return true;}
        if(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP){
            float x=event.getX(i), y=event.getY(i);
            moved|=Math.abs(x-x0)>slop;
            if(moved){
                if(action==MotionEvent.ACTION_MOVE)for(int sample=0;sample<event.getHistorySize();sample++)
                    move(event.getHistoricalX(i,sample),event.getHistoricalEventTime(sample));
                move(x,event.getEventTime());
            }
            if(action==MotionEvent.ACTION_UP){float margin=Ui.dp(getContext(),36);finish(y>=-margin&&y<=getHeight()+margin&&x>=-margin&&x<=getWidth()+margin);}
        }
        return true;
    }
    @Override protected void onDetachedFromWindow(){
        finish(false);settle(false);optics=null;wallpaper=null;super.onDetachedFromWindow();
    }
    private void drawUnwarpedChildren(Canvas canvas){super.dispatchDraw(canvas);}
    private void fitToRail(View active,float dp){
        railBounds.set(0,0,getWidth(),getHeight());
        float radius=railBounds.height()*.5f;
        if(getParent() instanceof Glass.Panel){
            View panel=(View)getParent();
            panel.getOutlineProvider().getOutline(panel,railOutline);
            if(railOutline.getRect(railBounds)){
                railBounds.offset(-getLeft(),-getTop());radius=railOutline.getRadius();
            }
        }
        float inset=1.6f*dp,edge=2.5f*dp;
        float top=railBounds.top+inset,bottom=railBounds.bottom-inset;
        float left=Math.max(railBounds.left+inset,active.getX()+edge);
        float right=Math.min(railBounds.right-inset,active.getX()+active.getWidth()-edge);
        // End segments follow the rail's inner arc instead of leaving a second crescent.
        // Use physical bounds so the same geometry also works in RTL layouts.
        if(fitSelectionToEnds){
            if(active.getLeft()<=getPaddingLeft())left=railBounds.left+inset;
            if(active.getRight()>=getWidth()-getPaddingRight())right=railBounds.right-inset;
        }
        resting.reset();railMask.reset();
        float rr=Math.max(0,radius-inset);
        if(right>left&&bottom>top){
            float r=Math.min(rr,Math.min((right-left)*.5f,(bottom-top)*.5f));
            resting.addRoundRect(left,top,right,bottom,r,r,Path.Direction.CW);
            railMask.addRoundRect(railBounds.left+inset,top,railBounds.right-inset,bottom,rr,rr,Path.Direction.CW);
            resting.op(railMask,Path.Op.INTERSECT);
        }
    }
    // Full round head, narrowing asymmetrically to a thin meniscus in the wake.
    private void buildOutline(float px,float half,float h,float length,float sign){
        outline.reset();float cy=getHeight()*.5f, tip=-half-length;
        float neck=-half*.48f, k=.55228475f;
        outline.moveTo(px,cy-h);
        outline.cubicTo(px+sign*half*k,cy-h,px+sign*half,cy-h*k,px+sign*half,cy);
        outline.cubicTo(px+sign*half,cy+h*k,px+sign*half*k,cy+h,px,cy+h);
        if(length<=.5f){
            outline.cubicTo(px-sign*half*k,cy+h,px-sign*half,cy+h*k,px-sign*half,cy);
            outline.cubicTo(px-sign*half,cy-h*k,px-sign*half*k,cy-h,px,cy-h);
        }else{
            float taper=Math.min(1f,length/(half*.65f));
            float fine=h*(.48f-.41f*taper);
            outline.cubicTo(px+sign*neck,cy+h,px+sign*(tip+length*.34f),cy+fine,px+sign*tip,cy);
            outline.cubicTo(px+sign*(tip+length*.21f),cy-fine*.65f,px+sign*neck,cy-h,px,cy-h);
        }
        outline.close();
    }
    @Override protected void dispatchDraw(Canvas canvas){
        View active=dragging?hover:selection==null?null:selection.selected();
        if(active!=null&&active.getVisibility()==VISIBLE&&active.getWidth()>0&&getHeight()>0){
            float dp=getResources().getDisplayMetrics().density;
            float px=Float.isNaN(center)?mid(active):center;
            float half=Math.min(Math.max(getHeight()*.48f,active.getWidth()*.38f)+5*dp*lift,getWidth()*.47f);
            px=Math.max(half,Math.min(getWidth()-half,px));
            float sign=slideDirection<0?-1:1;
            float room=sign>0?px-half:getWidth()-px-half;
            float length=Math.max(0,Math.min(trail,room+1.5f*dp*lift));
            float h=Math.max(1,getHeight()*.5f+(-1.6f+3.6f*lift)*dp);
            fitToRail(active,dp);
            if(Float.isNaN(center)&&lift==0&&trail==0)outline.set(resting);
            else buildOutline(px,half,h,length,sign);
            float bend=dp*(2.8f+2.2f*lift+Math.min(1f,trail/(60*dp))*1.8f);
            boolean optical=android.os.Build.VERSION.SDK_INT>=33&&canvas.isHardwareAccelerated()
                    &&!opticsFailed&&Theme.get().glass&&Theme.get().glassRefract&&!GlassHw.isRecordingAny();
            if(optical){
                try{
                    if(optics==null)optics=new NavBubbleOptics();
                    // Parent already composited the real scene. Do not replace it with wallpaper.
                }catch(RuntimeException|LinkageError failure){opticsFailed=true;optical=false;optics=null;}
            }
            if(shaderHeight!=getHeight()||shaderAccent!=Ui.ACCENT){
                shaderHeight=getHeight();shaderAccent=Ui.ACCENT;
                rim=new LinearGradient(0,0,0,getHeight(),new int[]{Ui.alpha(Color.WHITE,.68f),Ui.alpha(Color.WHITE,.24f),Ui.alpha(Color.WHITE,.48f)},null,Shader.TileMode.CLAMP);
            }
            if(!Theme.get().glass){
                ink.setStyle(Paint.Style.FILL);
                ink.setShader(null);
                ink.setColor(Ui.alpha(Ui.ACCENT, Theme.get().day ? 0.16f : 0.22f));
                canvas.drawPath(outline,ink);
            }else{
                ink.setStyle(Paint.Style.STROKE);ink.setStrokeWidth(.7f*dp);ink.setShader(rim);canvas.drawPath(outline,ink);ink.setShader(null);
            }
            if(optical){
                try{optics.drawInk(canvas,this,outline,px,getHeight()*.5f,half,h,bend,dp,drawInk);return;}
                catch(RuntimeException|LinkageError failure){opticsFailed=true;optics=null;}
            }
        }
        drawUnwarpedChildren(canvas);
    }
}
