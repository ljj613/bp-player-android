package com.yamada.embypocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Poster library backed by saved download metadata, with seasons and offline episodes. */
public final class DownloadsActivity extends Activity {
    private static final int NO_SEASON=Integer.MIN_VALUE;
    private final Handler main=new Handler(Looper.getMainLooper());
    private PlaybackDownloads downloads;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView heading,summary,pauseAll,detailSummary;
    private TextView locationPath,locationStatus,locationSave;
    private View locationAction;
    private Glass.Panel locationPanel;
    private Dialog locationDialog;
    private EditText locationInput;
    private Switch moveExisting;
    private String pendingLocation="";
    private boolean pendingMove;
    private int lastLocationRevision;
    private String exporting,signature="",openedTask="";
    private int selectedSeason=NO_SEASON,libraryScroll;
    private final List<GalleryCard> gallery=new ArrayList<>();
    private final List<EpisodeRow> episodes=new ArrayList<>();
    private final Runnable tick=new Runnable(){public void run(){render();main.postDelayed(this,700);}};

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);Theme.load(this);downloads=PlaybackDownloads.get(this);
        lastLocationRevision=downloads.locationRevision();
        if(state!=null) {
            exporting=state.getString("exporting");openedTask=state.getString("opened_task","");
            selectedSeason=state.getInt("season",NO_SEASON);libraryScroll=state.getInt("library_scroll",0);
            pendingLocation=state.getString("pending_location","");pendingMove=state.getBoolean("pending_move",false);
        }
        getWindow().setStatusBarColor(Ui.BG);getWindow().setNavigationBarColor(Ui.BG);
        getWindow().getDecorView().setSystemUiVisibility(Ui.systemBarIconFlags(this));
        LinearLayout root=column();root.setBackgroundColor(Ui.BG);
        root.setPadding(dp(18),dp(8),dp(18),0);setContentView(root);
        LinearLayout toolbar=row();toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.addView(icon(PlayerIcons.BACK,"返回",this::back),new LinearLayout.LayoutParams(dp(44),dp(48)));
        heading=text("我的下载",23,Ui.TEXT,true);
        LinearLayout.LayoutParams titleLp=new LinearLayout.LayoutParams(0,-2,1);titleLp.leftMargin=dp(8);
        toolbar.addView(heading,titleLp);
        pauseAll=action("全部暂停",false,downloads::pauseAll);toolbar.addView(pauseAll);
        root.addView(toolbar,new LinearLayout.LayoutParams(-1,-2));
        summary=text("",13,Ui.TEXT_DIM,false);summary.setPadding(dp(4),dp(8),0,dp(20));root.addView(summary);
        locationPanel=settingPanel();LinearLayout location=settingRow();
        location.addView(settingText("下载位置",15,Ui.TEXT),new LinearLayout.LayoutParams(-2,-2));
        locationPath=settingText(downloads.location().getAbsolutePath(),12,Ui.TEXT_MUTE);
        locationPath.setSingleLine(true);locationPath.setEllipsize(TextUtils.TruncateAt.MIDDLE);locationPath.setGravity(Gravity.END);
        LinearLayout.LayoutParams pathLp=new LinearLayout.LayoutParams(0,-2,1);pathLp.leftMargin=dp(16);location.addView(locationPath,pathLp);
        settingArrow(location);locationAction=location;
        location.setOnClickListener(v->showLocationEditor(downloads.location().getAbsolutePath(),false));
        locationPanel.addView(location,new FrameLayout.LayoutParams(-1,-2));root.addView(locationPanel,below(0));
        locationStatus=settingText("",12,Ui.ACCENT);locationStatus.setPadding(dp(18),dp(8),dp(14),0);
        locationStatus.setVisibility(View.GONE);root.addView(locationStatus,new LinearLayout.LayoutParams(-1,-2));
        scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);
        scroll.setPadding(0,dp(16),0,0);scroll.setClipToPadding(false);
        content=column();content.setPadding(0,0,0,dp(24));scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},4720);
    }

    @Override protected void onResume(){super.onResume();downloads.refreshMetadata();main.post(tick);}
    @Override protected void onPause(){main.removeCallbacks(tick);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);state.putString("exporting",exporting);state.putString("opened_task",openedTask);
        state.putInt("season",selectedSeason);state.putInt("library_scroll",openedTask.isEmpty()?scroll.getScrollY():libraryScroll);
        state.putString("pending_location",pendingLocation);state.putBoolean("pending_move",pendingMove);
    }
    @Override public void onBackPressed(){back();}

    private void back() {
        if(openedTask.isEmpty()){finish();return;}
        openedTask="";selectedSeason=NO_SEASON;signature="";render();
        scroll.post(()->scroll.scrollTo(0,libraryScroll));
    }

    private int dp(float value){return Ui.dp(this,value);}
    private LinearLayout column(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);return view;}
    private LinearLayout row(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.HORIZONTAL);return view;}
    private LinearLayout.LayoutParams below(int gap){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(gap);return lp;}
    private TextView text(String value,int size,int color,boolean bold) {
        TextView view=new TextView(this);view.setText(value);view.setTextSize(size);view.setTextColor(color);
        view.setIncludeFontPadding(false);if(bold)view.setTypeface(null,Typeface.BOLD);return view;
    }
    private RippleDrawable ripple(int color,int radius) {
        return new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.ACCENT,.18f)),Ui.round(color,dp(radius)),null);
    }
    private TextView action(String label,boolean primary,Runnable task) {
        TextView view=text(label,13,primary?Ui.BG:Ui.TEXT,primary);view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(44));view.setPadding(dp(14),dp(9),dp(14),dp(9));
        view.setBackground(ripple(primary?Ui.ACCENT:Ui.CARD,22));
        if(primary)UiStyle.protect(view);
        view.setOnClickListener(v->task.run());return view;
    }
    private View icon(int kind,String label,Runnable action) {
        FrameLayout frame=new FrameLayout(this);frame.setBackground(ripple(0x00000000,22));
        ImageView image=new ImageView(this);image.setImageDrawable(new PlayerIcons(this,kind,Ui.TEXT,1.8f));
        frame.addView(image,new FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER));
        frame.setContentDescription(label);frame.setFocusable(true);frame.setOnClickListener(v->action.run());return frame;
    }

    private FrameLayout picture(int width,int height,int radius) {
        FrameLayout frame=new FrameLayout(this);frame.setBackground(Ui.round(Ui.CARD,dp(radius)));frame.setClipToOutline(true);
        ImageView placeholder=new ImageView(this);
        placeholder.setImageDrawable(new PlayerIcons(this,PlayerIcons.FILM,Ui.TEXT_MUTE,1.5f,30));
        frame.addView(placeholder,new FrameLayout.LayoutParams(dp(30),dp(30),Gravity.CENTER));
        ImageView artwork=new ImageView(this);artwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(artwork,new FrameLayout.LayoutParams(-1,-1));
        frame.setLayoutParams(new LinearLayout.LayoutParams(width,height));return frame;
    }

    private void loadArtwork(PlaybackDownloads.Task task,String kind,FrameLayout frame) {
        JSONObject ref=task.display.optJSONObject(kind);if(ref==null)return;
        ImageView image=(ImageView)frame.getChildAt(1);File saved=DownloadLibrary.artwork(this,task,ref);
        if(saved.isFile()){ImgLoader.loadLocal(saved,480,image);return;}
        Server server=DownloadLibrary.account(task);if(server==null)return;
        String url=EmbyApi.imageUrl(server,ref.optString("ItemId"),ref.optString("Type","Primary"),ref.optString("Tag"),480,ref.optInt("Index",0));
        ImgLoader.load(url,EmbyApi.headers(server,false),480,image,new ImgLoader.Cb(){
            public void ok(Bitmap bitmap){DownloadLibrary.keepArtwork(getApplicationContext(),task,ref,bitmap);}
            public void fail(){}
        });
    }

    private void render() {
        locationPath.setText(downloads.location().getAbsolutePath());locationAction.setEnabled(!downloads.changingLocation());
        locationAction.setAlpha(downloads.changingLocation()?.6f:1f);
        locationAction.setContentDescription("下载位置，"+downloads.location().getAbsolutePath()+"，点击更改");
        String locationText=downloads.locationMessage();
        if(downloads.changingLocation()&&downloads.moveTotal()>0)locationText="正在移动已有下载… "+Math.min(100,downloads.movedBytes()*100/downloads.moveTotal())+"%";
        locationStatus.setText(locationText);locationStatus.setVisibility(locationText.isEmpty()?View.GONE:View.VISIBLE);
        if(lastLocationRevision!=downloads.locationRevision()){lastLocationRevision=downloads.locationRevision();toast(downloads.locationMessage());}
        List<PlaybackDownloads.Task> list=downloads.list();List<DownloadLibrary.Group> groups=DownloadLibrary.groups(list);
        DownloadLibrary.Group selected=null;
        for(DownloadLibrary.Group group:groups)for(PlaybackDownloads.Task task:group.tasks)
            if(task.id.equals(openedTask))selected=group;
        if(!openedTask.isEmpty()&&selected==null){openedTask="";selectedSeason=NO_SEASON;}
        if(selected!=null&&DownloadLibrary.episode(selected.cover())) {
            boolean available=false;
            for(PlaybackDownloads.Task task:selected.tasks)available|=task.display.optInt("season",-1)==selectedSeason;
            if(!available)selectedSeason=selected.cover().display.optInt("season",-1);
        }
        StringBuilder key=new StringBuilder(openedTask).append('|').append(selectedSeason);
        boolean working=false;long bytes=0;
        for(PlaybackDownloads.Task task:list) {
            key.append(task.id).append(task.state).append(task.display.toString()).append(DownloadLibrary.source(task));
            working|=PlaybackDownloads.RUNNING.equals(task.state)||PlaybackDownloads.QUEUED.equals(task.state);
            bytes+=Math.max(0,task.bytes);
        }
        pauseAll.setVisibility(working&&!downloads.movingContent()?View.VISIBLE:View.GONE);
        heading.setText(selected==null?"我的下载":"下载详情");summary.setVisibility(selected==null?View.VISIBLE:View.GONE);
        summary.setText(groups.size()+" 部作品 · "+ExoPrefs.formatSize(bytes));
        if(!signature.equals(key.toString())||content.getChildCount()==0) {
            int y=openedTask.isEmpty()&&signature.isEmpty()?libraryScroll:scroll.getScrollY();
            signature=key.toString();content.removeAllViews();gallery.clear();episodes.clear();detailSummary=null;
            if(selected==null)buildLibrary(groups);else buildDetails(selected);
            scroll.post(()->scroll.scrollTo(0,y));
        }
        for(GalleryCard card:gallery)card.update();
        for(EpisodeRow episode:episodes)episode.update();
        if(detailSummary!=null&&selected!=null)detailSummary.setText(selected.summary());
    }

    private void buildLibrary(List<DownloadLibrary.Group> groups) {
        if(groups.isEmpty()) {
            TextView empty=text("还没有下载的影片\n在影片详情选择一集，点击“下载”即可保存。",15,Ui.TEXT_DIM,false);
            empty.setGravity(Gravity.CENTER);empty.setLineSpacing(dp(8),1f);empty.setPadding(0,dp(72),0,0);content.addView(empty);return;
        }
        int available=getResources().getDisplayMetrics().widthPixels-dp(36);
        int columns=3,gap=dp(12);
        int width=Math.max(1,(available-gap*(columns-1))/columns);
        LinearLayout line=null;
        for(int i=0;i<groups.size();i++) {
            if(i%columns==0){line=row();content.addView(line,below(i==0?0:18));}
            GalleryCard card=new GalleryCard(groups.get(i),width);gallery.add(card);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(width,-2);if(i%columns>0)lp.leftMargin=gap;
            line.addView(card.view,lp);
        }
    }

    private final class GalleryCard {
        final DownloadLibrary.Group group;final LinearLayout view;final TextView status;
        GalleryCard(DownloadLibrary.Group group,int width) {
            this.group=group;PlaybackDownloads.Task task=group.cover();view=column();
            FrameLayout poster=picture(width,Math.round(width*1.5f),14);loadArtwork(task,"poster",poster);view.addView(poster);
            TextView title=text(DownloadLibrary.title(task),13,Ui.TEXT,true);title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);
            view.addView(title,below(8));
            TextView meta=text(DownloadLibrary.metadata(task),11,Ui.TEXT_DIM,false);meta.setSingleLine(true);meta.setEllipsize(TextUtils.TruncateAt.END);
            view.addView(meta,below(4));
            TextView source=text(DownloadLibrary.source(task),13,Ui.ACCENT,false);source.setSingleLine(true);source.setEllipsize(TextUtils.TruncateAt.END);
            view.addView(source,below(4));status=text("",10,Ui.TEXT_DIM,false);status.setSingleLine(true);status.setEllipsize(TextUtils.TruncateAt.END);view.addView(status,below(5));
            view.setContentDescription(DownloadLibrary.title(task)+"，"+DownloadLibrary.source(task)+"，查看下载内容");
            view.setFocusable(true);view.setOnClickListener(v->{
                libraryScroll=scroll.getScrollY();openedTask=task.id;selectedSeason=NO_SEASON;signature="";
                scroll.scrollTo(0,0);render();
            });
        }
        void update(){status.setText(group.summary());}
    }

    private void buildDetails(DownloadLibrary.Group group) {
        PlaybackDownloads.Task cover=group.cover();
        LinearLayout hero=row();hero.setGravity(Gravity.CENTER_VERTICAL);hero.setPadding(0,dp(14),0,dp(24));
        FrameLayout poster=picture(dp(102),dp(153),14);loadArtwork(cover,"poster",poster);hero.addView(poster);
        LinearLayout info=column();LinearLayout.LayoutParams infoLp=new LinearLayout.LayoutParams(0,-2,1);infoLp.leftMargin=dp(18);hero.addView(info,infoLp);
        TextView title=text(DownloadLibrary.title(cover),22,Ui.TEXT,true);title.setMaxLines(3);title.setEllipsize(TextUtils.TruncateAt.END);info.addView(title);
        info.addView(text(DownloadLibrary.metadata(cover),13,Ui.TEXT_DIM,false),below(9));
        TextView source=text(DownloadLibrary.source(cover),14,Ui.ACCENT,false);source.setSingleLine(true);source.setEllipsize(TextUtils.TruncateAt.END);info.addView(source,below(8));
        detailSummary=text(group.summary(),12,Ui.TEXT_DIM,false);info.addView(detailSummary,below(12));content.addView(hero);
        Map<Integer,PlaybackDownloads.Task> seasons=new LinkedHashMap<>();
        if(DownloadLibrary.episode(cover)) {
            for(PlaybackDownloads.Task task:group.tasks)seasons.putIfAbsent(task.display.optInt("season",-1),task);
            if(!seasons.containsKey(selectedSeason))selectedSeason=seasons.keySet().iterator().next();
            HorizontalScrollView rail=new HorizontalScrollView(this);rail.setHorizontalScrollBarEnabled(false);
            LinearLayout chips=row();
            for(Map.Entry<Integer,PlaybackDownloads.Task> entry:seasons.entrySet()) {
                int season=entry.getKey();TextView chip=action(DownloadLibrary.seasonName(entry.getValue()),selectedSeason==season,()->{
                    selectedSeason=season;signature="";scroll.scrollTo(0,0);render();
                });
                chip.setContentDescription(DownloadLibrary.seasonName(entry.getValue())+(selectedSeason==season?"，已选中":""));
                chip.setSelected(selectedSeason==season);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.rightMargin=dp(10);chips.addView(chip,lp);
            }
            rail.addView(chips);content.addView(rail,below(2));
        }
        List<PlaybackDownloads.Task> visible=new ArrayList<>();
        for(PlaybackDownloads.Task task:group.tasks)
            if(!DownloadLibrary.episode(cover)||task.display.optInt("season",-1)==selectedSeason)visible.add(task);
        LinearLayout section=row();section.setGravity(Gravity.CENTER_VERTICAL);
        section.addView(text(DownloadLibrary.episode(cover)?"剧集":"视频文件",18,Ui.TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
        section.addView(text(visible.size()+(DownloadLibrary.episode(cover)?" 集":" 个"),12,Ui.TEXT_DIM,false));
        content.addView(section,below(26));
        for(PlaybackDownloads.Task task:visible) {
            EpisodeRow episode=new EpisodeRow(task);episodes.add(episode);content.addView(episode.view,below(12));
        }
    }

    private final class EpisodeRow {
        final PlaybackDownloads.Task task;final LinearLayout view;final TextView status,error;final ProgressBar bar;
        EpisodeRow(PlaybackDownloads.Task task) {
            this.task=task;view=column();view.setPadding(dp(12),dp(12),dp(12),dp(10));view.setBackground(Ui.round(Ui.BG_ELEV,dp(18)));
            LinearLayout line=row();line.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout still=picture(dp(112),dp(70),10);loadArtwork(task,"still",still);line.addView(still);
            LinearLayout info=column();LinearLayout.LayoutParams infoLp=new LinearLayout.LayoutParams(0,-2,1);infoLp.leftMargin=dp(12);line.addView(info,infoLp);
            info.addView(text(DownloadLibrary.episodeName(task),12,Ui.ACCENT,true));
            TextView name=text(task.name,14,Ui.TEXT,true);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);info.addView(name,below(6));
            long ticks=task.runtimeTicks>0?task.runtimeTicks:task.display.optLong("runtime",0);
            if(ticks>0)info.addView(text(DetailPresentation.stamp(ticks),12,Ui.TEXT_DIM,false),below(6));
            view.addView(line);
            bar=new ProgressBar(DownloadsActivity.this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);
            bar.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.LINE));
            LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(-1,dp(3));barLp.topMargin=dp(12);view.addView(bar,barLp);
            LinearLayout controls=row();controls.setGravity(Gravity.CENTER_VERTICAL);controls.setPadding(0,dp(10),0,0);
            status=text("",11,Ui.TEXT_DIM,false);status.setMaxLines(2);controls.addView(status,new LinearLayout.LayoutParams(0,-2,1));
            boolean done=PlaybackDownloads.DONE.equals(task.state);
            boolean running=PlaybackDownloads.RUNNING.equals(task.state)||PlaybackDownloads.QUEUED.equals(task.state);
            controls.addView(action(done?"播放":running?"暂停":"继续",done,()->activate(task)));
            View more=icon(PlayerIcons.MORE,"管理 "+DownloadLibrary.episodeName(task),()->manage(task));
            LinearLayout.LayoutParams moreLp=new LinearLayout.LayoutParams(dp(44),dp(44));moreLp.leftMargin=dp(4);controls.addView(more,moreLp);view.addView(controls);
            error=text("",12,Ui.errorText(DownloadsActivity.this),false);view.addView(error,below(6));
            view.setContentDescription(DownloadLibrary.episodeName(task)+"，"+task.name);
            if(done){view.setFocusable(true);view.setOnClickListener(v->play(task));}
        }
        void update() {
            boolean done=PlaybackDownloads.DONE.equals(task.state);
            status.setText(done?"已下载 · "+ExoPrefs.formatSize(Math.max(0,task.bytes)):stateLabel(task)+" · "+progress(task));
            bar.setVisibility(done?View.GONE:View.VISIBLE);
            bar.setIndeterminate(task.percent<0&&(PlaybackDownloads.RUNNING.equals(task.state)||PlaybackDownloads.QUEUED.equals(task.state)));
            bar.setProgress((int)Math.max(0,Math.min(1000,task.percent*10)));
            error.setText(task.error);error.setVisibility(task.error.isEmpty()?View.GONE:View.VISIBLE);
        }
    }

    private void activate(PlaybackDownloads.Task task) {
        if(PlaybackDownloads.DONE.equals(task.state))play(task);
        else if(PlaybackDownloads.RUNNING.equals(task.state)||PlaybackDownloads.QUEUED.equals(task.state))downloads.pause(task.id);
        else if(!PlaybackDownloadService.resume(this,task.id))toast("无法启动后台下载");
    }
    private void play(PlaybackDownloads.Task task) {
        Intent intent=PlayerActivity.intent(this,null,"",DownloadLibrary.playbackTitle(task),"bp-offline://"+task.id+"/media","",0,"","","");
        intent.putExtra(PlayerActivity.EXTRA_CORE,PlayerActivity.CORE_EXO);intent.putExtra(PlayerActivity.EXTRA_RUNTIME_TICKS,task.runtimeTicks);startActivity(intent);
    }
    private void manage(PlaybackDownloads.Task task) {
        boolean export=PlaybackDownloads.DONE.equals(task.state)&&!task.adaptive();
        AlertDialog dialog=new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle(DownloadLibrary.episodeName(task)+" · "+task.name)
                .setItems(export?new String[]{"另存为视频文件","删除任务及本地内容"}:new String[]{"删除任务及本地内容"},(d,index)->{
                    if(export&&index==0)export(task);
                    else new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle("删除这项下载？").setMessage("会删除已下载的本地内容。")
                            .setNegativeButton("取消",null).setPositiveButton("删除",(a,b)->removeDownload(task)).show();
                }).show();GlassButton.styleDialog(dialog);
    }
    private void removeDownload(PlaybackDownloads.Task task) {
        if(task.id.equals(openedTask)) {
            String group=DownloadLibrary.groupKey(task);
            for(PlaybackDownloads.Task remaining:downloads.list()) {
                if(!remaining.id.equals(task.id)&&group.equals(DownloadLibrary.groupKey(remaining))) {
                    openedTask=remaining.id;break;
                }
            }
        }
        downloads.remove(task.id);
    }
    private void export(PlaybackDownloads.Task task) {
        exporting=task.id;String path=Uri.parse(task.uri).getPath();String extension="mp4";
        if(path!=null&&path.lastIndexOf('.')>path.lastIndexOf('/'))extension=path.substring(path.lastIndexOf('.')+1);
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(task.mime)
                .putExtra(Intent.EXTRA_TITLE,DownloadLibrary.playbackTitle(task).replaceAll("[/\\\\:*?\"<>|]","_")+"."+extension);
        try{startActivityForResult(intent,4721);}catch(RuntimeException error){toast("没有可用的文件选择器");}
    }
    /** Uses the same material, row dimensions, typography and controls as SettingsPage. */
    private Glass.Panel settingPanel(){
        Glass.Panel panel=new Glass.Panel(this);panel.setSurfaceRadius(18);panel.applyTheme(Theme.get());
        panel.setBackground(Ui.round(Color.TRANSPARENT,dp(18)));panel.setClipToOutline(true);UiStyle.protect(panel);return panel;
    }
    private TextView settingText(String value,float size,int color){
        TextView view=new TextView(this);view.setText(value);view.setTextColor(color);
        view.setTextSize(size*Math.max(.8f,Math.min(1.35f,Theme.get().style.fontScale)));
        view.setTypeface(UiStyle.typeface(this,false));view.setIncludeFontPadding(false);return view;
    }
    private LinearLayout settingRow(){
        LinearLayout row=row();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(18),dp(6),dp(14),dp(6));row.setMinimumHeight(dp(64));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT,.08f)),Ui.round(Color.TRANSPARENT,0),Ui.round(Color.WHITE,0)));
        row.setFocusable(true);return row;
    }
    private void settingArrow(LinearLayout row){
        LinearLayout.LayoutParams arrow=new LinearLayout.LayoutParams(dp(24),dp(24));arrow.leftMargin=dp(8);
        row.addView(new SettingsPage.Arrow(this,false),arrow);
    }
    private void settingDivider(LinearLayout parent){
        View line=new View(this);line.setBackgroundColor(Ui.alpha(Ui.TEXT,.09f));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(1));lp.leftMargin=lp.rightMargin=dp(14);parent.addView(line,lp);
    }
    private TextView settingAction(String title){
        TextView action=settingText(title,13,Ui.TEXT);action.setGravity(Gravity.CENTER);
        action.setPadding(dp(8),dp(10),dp(8),dp(10));action.setMinimumHeight(dp(42));
        action.setFocusable(true);GlassButton.apply(action,12);UiStyle.protect(action);return action;
    }
    private void chooseLocationFolder(){
        pendingLocation=locationInput.getText().toString().trim();pendingMove=moveExisting.isChecked();
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try{if(locationDialog!=null)locationDialog.dismiss();startActivityForResult(picker,4722);}
        catch(RuntimeException error){showLocationEditor(pendingLocation,pendingMove);toast("没有可用的文件夹选择器，请输入路径");}
    }
    private void showLocationEditor(String path,boolean move){
        if(downloads.changingLocation()){toast("正在更新下载位置，请稍候");return;}
        if(locationDialog!=null)locationDialog.dismiss();
        LinearLayout form=column();UiStyle.protect(form);
        Glass.Panel paths=settingPanel();LinearLayout fields=column();
        TextView pathTitle=settingText("保存路径",15,Ui.TEXT);pathTitle.setPadding(dp(14),dp(12),dp(14),dp(8));fields.addView(pathTitle);
        locationInput=new EditText(this);locationInput.setText(path);locationInput.setTextColor(Ui.TEXT);locationInput.setTextSize(14);
        locationInput.setTypeface(UiStyle.typeface(this,false));
        locationInput.setHint("/storage/emulated/0/Download/BP-PLAYER");locationInput.setHintTextColor(Ui.TEXT_DIM);
        locationInput.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        locationInput.setSingleLine(false);locationInput.setMinLines(2);locationInput.setMaxLines(4);
        locationInput.setContentDescription("下载保存路径");locationInput.setPadding(dp(14),dp(12),dp(14),dp(12));
        locationInput.setBackground(Ui.roundStroke(Ui.alpha(Ui.CARD,.9f),dp(12),Math.max(1,dp(.8f)),Ui.LINE));
        LinearLayout.LayoutParams inputLp=new LinearLayout.LayoutParams(-1,-2);inputLp.leftMargin=inputLp.rightMargin=dp(14);inputLp.bottomMargin=dp(12);fields.addView(locationInput,inputLp);
        settingDivider(fields);LinearLayout folder=settingRow();
        folder.addView(settingText("选择文件夹",15,Ui.TEXT),new LinearLayout.LayoutParams(0,-2,1));settingArrow(folder);
        folder.setContentDescription("选择下载文件夹");folder.setOnClickListener(v->chooseLocationFolder());fields.addView(folder);
        settingDivider(fields);LinearLayout reset=settingRow();
        reset.addView(settingText("恢复默认位置",15,Ui.TEXT),new LinearLayout.LayoutParams(0,-2,1));settingArrow(reset);
        reset.setContentDescription("恢复默认下载位置");reset.setOnClickListener(v->locationInput.setText(downloads.defaultLocation().getAbsolutePath()));fields.addView(reset);
        paths.addView(fields,new FrameLayout.LayoutParams(-1,-2));form.addView(paths,new LinearLayout.LayoutParams(-1,-2));
        Glass.Panel moving=settingPanel();LinearLayout moveRow=row();moveRow.setGravity(Gravity.CENTER_VERTICAL);
        moveRow.setPadding(dp(14),dp(12),dp(14),dp(12));moveRow.setMinimumHeight(dp(66));
        LinearLayout labels=column();labels.addView(settingText("同时移动已有下载",15,Ui.TEXT),new LinearLayout.LayoutParams(-1,-2));
        TextView help=settingText("关闭时已有下载保留原位置，新任务使用新位置。",12,Ui.TEXT_DIM);help.setLineSpacing(dp(2),1f);labels.addView(help,below(5));
        moveRow.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        moveExisting=new Switch(this);moveExisting.setChecked(move);moveExisting.setContentDescription("同时移动已有下载");
        moveExisting.setShowText(false);moveExisting.setSplitTrack(false);moveExisting.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        moveExisting.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{Ui.alpha(Ui.ACCENT,.8f),Ui.alpha(Ui.TEXT,.2f)}));
        LinearLayout.LayoutParams toggle=new LinearLayout.LayoutParams(dp(54),dp(48));toggle.leftMargin=dp(12);moveRow.addView(moveExisting,toggle);
        moveRow.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT,.08f)),null,Ui.round(Color.WHITE,0)));
        moveRow.setOnClickListener(v->moveExisting.setChecked(!moveExisting.isChecked()));moving.addView(moveRow,new FrameLayout.LayoutParams(-1,-2));form.addView(moving,below(12));
        LinearLayout actions=row();actions.setGravity(Gravity.END);TextView cancel=settingAction("取消");locationSave=settingAction("保存");
        cancel.setOnClickListener(v->{if(locationDialog!=null)locationDialog.dismiss();});actions.addView(cancel,new LinearLayout.LayoutParams(dp(86),dp(44)));
        LinearLayout.LayoutParams saveLp=new LinearLayout.LayoutParams(dp(96),dp(44));saveLp.leftMargin=dp(10);actions.addView(locationSave,saveLp);form.addView(actions,below(14));
        locationSave.setContentDescription("保存下载位置");locationSave.setOnClickListener(v->{
            pendingLocation=locationInput.getText().toString().trim();pendingMove=moveExisting.isChecked();submitLocation();
        });
        form.setFocusableInTouchMode(true);form.requestFocus();
        Dialog dialog=GlassSheet.showCustom(this,"下载位置",null,form);locationDialog=dialog;
        dialog.setOnDismissListener(d->{if(locationDialog==dialog)locationDialog=null;});
    }
    private void submitLocation(){
        if(pendingLocation.isEmpty()){toast("请输入或选择下载位置");return;}
        try{
            File path=new File(pendingLocation);if(!path.isAbsolute()){toast("请输入完整的下载路径");return;}
            pendingLocation=path.getCanonicalPath();
            if(downloads.locationPermissionNeeded(path,pendingMove)){
                if(locationDialog!=null)locationDialog.dismiss();
                if(Build.VERSION.SDK_INT>=30){
                    Intent permission=new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName()));
                    try{startActivityForResult(permission,4723);}catch(RuntimeException error){startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),4723);}
                }else requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},4724);
                return;
            }
            if(PlaybackDownloadService.changeLocation(this,pendingLocation,pendingMove)){
                if(locationDialog!=null)locationDialog.dismiss();pendingLocation="";
                toast(pendingMove?"正在移动已有下载…":"正在更新下载位置…");
            }else toast("无法更新下载位置，请稍后重试");
        }catch(Exception error){toast("无法访问所选位置，请检查路径和访问权限");}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==4724){
            if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)submitLocation();
            else{showLocationEditor(pendingLocation,pendingMove);toast("未获得文件访问权限，请选择应用默认位置");}
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==4722){
            if(result==RESULT_OK&&data!=null&&data.getData()!=null)try{pendingLocation=DownloadStorage.localFolder(data.getData()).getAbsolutePath();}catch(java.io.IOException error){toast(error.getMessage());}
            showLocationEditor(pendingLocation.isEmpty()?downloads.location().getAbsolutePath():pendingLocation,pendingMove);return;
        }
        if(request==4723){
            if(pendingLocation.isEmpty())return;
            try{if(!downloads.locationPermissionNeeded(new File(pendingLocation),pendingMove)){submitLocation();return;}}catch(java.io.IOException ignored){}
            showLocationEditor(pendingLocation,pendingMove);toast("未获得文件访问权限，请选择应用默认位置");return;
        }
        if(request!=4721||result!=RESULT_OK||data==null||data.getData()==null||exporting==null)return;
        final String id=exporting;final Uri destination=data.getData();exporting=null;toast("正在另存完整视频…");
        new Thread(()->{
            String message;
            try(OutputStream out=getContentResolver().openOutputStream(destination,"w")){
                if(out==null)throw new java.io.IOException();downloads.export(id,out);message="视频已保存";
            }catch(Exception error){message="保存失败，请检查目标位置的可用空间";}
            final String shown=message;main.post(()->toast(shown));
        },"export-offline-video").start();
    }
    private void toast(String value){Toast.makeText(this,value,Toast.LENGTH_SHORT).show();}
    @Override protected void onDestroy(){if(locationDialog!=null)locationDialog.dismiss();if(locationPanel!=null)locationPanel.setBackdrop(null);super.onDestroy();}
    public static String stateLabel(PlaybackDownloads.Task task) {
        switch(task.state){case PlaybackDownloads.RUNNING:return "下载中";case PlaybackDownloads.QUEUED:return "排队中";
            case PlaybackDownloads.PAUSED:return "已暂停";case PlaybackDownloads.DONE:return "已完成";default:return "已中断";}
    }
    public static String progress(PlaybackDownloads.Task task) {
        String size=ExoPrefs.formatSize(Math.max(0,task.bytes));if(task.total>0)size+=" / "+ExoPrefs.formatSize(task.total);
        if(task.percent>=0)size+=" · "+String.format(Locale.US,"%.0f%%",task.percent);return size;
    }
}
