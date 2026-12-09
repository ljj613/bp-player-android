package com.yamada.embypocket;

import android.content.Context;
import android.view.*;
import android.widget.*;
import java.util.*;

/** One optical strip, four transparent segments. */
final class EntryPills {
    interface Tap { void onEntry(int index); }
    static final String[] NAMES={"观看","收藏","日历","追更"};
    static final String[] HINTS={"所有服务器的观看进度","本地与Trakt收藏","每月播出日历","本地追更与Trakt待看"};
    final LinearLayout row;
    final Glass.Panel surface;
    final LinearLayout segments;
    private final List<TextView> labels=new ArrayList<>();
    private int selected;
    EntryPills(Context c,Tap tap) {
        row=new LinearLayout(c);row.setClipChildren(false);row.setClipToPadding(false);
        surface=WatchViews.panel(c);surface.setSurfaceRadius(100);surface.setClipChildren(false);surface.setClearDensity(.27f);
        segments=new NavBubbleStrip(c);segments.setOrientation(LinearLayout.HORIZONTAL);
        ((NavBubbleStrip)segments).setFitSelectionToEnds(true);
        segments.setPadding(Ui.dp(c,4),Ui.dp(c,4),Ui.dp(c,4),Ui.dp(c,4));
        surface.addView(segments,new FrameLayout.LayoutParams(-1,-1));
        row.addView(surface,new LinearLayout.LayoutParams(-1,Ui.dp(c,52)));
        UiStyle.protect(row);
        for(int i=0;i<NAMES.length;i++){
            final int index=i;
            TextView t=WatchViews.text(c,NAMES[i],14,Ui.TEXT_DIM);
            t.setGravity(Gravity.CENTER);t.setSingleLine(true);t.setFocusable(true);
            t.setOnClickListener(v->{setSelected(index);if(tap!=null)tap.onEntry(index);});
            segments.addView(t,new LinearLayout.LayoutParams(0,-1,1));labels.add(t);
        }
        ((NavBubbleStrip)segments).bind(new NavBubbleStrip.Selection(){
            public View selected(){return labels.get(selected);}
            public boolean canDrag(){return segments.isShown();}
            public void preview(View target){paint(target==null?selected:labels.indexOf(target));}
            public void commit(View target){int i=labels.indexOf(target);if(i>=0&&i!=selected){setSelected(i);if(tap!=null)tap.onEntry(i);}}
        });
        surface.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewDetachedFromWindow(View v){}
            public void onViewAttachedToWindow(View v){final ViewTreeObserver observer=v.getViewTreeObserver();observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){public boolean onPreDraw(){if(!v.isAttachedToWindow()||v.getWidth()>0&&v.getHeight()>0){if(observer.isAlive())observer.removeOnPreDrawListener(this);if(v.isAttachedToWindow()){View scene=WatchViews.wallpaper(v.getRootView());if(scene!=null)surface.setBackdrop(scene);surface.refresh();surface.postInvalidateOnAnimation();segments.invalidate();}}return true;}});}
        });
        applyStyle(c);
    }
    void setSelected(int index){
        selected=index;paint(index);((NavBubbleStrip)segments).selectionChanged();
    }
    private void paint(int highlight){
        for(int i=0;i<labels.size();i++){
            TextView t=labels.get(i);boolean on=i==highlight;
            t.setSelected(i==selected);t.setTextColor(on?Ui.ACCENT:Ui.TEXT_DIM);
            t.setTypeface(UiStyle.typeface(t.getContext(),on));
            t.setContentDescription(NAMES[i]+(i==selected?"，已选择":"")+"，"+HINTS[i]);
        }
    }
    void applyStyle(Context c){
        int pad=Math.max(Ui.dp(c,18),Ui.pagePad(c));
        row.setPadding(pad,Ui.dp(c,8),pad,Ui.dp(c,8));
        surface.applyTheme(Theme.get());setSelected(selected);
    }
}
