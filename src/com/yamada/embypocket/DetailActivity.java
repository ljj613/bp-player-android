package com.yamada.embypocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** An original cinema dossier: full-bleed art, editorial type and quiet source cards. */
public class DetailActivity extends Activity {

    /** Detail-page hero trailer; null when the setting is off. */
    private TrailerPlayer heroTrailer;
    private String heroTrailerTitle = "";
    private static final String E_SERVER="server_id",E_ITEM="item_id",E_NAME="name";
    private static final String E_SEASON="season_id",E_EPISODE="episode_id";
    private Server server;
    private String itemId,fallbackName,itemType="";
    private JSONObject item,lastSeasons;
    private boolean refreshOnResume;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private FrameLayout stage;
    /** Same wallpaper layer the home page uses, so the theme actually shows through. */
    private WallpaperView wallpaper;
    /** Soft fade under the toolbar so the scrolled content never runs into the title. */
    private View topScrim;
    /** Every control that must end up on the glass material, re-applied after the theme pass. */
    private final Map<View,Float> glassTargets=new LinkedHashMap<>();
    private static final int FROST_PAGE=0x2EFFFFFF;   // white @ 18% - on the page body
    private static final int FROST_SHEET=0x4DFFFFFF;  // white @ 30% - on a white sheet, lifts a step
    /** Keep sheet text over a veil of the same polarity as the page. */
    private int sheetScrim(){return Ui.alpha(Ui.BG,.72f);}
    /** The stacked surface currently built (resource sheet / season page), if any. */
    private View sheetSurface;
    private void glass(View view,float radius){
        if(view==null)return;
        glassTargets.put(view,radius);
        frosted(view,radius);
    }
    /** True when a control lives on a stacked white sheet and needs a brighter plate. */
    private boolean onSheetSurface(View view){
        View cursor=view;
        for(int depth=0;cursor!=null&&depth<64;depth++){
            if(cursor==sheetSurface||cursor==episodeSheet)return true;
            android.view.ViewParent parent=cursor.getParent();
            cursor=parent instanceof View?(View)parent:null;
        }
        return false;
    }

    /**
     * Fixed frost: a translucent white plate over whatever is behind it.
     *
     * GlassButton takes its colour from the active theme's material, and a dark theme renders
     * these small controls as solid black no matter what sits behind them. This keeps the same
     * optical idea but lets the wallpaper through on every theme.
     */
    private void frosted(View view,float radius){
        view.setBackground(detailRipple(onSheetSurface(view)?FROST_SHEET:FROST_PAGE,Ui.TEXT,Math.round(radius)));
        // Keep the theme pass away: UiStyle.materialButton (and any later applyTree) would
        // otherwise re-apply the opaque theme material and the control turns black again.
        UiStyle.protect(view);
    }
    private ScrollView scroll;
    private LinearLayout root,toolbar,resources,castSlot,artSlot,similarSlot,episodeSlot;
    private TextView toolbarTitle,favLabel,watchedLabel,followLabel;
    private ImageView favGlyph,watchedGlyph,followGlyph;

    /* ---- 播放前预选：版本（MediaSource）与音轨 ---- */
    private LinearLayout preselectCard, versionBox, audioBox, versionList, audioList;
    private TextView versionTitle, versionSubtitle, audioLabel, versionArrow, audioArrow;
    private final java.util.List<JSONObject> mediaSources = new java.util.ArrayList<>();
    private final java.util.List<JSONObject> audioStreams = new java.util.ArrayList<>();
    private int selectedSource = 0;
    private int selectedAudio = -1;
    private boolean versionExpanded, audioExpanded;
    private String preselectItemId = "";
    private TextView playLabel;
    private View playButton;
    private int heroBottom;
    /** Transparent when the theme has a wallpaper - the wallpaper layer sits right behind. */
    private int pageTone(){return Ui.hasWallpaper()?Color.TRANSPARENT:Ui.BG;}

    /**
     * A full page stacked on top of another page cannot be fully transparent, or the page
     * below shows straight through and the two layouts read as one broken screen. A thin
     * white frost keeps the wallpaper (and the artwork behind) faintly visible while white
     * type stays legible - the same optical idea as the small glass controls.
     */
    private int sheetTone(){return FROST_WHITE;}
    /** The one frost colour the stacked layers share: white, barely there. */
    private static final int FROST_WHITE=0x3DFFFFFF; // white @ 24%
    private boolean favOn,playedOn,favBusy,playedBusy,dead;
    /** Wordmark url this page already loaded, reused for every episode of the same show. */
    private String heroLogoUrl="";
    private int heroLogoWidth;
    private int loadToken,safeTop,safeBottom;
    private static final int EPISODE_PREVIEW_LIMIT=16;
    private static final ThreadPoolExecutor RESOURCE_WORKERS=new ThreadPoolExecutor(3,3,0L,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),task->{Thread thread=new Thread(task,"detail-resource");thread.setDaemon(true);return thread;});
    private final List<JSONObject> episodeRows=new ArrayList<>(),seasonRows=new ArrayList<>();
    private final List<View> episodeFrames=new ArrayList<>();
    private JSONObject selectedEpisode;
    private String selectedSeasonId="",selectedEpisodeId="";
    /** One-shot target set by the launcher; cleared once the matching episode is selected. */
    private String pendingSeasonId="",pendingEpisodeId="";
    private TextView seasonButton,allEpisodesButton;
    private LinearLayout episodeHolder;
    private HorizontalScrollView episodeScroller;
    private int firstEpisodeCard;
    private AlertDialog downloadPicker;
    private Thread downloadEpisodeLoader;
    private int downloadPickerToken;

    private final List<Future<?>> resourceWork=new ArrayList<>();
    private final Map<String,List<DetailResourceLookup.Entry>> resourceGroups=new LinkedHashMap<>();
    private final List<ResourceTile> sourceCards=new ArrayList<>(),sheetCards=new ArrayList<>();
    private DetailResourceLookup.Entry selectedResource;
    private JSONObject resourceMedia,resourceSeries;
    private String resourceItemId="",wantedResourceKey="",lastSeriesRequestId="";
    private int resourceToken,resourcePending,resourceErrors;
    private boolean remoteResourcesStarted;
    private DetailResourceQuality.Sort resourceSort;
    private Dialog resourceDialog;
    /** The full-season page lives in the activity's own layer, so it inherits fullscreen. */
    private FrameLayout episodeSheet;
    private TextView resourceStatus,sheetContext;
    private LinearLayout resourceRailSlot,sheetSorts,sheetRows;
    private ScrollView sheetScroll;

    static void open(Context ctx,String serverId,String itemId,String name) {
        open(ctx,serverId,itemId,name,"","");
    }
    /** Opening a series from Continue Watching: land on the season and episode being watched. */
    static void open(Context ctx,String serverId,String itemId,String name,String seasonId,String episodeId) {
        Intent i=new Intent(ctx,DetailActivity.class);
        i.putExtra(E_SERVER,serverId);i.putExtra(E_ITEM,itemId);i.putExtra(E_NAME,name==null?"":name);
        if(seasonId!=null&&!seasonId.isEmpty())i.putExtra(E_SEASON,seasonId);
        if(episodeId!=null&&!episodeId.isEmpty())i.putExtra(E_EPISODE,episodeId);
        ctx.startActivity(i);
    }
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        server=PocketApp.store().server(getIntent().getStringExtra(E_SERVER));
        itemId=getIntent().getStringExtra(E_ITEM);fallbackName=getIntent().getStringExtra(E_NAME);
        pendingSeasonId=getIntent().getStringExtra(E_SEASON);
        pendingEpisodeId=getIntent().getStringExtra(E_EPISODE);
        if(pendingSeasonId==null)pendingSeasonId="";
        if(pendingEpisodeId==null)pendingEpisodeId="";
        if(server==null||itemId==null||itemId.isEmpty()){finish();return;}
        // The theme wallpaper sits behind the page, exactly like the home screen; the
        // reading surface above it is Ui.pageSurface(), so a translucent theme lets it through.
        stage=new FrameLayout(this);stage.setBackgroundColor(pageTone());
        wallpaper=new WallpaperView(this);
        stage.addView(wallpaper,new FrameLayout.LayoutParams(-1,-1));
        wallpaper.sync();GlassButton.bindScene(this,wallpaper);
        scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        root=column();scroll.addView(root,new ScrollView.LayoutParams(-1,-2));
        stage.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        topScrim=new View(this);
        topScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Ui.alpha(Ui.BG,.92f),Ui.alpha(Ui.BG,.42f),Color.TRANSPARENT}));
        stage.addView(topScrim,new FrameLayout.LayoutParams(-1,dp(96),Gravity.TOP));
        UiStyle.protect(topScrim);
        buildToolbar();setContentView(stage);applyInsets();
        render(null,null);load();
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)-> {
            boolean collapsed=y>Math.max(dp(120),heroBottom-dp(84));
            toolbarTitle.setAlpha(collapsed?1f:0f);
            if(topScrim!=null)topScrim.setAlpha(collapsed?1f:.55f);
        });
    }
    private boolean active(int token){return !dead&&!isFinishing()&&!isDestroyed()&&token==loadToken;}
    private void applyInsets() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                |View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | Ui.systemBarIconFlags(this));
        stage.setOnApplyWindowInsetsListener((v,insets)-> {
            safeTop=android.os.Build.VERSION.SDK_INT>=30?insets.getInsets(android.view.WindowInsets.Type.systemBars()).top:insets.getSystemWindowInsetTop();
            safeBottom=android.os.Build.VERSION.SDK_INT>=30?insets.getInsets(android.view.WindowInsets.Type.systemBars()).bottom:insets.getSystemWindowInsetBottom();
            toolbar.setPadding(dp(18),safeTop+dp(6),dp(18),dp(8));
            if(topScrim!=null){
                FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)topScrim.getLayoutParams();
                lp.height=safeTop+dp(84);
                topScrim.setLayoutParams(lp);
            }
            scroll.setPadding(0,0,0,safeBottom);return insets;
        });
    }
    private void buildToolbar() {
        toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(18),Ui.statusBar(this)+dp(6),dp(18),dp(8));
        // No in-page back button: the system back key/gesture already leaves this page.
        toolbarTitle=text("电影档案",13,true,"detail.caption");toolbarTitle.setAlpha(0f);
        toolbarTitle.setMaxLines(1);toolbarTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp=new LinearLayout.LayoutParams(0,-2,1);titleLp.leftMargin=dp(14);toolbar.addView(toolbarTitle,titleLp);
        toolbar.addView(iconButton(PlayerIcons.MORE,"更多信息",this::showMore),new LinearLayout.LayoutParams(dp(44),dp(44)));
        stage.addView(toolbar,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
    }
    private void load() {
        final int token=++loadToken;
        new Thread(()-> {
            JSONObject response=EmbyApi.itemDetail(server,itemId);
            JSONObject detail=response!=null&&response.optBoolean("ok")?response.optJSONObject("json"):null;
            JSONObject seasons=null;
            if(detail!=null&&"Series".equals(detail.optString("Type"))) {
                JSONObject r=EmbyApi.seasons(server,itemId);
                if(r!=null&&r.optBoolean("ok"))seasons=r.optJSONObject("json");
            }
            final JSONObject fd=detail,fs=seasons;
            ui.post(()->{if(active(token)){render(fd,fs);if(fd==null)toast("详情暂未加载成功，稍后可重试");}});
            if(detail==null)return;
            JSONObject similar=EmbyApi.similarItems(server,itemId,16);
            JSONObject images=EmbyApi.itemImages(server,itemId);
            ui.post(()-> {
                if(!active(token))return;
                fillSimilar(similar);fillArt(images);
            });
        },"detail-load").start();
    }
    private void render(JSONObject j,JSONObject seasons) {
        closeDownloadPicker();
        ++episodeToken;
        cancelResourceWork();
        if(resourceDialog!=null)resourceDialog.dismiss();
        closeSeasonPage();
        root.removeAllViews();item=j;lastSeasons=seasons;itemType=j==null?"":j.optString("Type","");
        selectedEpisode=null;episodeRows.clear();seasonRows.clear();
        episodeScroller=null;episodeFrames.clear();selectedResource=null;resourceMedia=null;
        resourceGroups.clear();resourcePending=0;resourceErrors=0;
        glassTargets.clear();
        JSONObject ud=j==null?null:j.optJSONObject("UserData");
        favOn=ud!=null&&ud.optBoolean("IsFavorite");
        // A series flag means "every episode watched" - never show that on the per-episode button.
        playedOn=!"Series".equals(itemType)&&ud!=null&&ud.optBoolean("Played");
        String name=DetailData.name(j,fallbackName);toolbarTitle.setText(name);
        buildHero(j,name);LinearLayout content=column();
        int width=getResources().getDisplayMetrics().widthPixels;
        int bodyWidth=Math.min(DetailLayout.bodyWidth(width),LayoutConfig.contentMaxWidth(this));
        int side=Math.max(dp(18),(width-bodyWidth)/2);
        content.setPadding(side,dp(4),side,dp(30));content.setBackgroundColor(pageTone());
        root.addView(content,new LinearLayout.LayoutParams(-1,-2));
        String metaText=DetailData.metadata(j);
        double rating=j==null?0:j.optDouble("CommunityRating",0);
        if(rating>0&&rating<=10)metaText+=(metaText.isEmpty()?"":"  ·  ")+String.format(Locale.US,"评分 %.1f",rating);
        if(!metaText.isEmpty()) {
            TextView meta=text(metaText,13,false,"detail.caption");meta.setTextColor(Ui.TEXT);content.addView(meta);
        }
        buildPlayback(content,name);
        buildOverview(content,j);
        episodeSlot=column();content.addView(episodeSlot);buildEpisodes(seasons);
        resources=column();content.addView(resources);buildResources();
        if(!isEpisodeCollection())beginResources(playableItem());
        else {resourceMedia=null;renderResourceViews();}
        castSlot=column();content.addView(castSlot);fillCast();
        if (heroTrailer != null && detailTrailers(this)) {
            startHeroTrailer(server, itemId, DetailData.name(j, fallbackName));
        }
        List<String> genres=DetailData.genres(j);
        if(!genres.isEmpty()) {
            section(content,"分类","GENRE");LinearLayout chips=row();
            for(String genre:genres){TextView chip=text(genre,12,false,"detail.caption");chip.setPadding(dp(12),dp(7),dp(12),dp(7));glass(chip,8f);addSpaced(chips,chip,8);}
            content.addView(horizontal(chips));
        }
        artSlot=column();content.addView(artSlot);fillArt(null);
        similarSlot=column();content.addView(similarSlot);section(similarSlot,"类似作品","RELATED");similarSlot.addView(note(j==null?"加载中…":"正在向服务器获取关联作品…"));
        buildLinks(content,j);UiStyle.applyTree(stage,"detail");
        // UiStyle re-skins text and button views, which drops a background set earlier; the
        // glass is therefore applied last, once the theme pass is done.
        for(Map.Entry<View,Float> entry:glassTargets.entrySet())frosted(entry.getKey(),entry.getValue());
        GlassButton.refresh(stage);
    }
    /** Setting: play the same trailer the carousel uses, on the detail hero. */
    static boolean detailTrailers(android.content.Context c) {
        return c.getSharedPreferences("player_prefs", MODE_PRIVATE)
                .getBoolean("detail_trailers", true);
    }

    static void setDetailTrailers(android.content.Context c, boolean on) {
        c.getSharedPreferences("player_prefs", MODE_PRIVATE)
                .edit().putBoolean("detail_trailers", on).apply();
    }

    /** Looks the clip up in the background, then fades it in over the artwork. */
    private TextView trailerSourceChip;

    /** 在 hero 左下角常驻一行小字，标明当前预告片的来源，便于排查配错。 */
    private void showTrailerSource(String text) {
        if (text == null || text.isEmpty()) {
            if (trailerSourceChip != null) trailerSourceChip.setVisibility(View.GONE);
            return;
        }
        if (trailerSourceChip == null) {
            TextView chip = new TextView(this);
            chip.setTextSize(10.5f);
            chip.setTextColor(0xE6FFFFFF);
            chip.setIncludeFontPadding(false);
            chip.setPadding(dp(7), dp(3), dp(7), dp(3));
            chip.setBackground(Ui.round(0xA6000000, dp(6)));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            lp.leftMargin = dp(14);
            lp.bottomMargin = dp(10);
            if (root != null) root.addView(chip, lp);
            UiStyle.protect(chip);
            trailerSourceChip = chip;
        }
        trailerSourceChip.setText(text);
        trailerSourceChip.setVisibility(View.VISIBLE);
    }

    private void startHeroTrailer(final Server server, final String itemId, final String name) {
        if (heroTrailer == null || !detailTrailers(this) || name == null || name.isEmpty()) return;
        if (name.equals(heroTrailerTitle)) return;
        heroTrailerTitle = name;
        final String title = name;
        new Thread(() -> {
            String url = TrailerPick.resolve(server, itemId, title);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || heroTrailer == null) return;
                if (!title.equals(heroTrailerTitle)) return;
                android.util.Log.i("EP_DETAIL", "trailer[" + TrailerPick.lastSource + "] for \""
                        + title + "\": " + (url.isEmpty() ? "(none)" : url));
                if (!url.isEmpty()) {
                    // 常驻小字：来源 + 主机名，截图就能看出是哪条在播
                    String host = TrailerPick.hostOf(url);
                    showTrailerSource("预告 · " + TrailerPick.lastSource
                            + (host.isEmpty() ? "" : " · " + host));
                } else {
                    showTrailerSource("");
                }
                if (url.isEmpty()) return;
                heroTrailer.setMuted(false);     // detail page plays with sound, like the carousel
                String id = HeroPager.youtubeIdOf(url);
                if (!id.isEmpty()) heroTrailer.playYouTube(id);
                else heroTrailer.play(url, "");
            });
        }, "detail-trailer-lookup").start();
    }

    private void buildHero(JSONObject j,String name) {
        int w=getResources().getDisplayMetrics().widthPixels;
        int h=getResources().getDisplayMetrics().heightPixels;
        heroBottom=DetailLayout.heroHeight(w,h,Math.max(safeTop,Ui.statusBar(this)));
        // FadeImageView melts the artwork away at its bottom edge: whatever sits behind the
        // hero is what the user sees there, so it has to be the wallpaper, not a black plate.
        FrameLayout hero=new FrameLayout(this);hero.setBackgroundColor(pageTone());
        root.addView(hero,new LinearLayout.LayoutParams(-1,heroBottom));
        FadeImageView picture=new FadeImageView(this);picture.setFade(.45f);picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        hero.addView(picture,new FrameLayout.LayoutParams(-1,-1));
        GlassButton.bindScene(this,picture);
        // Prefer cinematic backdrops to episode stills. No fabricated image URLs.
        JSONObject cover=null;
        for(JSONObject art:DetailData.artwork(j))if("Backdrop".equals(art.optString("Type"))){cover=art;break;}
        if(cover==null)cover=DetailData.hero(j);
        loadImage(cover,picture,Math.min(1600,Math.max(w,720)),null);
        View tone=new View(this);tone.setBackground(detailScrim());
        hero.addView(tone,new FrameLayout.LayoutParams(-1,-1));UiStyle.protect(tone);
        // Same trailer treatment as the home carousel, matched to THIS item. The player adds
        // its own surface at the top of the stack and is pushed behind the text afterwards.
        // render() can run more than once; without this the previous player keeps its audio
        // alive while the new one takes over, which sounds like "no picture but sound".
        if (heroTrailer != null) { heroTrailer.release(); heroTrailer = null; }
        // The title guard in startHeroTrailer() must not swallow the restart: a second render
        // (Continue Watching opens the series, then selects the episode) would otherwise end up
        // with a released player and no new clip.
        heroTrailerTitle = "";
        heroTrailer=new TrailerPlayer(this,hero);
        heroTrailer.setCoverView(picture);   // the opaque cover hides the surface beneath
        /*
         * Same soft seam as the home carousel: without it the video ends on a hard black line
         * where the hero meets the page. Bottom is the page colour, middle is half transparent
         * so the picture still shows through, top is transparent.
         */
        View heroSeam=new View(this);
        int page=pageTone();
        heroSeam.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{page, (page & 0x00FFFFFF) | 0x99000000, page & 0x00FFFFFF}));
        hero.addView(heroSeam,new FrameLayout.LayoutParams(-1,dp(120),Gravity.BOTTOM));
        LinearLayout titleBox=column();FrameLayout.LayoutParams tp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        int heroSide=Math.max(dp(18),(w-Math.min(DetailLayout.bodyWidth(w),LayoutConfig.contentMaxWidth(this)))/2);
        tp.leftMargin=heroSide;tp.rightMargin=heroSide;tp.bottomMargin=dp(16);
        hero.addView(titleBox,tp);
        JSONObject logo=DetailData.logo(j);
        ImageView wordmark=new ImageView(this);wordmark.setScaleType(ImageView.ScaleType.FIT_START);
        wordmark.setVisibility(View.GONE);
        titleBox.addView(wordmark,new LinearLayout.LayoutParams(Math.min(DetailLayout.logoWidth(w),dp(290)),Math.min(DetailLayout.logoHeight(w,h),dp(82))));
        TextView title=text(name,25,true,"detail.title");title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(title,marginTop(8));
        if(logo!=null){
            heroLogoWidth=Math.min(900,DetailLayout.logoWidth(w));
            // Remember the exact url this page loads: the player requests the same string and the
            // bitmap comes straight out of ImgLoader's memory cache instead of the network.
            heroLogoUrl=EmbyApi.imageUrl(server,logo.optString("ItemId",itemId),logo.optString("Type","Logo"),
                    logo.optString("Tag",""),heroLogoWidth,logo.optInt("Index",0));
            TitleArt.remember(server==null?"":server.id,itemId,heroLogoUrl,heroLogoWidth);
        }
        if(logo!=null)loadImage(logo,wordmark,Math.min(900,DetailLayout.logoWidth(w)),new ImgLoader.Cb(){
            public void ok(android.graphics.Bitmap b){wordmark.setVisibility(View.VISIBLE);title.setVisibility(View.GONE);}
            public void fail(){wordmark.setVisibility(View.GONE);title.setVisibility(View.VISIBLE);}
        });
    }
    /**
     * Top-to-bottom scrim. The last stops return to fully transparent so the artwork melts
     * into the page instead of stopping on a black band; with a wallpaper behind, that band
     * used to read as a solid black bar right under the logo.
     */
    private GradientDrawable detailScrim(){
        int steps=17;
        int[] colors=new int[steps];
        for(int i=0;i<steps;i++){
            float t=i/(float)(steps-1);
            float alpha=DetailLayout.scrimAlpha(t);
            if(t>.62f)alpha*=Math.max(0f,(1f-t)/.38f);
            colors[i]=Ui.alpha(Ui.BG,alpha);
        }
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,colors);
    }
    private void buildPlayback(LinearLayout content,String name) {
        buildPreselectCard(content);

        LinearLayout head=row();head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout play=row();play.setGravity(Gravity.CENTER);play.setPadding(dp(18),dp(10),dp(18),dp(10));
        int ink=contrast(Ui.ACCENT);
        play.setBackground(detailRipple(Ui.ACCENT,ink,99));UiStyle.protect(play);
        ImageView glyph=new ImageView(this);glyph.setImageDrawable(new PlayerIcons(this,PlayerIcons.PLAY,ink,1.7f,20));
        play.addView(glyph,new LinearLayout.LayoutParams(dp(20),dp(20)));
        playLabel=text("播放",15,true,"detail.body");playLabel.setTypeface(UiStyle.typeface(this,true));
        playLabel.setTextColor(ink);playLabel.setGravity(Gravity.CENTER);playLabel.setMaxLines(1);
        playLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp=new LinearLayout.LayoutParams(-2,-2);labelLp.leftMargin=dp(8);play.addView(playLabel,labelLp);
        playButton=play;play.setMinimumHeight(dp(48));play.setFocusable(true);
        play.setOnClickListener(v->startDetailPlayback(name,false));
        head.addView(play,new LinearLayout.LayoutParams(0,-2,1f));
        TextView download=text("下载",14,true,"detail.body");
        download.setGravity(Gravity.CENTER);download.setPadding(dp(18),dp(10),dp(18),dp(10));
        download.setMinimumHeight(dp(48));download.setBackground(detailRipple(Ui.CARD,Ui.TEXT,99));
        boolean episodic="Series".equals(itemType)||"Season".equals(itemType)||"Episode".equals(itemType);
        download.setContentDescription(episodic?"单击下载本集，长按选择下载集数":"下载完整影片");
        download.setOnClickListener(v->startPlaybackDownload(name));
        if(episodic)download.setOnLongClickListener(v->{startEpisodeDownloads();return true;});
        LinearLayout.LayoutParams downloadLp=new LinearLayout.LayoutParams(-2,-2);downloadLp.leftMargin=dp(10);
        head.addView(download,downloadLp);

        content.addView(head,marginTop(16));
        if(episodic){
            TextView hint=text("单击下载本集 · 长按选择集数",11,false,"detail.caption");
            hint.setTextColor(Ui.TEXT_DIM);content.addView(hint,marginTop(6));
        }

        LinearLayout actions=row();
        LinearLayout fav=detailShortcut("收藏",new DetailIcons(DetailIcons.HEART,Ui.TEXT),this::toggleFav);
        favGlyph=shortcutGlyph(fav);favLabel=(TextView)fav.getChildAt(1);
        LinearLayout watched=detailShortcut("已观看",new DetailIcons(DetailIcons.CHECK,Ui.TEXT),this::togglePlayed);
        watchedGlyph=shortcutGlyph(watched);watchedLabel=(TextView)watched.getChildAt(1);
        LinearLayout audio=detailShortcut("音轨",new PlayerIcons(this,PlayerIcons.AUDIO,Ui.TEXT,1.75f,20),this::showAudio);
        boolean following=item!=null&&new TrackingStore(this).contains(server.id,item);
        LinearLayout follow=detailShortcut(following?"已追更":"追更",new DetailIcons(following?DetailIcons.BELL_FILL:DetailIcons.BELL,following?Ui.ACCENT:Ui.TEXT),()->{
            if(item==null)return;
            boolean on=new TrackingStore(this).toggle(server.id,item);
            if(followLabel!=null)followLabel.setText(on?"已追更":"追更");
            if(followGlyph!=null)followGlyph.setImageDrawable(new DetailIcons(on?DetailIcons.BELL_FILL:DetailIcons.BELL,on?Ui.ACCENT:Ui.TEXT));
            toast(on?"已加入追更":"已取消追更");
        });
        followGlyph=shortcutGlyph(follow);followLabel=(TextView)follow.getChildAt(1);
        for(LinearLayout action:new LinearLayout[]{fav,follow,watched,audio})actions.addView(action,new LinearLayout.LayoutParams(0,-2,1));
        content.addView(actions,marginTop(14));updateToggles();updatePlayLabel();
    }

    // ------------------------------------------------ 播放前预选（版本 / 音轨）

    /** 在播放按钮上方插入「版本 + 音轨」预选卡片；整体是一块玻璃，两行折叠选择器。 */
    private void buildPreselectCard(LinearLayout content) {
        if (preselectCard != null) {
            content.removeView(preselectCard);
            preselectCard = null;
        }
        preselectCard = column();
        preselectCard.setBackground(Ui.roundStroke(Ui.alpha(Ui.CARD, 0.94f), dp(18),
                Math.max(1, dp(0.8f)), Ui.alpha(Ui.TEXT, 0.10f)));
        preselectCard.setClipToOutline(true);

        // ---- 版本行
        versionBox = column();
        LinearLayout vRow = preselectRow();
        ImageView vIcon = new ImageView(this);
        vIcon.setImageDrawable(new PlayerIcons(this, PlayerIcons.FILM, Ui.TEXT, 1.7f, 20));
        vRow.addView(vIcon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout vText = column();
        versionTitle = text("", 14f, true, "detail.body");
        versionTitle.setMaxLines(1);
        versionTitle.setEllipsize(TextUtils.TruncateAt.END);
        versionSubtitle = text("", 12f, false, "detail.caption");
        versionSubtitle.setTextColor(Ui.TEXT_DIM);
        versionSubtitle.setMaxLines(1);
        versionSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        vText.addView(versionTitle, new LinearLayout.LayoutParams(-1, -2));
        vText.addView(versionSubtitle, marginTop(2));
        LinearLayout.LayoutParams vtlp = new LinearLayout.LayoutParams(0, -2, 1f);
        vtlp.leftMargin = dp(14);
        vRow.addView(vText, vtlp);
        versionArrow = text("▾", 10f, false, "detail.caption");
        versionArrow.setTextColor(Ui.TEXT_MUTE);
        versionArrow.setGravity(Gravity.CENTER);
        vRow.addView(versionArrow, new LinearLayout.LayoutParams(dp(22), dp(24)));
        versionBox.addView(vRow, new LinearLayout.LayoutParams(-1, -2));
        versionList = column();
        versionList.setVisibility(View.GONE);
        versionBox.addView(versionList, new LinearLayout.LayoutParams(-1, -2));
        vRow.setOnClickListener(v -> {
            if (mediaSources.size() <= 1) return;
            versionExpanded = !versionExpanded;
            if (versionExpanded) audioExpanded = false;
            refreshPreselect();
        });
        vRow.setFocusable(true);
        UiStyle.protect(versionBox);
        preselectCard.addView(versionBox, new LinearLayout.LayoutParams(-1, -2));

        // 分隔线：从文字左侧起，不横穿图标
        View divider = new View(this);
        divider.setBackgroundColor(Ui.alpha(Ui.TEXT, 0.07f));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f)));
        dlp.leftMargin = dp(52);
        preselectCard.addView(divider, dlp);

        // ---- 音轨行
        audioBox = column();
        LinearLayout aRow = preselectRow();
        ImageView aIcon = new ImageView(this);
        aIcon.setImageDrawable(new PlayerIcons(this, PlayerIcons.AUDIO, Ui.TEXT, 1.7f, 20));
        aRow.addView(aIcon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        audioLabel = text("音轨", 14f, false, "detail.body");
        audioLabel.setMaxLines(1);
        audioLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, -2, 1f);
        alp.leftMargin = dp(14);
        aRow.addView(audioLabel, alp);
        audioArrow = text("▾", 10f, false, "detail.caption");
        audioArrow.setTextColor(Ui.TEXT_MUTE);
        audioArrow.setGravity(Gravity.CENTER);
        aRow.addView(audioArrow, new LinearLayout.LayoutParams(dp(22), dp(24)));
        audioBox.addView(aRow, new LinearLayout.LayoutParams(-1, -2));
        audioList = column();
        audioList.setVisibility(View.GONE);
        audioBox.addView(audioList, new LinearLayout.LayoutParams(-1, -2));
        aRow.setOnClickListener(v -> {
            if (audioStreams.size() <= 1) return;
            audioExpanded = !audioExpanded;
            if (audioExpanded) versionExpanded = false;
            refreshPreselect();
        });
        aRow.setFocusable(true);
        UiStyle.protect(audioBox);
        preselectCard.addView(audioBox, new LinearLayout.LayoutParams(-1, -2));

        content.addView(preselectCard, marginTop(16));
        bindPreselect(playableItem());
    }

    /** 两行预选选择器共用的行容器：等高、左右留白、按压缩放反馈。 */
    private LinearLayout preselectRow() {
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(58));
        row.setPadding(dp(16), dp(10), dp(12), dp(10));
        row.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Ui.alpha(Ui.TEXT, 0.08f)),
                Ui.round(android.graphics.Color.TRANSPARENT, dp(18)),
                Ui.round(android.graphics.Color.WHITE, dp(18))));
        return row;
    }

    /** 绑定某个媒体条目的版本与音轨；条目没有 MediaSources 时后台补一次 PlaybackInfo。 */
    private void bindPreselect(JSONObject media) {
        if (preselectCard == null || media == null) return;
        preselectItemId = media.optString("Id", "");
        mediaSources.clear();
        selectedSource = 0;
        selectedAudio = -1;
        versionExpanded = false;
        audioExpanded = false;

        JSONArray sources = media.optJSONArray("MediaSources");
        if (sources == null) sources = media.optJSONArray("Sources");
        if (sources != null) {
            for (int i = 0; i < sources.length(); i++) {
                JSONObject o = sources.optJSONObject(i);
                if (o != null) mediaSources.add(o);
            }
        }
        rebuildAudioStreams();
        refreshPreselect();
        if (mediaSources.isEmpty()) fetchSourcesAsync(preselectItemId);
    }

    /**
     * 有些服务器的列表接口不带 MediaSources，这里单独问一次 PlaybackInfo。
     * 只在详情页停留期间有效，不写入任何状态。
     */
    private void fetchSourcesAsync(final String targetId) {
        if (targetId == null || targetId.isEmpty()) return;
        final int token = loadToken;
        final Server target = server;
        new Thread(() -> {
            JSONObject response = null;
            try { response = EmbyApi.playbackInfo(target, targetId, ""); } catch (Throwable ignored) {}
            JSONObject json = response == null ? null : response.optJSONObject("json");
            JSONArray arr = json == null ? null : json.optJSONArray("MediaSources");
            final java.util.List<JSONObject> found = new java.util.ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) found.add(o);
                }
            }
            ui.post(() -> {
                if (!active(token) || !targetId.equals(preselectItemId) || found.isEmpty()) return;
                mediaSources.clear();
                mediaSources.addAll(found);
                selectedSource = 0;
                selectedAudio = -1;
                rebuildAudioStreams();
                refreshPreselect();
            });
        }, "detail-sources").start();
    }

    private void rebuildAudioStreams() {
        audioStreams.clear();
        JSONObject src = currentSource();
        if (src == null) return;
        JSONArray streams = src.optJSONArray("MediaStreams");
        if (streams == null) return;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject st = streams.optJSONObject(i);
            if (st != null && "Audio".equalsIgnoreCase(st.optString("Type", ""))) audioStreams.add(st);
        }
        // 默认音轨优先，其次第一条
        selectedAudio = -1;
        for (int i = 0; i < audioStreams.size(); i++) {
            if (audioStreams.get(i).optBoolean("IsDefault", false)) { selectedAudio = i; break; }
        }
        if (selectedAudio < 0 && !audioStreams.isEmpty()) selectedAudio = 0;
    }

    private JSONObject currentSource() {
        if (mediaSources.isEmpty()) return null;
        int at = Math.max(0, Math.min(mediaSources.size() - 1, selectedSource));
        return mediaSources.get(at);
    }

    private JSONObject currentAudioStream() {
        if (audioStreams.isEmpty()) return null;
        int at = Math.max(0, Math.min(audioStreams.size() - 1, selectedAudio));
        return audioStreams.get(at);
    }

    /** 预选版本对应的 MediaSourceId；空串表示让服务器挑默认版本。 */
    private String preselectSourceId() {
        JSONObject src = currentSource();
        if (src == null) return "";
        String id = src.optString("Id", "");
        // 只有一个版本时交回默认逻辑，避免个别服务器对空 Id 处理不一致
        return mediaSources.size() > 1 ? id : "";
    }

    /** 预选音轨的 MediaStream.Index；-1 表示沿用记忆/默认。 */
    private int preselectAudioIndex() {
        JSONObject st = currentAudioStream();
        if (st == null) return -1;
        if (audioStreams.size() <= 1) return -1;
        return st.optInt("Index", -1);
    }

    private void selectSource(int index) {
        if (index < 0 || index >= mediaSources.size()) return;
        selectedSource = index;
        rebuildAudioStreams();
        versionExpanded = false;
        refreshPreselect();
        updatePlayLabel();
    }

    private void selectAudio(int index) {
        if (index < 0 || index >= audioStreams.size()) return;
        selectedAudio = index;
        audioExpanded = false;
        refreshPreselect();
    }

    /** 这一版是不是杜比视界片源（Hills 也会在版本列表里标出来）。 */
    private boolean isDvSource(JSONObject src) {
        if (src == null) return false;
        String range = src.optString("VideoRange", "").toUpperCase(java.util.Locale.US);
        if (range.contains("DOLBYVISION") || range.contains("DOVI")) return true;
        JSONArray streams = src.optJSONArray("MediaStreams");
        if (streams == null) return false;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject st = streams.optJSONObject(i);
            if (st == null) continue;
            if (st.optString("VideoRangeType", "").toUpperCase(java.util.Locale.US).contains("DOVI")) return true;
            String text = (st.optString("DisplayTitle", "") + " " + st.optString("Title", ""))
                    .toLowerCase(java.util.Locale.US);
            if (text.contains("dolby vision")) return true;
        }
        return false;
    }

    /** 版本摘要：分辨率 + 编码 + 体积 + 码率（与常见客户端一致）。 */
    private String sourceSummary(JSONObject src) {
        if (src == null) return "";
        StringBuilder b = new StringBuilder();
        if (isDvSource(src)) b.append("DV ");
        int height = src.optInt("Height", 0);
        if (height >= 2000) b.append("4K");
        else if (height > 0) b.append(height).append("p");
        String codec = src.optString("VideoCodec", "").toUpperCase(java.util.Locale.US);
        if (!codec.isEmpty()) {
            if (b.length() > 0) b.append(' ');
            b.append(codec);
        }
        long size = src.optLong("Size", 0);
        if (size > 0) {
            if (b.length() > 0) b.append(" / ");
            b.append(String.format(java.util.Locale.US, "%.1f GB", size / 1_073_741_824f));
        }
        long bitrate = src.optLong("Bitrate", 0);
        if (bitrate > 0) {
            if (b.length() > 0) b.append(" / ");
            b.append(String.format(java.util.Locale.US, "%.1f Mbps", bitrate / 1_000_000f));
        }
        if (b.length() == 0) {
            String container = src.optString("Container", "").toUpperCase(java.util.Locale.US);
            b.append(container.isEmpty() ? "版本" : container);
        }
        return b.toString();
    }

    /** 版本主标题：优先服务器给的 Name，太长/异常时退回「4K / 1080p · 版本 N」。 */
    private String sourceHeading(JSONObject src, int index) {
        String name = src == null ? "" : src.optString("Name", "").trim();
        if (!name.isEmpty() && name.length() <= 42 && !name.contains("://")) return name;
        String res = "";
        int height = src == null ? 0 : src.optInt("Height", 0);
        if (height >= 2000) res = "4K";
        else if (height > 0) res = height + "p";
        return res.isEmpty() ? "版本 " + (index + 1) : res + " · 版本 " + (index + 1);
    }

    private String audioSummary(JSONObject stream) {
        if (stream == null) return "音轨（服务器未返回）";
        String display = stream.optString("DisplayTitle", "").trim();
        boolean isDefault = stream.optBoolean("IsDefault", false);
        if (!display.isEmpty()) return isDefault ? display + "（默认）" : display;
        String lang = stream.optString("Language", "").trim();
        String codec = stream.optString("Codec", "").toUpperCase(java.util.Locale.US);
        String layout = stream.optString("ChannelLayout", "").trim();
        StringBuilder b = new StringBuilder();
        if (!lang.isEmpty()) b.append(lang);
        if (!codec.isEmpty()) { if (b.length() > 0) b.append(' '); b.append(codec); }
        if (!layout.isEmpty()) { if (b.length() > 0) b.append(' '); b.append(layout); }
        return b.length() == 0 ? "音轨" : b.toString();
    }

    /** 刷新两行摘要与展开列表。 */
    private void refreshPreselect() {
        if (preselectCard == null) return;
        boolean hasSource = !mediaSources.isEmpty();
        preselectCard.setVisibility(hasSource ? View.VISIBLE : View.GONE);
        if (!hasSource) return;

        JSONObject src = currentSource();
        if (versionTitle != null) versionTitle.setText(sourceHeading(src, selectedSource));
        if (versionSubtitle != null) {
            String summary = sourceSummary(src);
            if (mediaSources.size() > 1) summary += " · " + mediaSources.size() + " 个版本";
            versionSubtitle.setText(summary);
        }
        if (versionArrow != null) {
            versionArrow.setText(versionExpanded ? "▴" : "▾");
            versionArrow.setVisibility(mediaSources.size() > 1 ? View.VISIBLE : View.INVISIBLE);
        }

        if (audioLabel != null) {
            audioLabel.setText(audioSummary(currentAudioStream()));
            audioLabel.setTextColor(Ui.TEXT);
        }
        if (audioArrow != null) {
            audioArrow.setText(audioExpanded ? "▴" : "▾");
            audioArrow.setVisibility(audioStreams.size() > 1 ? View.VISIBLE : View.INVISIBLE);
        }
        if (audioBox != null) {
            // 只有一个音轨时只读：文字保持清晰，不置灰成"不可用"的样子
            boolean clickable = audioStreams.size() > 1;
            if (!clickable) audioExpanded = false;
        }
        if (versionBox != null && mediaSources.size() <= 1) versionExpanded = false;

        if (versionList != null) {
            versionList.removeAllViews();
            versionList.setVisibility(versionExpanded ? View.VISIBLE : View.GONE);
            for (int i = 0; i < mediaSources.size(); i++) {
                final int index = i;
                JSONObject s = mediaSources.get(i);
                boolean on = i == selectedSource;
                LinearLayout row = column();
                row.setPadding(dp(16), dp(10), dp(14), dp(10));
                row.setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(Ui.alpha(Ui.TEXT, 0.10f)),
                        Ui.round(on ? Ui.alpha(Ui.ACCENT, 0.12f) : android.graphics.Color.TRANSPARENT, dp(10)),
                        Ui.round(android.graphics.Color.WHITE, dp(10))));
                LinearLayout line = row();
                line.setGravity(Gravity.CENTER_VERTICAL);
                ImageView check = new ImageView(this);
                check.setImageDrawable(new DetailIcons(DetailIcons.CHECK, on ? Ui.ACCENT : Ui.TEXT_MUTE));
                check.setAlpha(on ? 1f : 0f);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(18), dp(18));
                clp.rightMargin = dp(10);
                line.addView(check, clp);
                LinearLayout texts = column();
                line.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
                TextView title = text(sourceHeading(s, i), 13.5f, true, "detail.body");
                title.setTextColor(on ? Ui.ACCENT : Ui.TEXT);
                title.setMaxLines(2);
                texts.addView(title, new LinearLayout.LayoutParams(-1, -2));
                TextView sub = text(sourceSummary(s), 11.5f, false, "detail.caption");
                sub.setTextColor(Ui.TEXT_DIM);
                sub.setMaxLines(2);
                texts.addView(sub, marginTop(3));
                row.addView(line, new LinearLayout.LayoutParams(-1, -2));
                row.setOnClickListener(v -> selectSource(index));
                UiStyle.protect(row);
                versionList.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            UiStyle.applyTree(versionList, "detail");
        }

        if (audioList != null) {
            audioList.removeAllViews();
            audioList.setVisibility(audioExpanded ? View.VISIBLE : View.GONE);
            for (int i = 0; i < audioStreams.size(); i++) {
                final int index = i;
                JSONObject st = audioStreams.get(i);
                boolean on = i == selectedAudio;
                LinearLayout row = row();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(11), dp(14), dp(11));
                row.setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(Ui.alpha(Ui.TEXT, 0.10f)),
                        Ui.round(on ? Ui.alpha(Ui.ACCENT, 0.12f) : android.graphics.Color.TRANSPARENT, dp(10)),
                        Ui.round(android.graphics.Color.WHITE, dp(10))));
                ImageView check = new ImageView(this);
                check.setImageDrawable(new DetailIcons(DetailIcons.CHECK, on ? Ui.ACCENT : Ui.TEXT_MUTE));
                check.setAlpha(on ? 1f : 0f);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(18), dp(18));
                clp.rightMargin = dp(10);
                row.addView(check, clp);
                TextView label = text(audioSummary(st), 13.5f, false, "detail.body");
                label.setTextColor(on ? Ui.ACCENT : Ui.TEXT);
                label.setMaxLines(2);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
                row.setOnClickListener(v -> selectAudio(index));
                UiStyle.protect(row);
                audioList.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            UiStyle.applyTree(audioList, "detail");
        }
    }

    private LinearLayout detailShortcut(String label,android.graphics.drawable.Drawable drawable,Runnable click) {
        LinearLayout cell=column();cell.setGravity(Gravity.CENTER_HORIZONTAL);cell.setPadding(dp(2),dp(4),dp(2),dp(4));
        FrameLayout tile=new FrameLayout(this);glass(tile,13f);
        ImageView glyph=new ImageView(this);glyph.setImageDrawable(drawable);
        tile.addView(glyph,new FrameLayout.LayoutParams(dp(21),dp(21),Gravity.CENTER));cell.addView(tile,new LinearLayout.LayoutParams(dp(42),dp(42)));
        TextView name=text(label,11,false,"detail.caption");name.setGravity(Gravity.CENTER);name.setTextColor(Ui.TEXT);name.setMaxLines(2);cell.addView(name,marginTop(6));
        cell.setOnClickListener(v->click.run());cell.setFocusable(true);UiStyle.protect(cell);
        return cell;
    }
    private ImageView shortcutGlyph(LinearLayout cell){return (ImageView)((FrameLayout)cell.getChildAt(0)).getChildAt(0);}
    private RippleDrawable detailRipple(int base,int ink,int radius){
        return new RippleDrawable(ColorStateList.valueOf(Ui.alpha(ink,.15f)),Ui.round(base,dp(radius)),null);
    }
    /** Dark glass plus the white film, fading in between two stops of the view's height. */
    private android.graphics.drawable.Drawable frostStack(float from,float to){
        return new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                new FadeDrawable(sheetScrim(),from,to),new FadeDrawable(sheetTone(),from,to)});
    }
    /** The same pair at full strength - used where the surface continues past the artwork. */
    private android.graphics.drawable.Drawable frostSolid(){
        return new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                new android.graphics.drawable.ColorDrawable(Ui.alpha(Ui.BG,.72f)),
                new android.graphics.drawable.ColorDrawable(sheetTone())});
    }
    /** Linear fade from clear to a colour, with movable stops (GradientDrawable cannot do this). */
    private static final class FadeDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint=new android.graphics.Paint();
        private final android.graphics.Rect bounds=new android.graphics.Rect();
        private final int color;
        private float from,to;

        FadeDrawable(int color,float from,float to){this.color=color;this.from=from;this.to=to;}

        void setStops(float from,float to){
            this.from=from;this.to=to;bounds.setEmpty();invalidateSelf();
        }
        public void draw(android.graphics.Canvas canvas){
            android.graphics.Rect now=getBounds();
            if(!bounds.equals(now)){
                bounds.set(now);
                int clear=color&0x00FFFFFF;
                paint.setShader(new android.graphics.LinearGradient(0,bounds.top,
                        0,bounds.top+Math.max(1,bounds.height()),
                        new int[]{clear,clear,color,color},
                        new float[]{0f,Math.max(0f,from),Math.max(0f,to),1f},
                        android.graphics.Shader.TileMode.CLAMP));
            }
            if(bounds.width()<=0||bounds.height()<=0)return;
            canvas.drawRect(bounds,paint);
        }
        public void setAlpha(int alpha){}
        public void setColorFilter(android.graphics.ColorFilter filter){paint.setColorFilter(filter);}
        public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }

    /** Frost under a ripple: near-solid dark glass first, a thin white film on top. */
    private RippleDrawable frostRipple(int ink,int radius){
        android.graphics.drawable.LayerDrawable layers=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                Ui.round(Ui.alpha(Ui.BG,.94f),dp(radius)),
                Ui.round(Ui.alpha(0xFFFFFFFF,.10f),dp(radius))});
        return new RippleDrawable(ColorStateList.valueOf(Ui.alpha(ink,.14f)),layers,null);
    }
    private JSONObject playableItem(){return isEpisodeCollection()?selectedEpisode:item;}
    private long detailResumeTicks(JSONObject media){
        if(selectedResource!=null&&(!server.id.equals(selectedResource.server.id)
                ||selectedResource.item.optJSONObject("UserData")!=null))
            return DetailPresentation.ticks(selectedResource.item);
        return DetailPresentation.ticks(media);
    }
    private boolean awaitingChosenResource(){return !wantedResourceKey.isEmpty()&&selectedResource==null;}
    private void updatePlayLabel(){
        if(playLabel==null||playButton==null)return;
        JSONObject media=playableItem();long ticks=detailResumeTicks(media);
        String code=media!=null&&"Episode".equals(media.optString("Type"))?DetailPresentation.episodeCode(media):"";
        String action=ticks>0?"继续播放":"播放";
        if(!code.isEmpty())action+="  "+code;
        else if(media==null&&isEpisodeCollection())action="请先选集";
        if(ticks>0)action+="  "+DetailPresentation.stamp(ticks);
        if(awaitingChosenResource())action=resourcePending>0?"正在确认所选片源…":"请重新选择片源";
        playLabel.setText(action);playButton.setContentDescription(action);
        boolean ready=media!=null&&!awaitingChosenResource();
        playButton.setEnabled(ready);playButton.setAlpha(ready?1f:.62f);
    }
    private void startDetailPlayback(String name,boolean fromStart) {
        if(item==null){toast("详情尚未加载");return;}
        JSONObject media=playableItem();if(media==null){toast("请先选择一集");return;}
        if(awaitingChosenResource()){toast("请先确认要播放的片源");return;}
        DetailResourceLookup.Entry choice=selectedResource;
        String localId=mediaId(media);if(localId.isEmpty())return;
        Server target=choice==null?server:choice.server;
        String targetId=choice==null?localId:choice.itemId;
        // 本机版本走详情页预选；跨服片源用它自己的 sourceId
        String sourceId=choice==null?preselectSourceId():choice.sourceId;
        int audioIndex=choice==null?preselectAudioIndex():-1;
        String mediaName=DetailData.name(media,name);
        long resume=fromStart?0:detailResumeTicks(media);
        Server route=DetailResourceLookup.playbackAccount(target);
        stopHeroTrailer();   // never let the preview keep playing over the episode
        Playback.start(this,route,targetId,mediaName,resume,sourceId,audioIndex);
    }
    private void startPlaybackDownload(String name){
        JSONObject media=playableItem();
        if(media==null||awaitingChosenResource()){toast("请先选择要播放的一集和片源");return;}
        DetailResourceLookup.Entry choice=selectedResource;
        Server target=choice==null?server:choice.server;
        String targetId=choice==null?mediaId(media):choice.itemId;
        String sourceId=choice==null?preselectSourceId():choice.sourceId;
        String mediaName=DetailData.name(media,name);
        if(target==null||targetId.isEmpty())return;
        JSONObject downloadItem=choice==null?media:choice.item;
        JSONObject downloadSeries=choice==null||target.id.equals(server.id)?("Series".equals(itemType)?item:resourceSeries):null;
        JSONObject downloadDisplay=DownloadLibrary.describe(target,downloadItem,downloadSeries);
        android.app.AlertDialog confirm=new android.app.AlertDialog.Builder(this,Ui.alertTheme(this))
                .setTitle("下载完整"+("Episode".equals(media.optString("Type"))?"本集":"影片"))
                .setMessage("通过播放流下载“"+mediaName+"”。任务会在后台读取完整内容，可在下载管理或通知中暂停。")
                .setNeutralButton("下载管理",(d,w)->startActivity(new Intent(this,DownloadsActivity.class)))
                .setNegativeButton("取消",null).setPositiveButton("下载",(d,w)->{
                    stopHeroTrailer();
                    if(PlaybackDownloadService.enqueue(this,target,targetId,sourceId,mediaName,downloadDisplay)){
                        toast("已加入下载队列");startActivity(new Intent(this,DownloadsActivity.class));
                    }else toast("无法启动下载，请检查后台运行权限");
                }).show();GlassButton.styleDialog(confirm);
    }
    private void closeDownloadPicker(){
        ++downloadPickerToken;
        if(downloadEpisodeLoader!=null){downloadEpisodeLoader.interrupt();downloadEpisodeLoader=null;}
        if(downloadPicker!=null){downloadPicker.dismiss();downloadPicker=null;}
    }
    private void startEpisodeDownloads(){
        if(item==null||awaitingChosenResource()){toast("请先确认剧集和片源");return;}
        DetailResourceLookup.Entry choice=selectedResource;
        JSONObject media=playableItem();
        Server target=Server.fromJson((choice==null?server:choice.server).toJson());
        JSONObject seed=choice!=null?choice.item:"Series".equals(itemType)?item:media==null?item:media;
        JSONObject series=choice==null||target.id.equals(server.id)?("Series".equals(itemType)?item:resourceSeries):null;
        String selectedId=choice!=null?choice.itemId:mediaId(media);
        String sourceId=choice!=null?choice.sourceId:preselectSourceId();
        closeDownloadPicker();final int token=downloadPickerToken,page=loadToken;
        AlertDialog loading=new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle("选择下载集数")
                .setMessage("正在获取全部季的集数…").setNegativeButton("取消",(d,w)->closeDownloadPicker()).create();
        loading.setOnCancelListener(d->closeDownloadPicker());downloadPicker=loading;loading.show();GlassButton.styleDialog(loading);
        downloadEpisodeLoader=new Thread(()->{
            try{
                DownloadEpisodes catalog=DownloadEpisodes.load(target,seed,series,selectedId,sourceId);
                ui.post(()->{
                    if(!active(page)||token!=downloadPickerToken)return;
                    downloadEpisodeLoader=null;loading.dismiss();showDownloadPicker(catalog);
                });
            }catch(Exception error){ui.post(()->{
                if(!active(page)||token!=downloadPickerToken)return;
                closeDownloadPicker();toast(error.getMessage()==null?"剧集加载失败，请重试":error.getMessage());
            });}
        },"download-episode-list");downloadEpisodeLoader.start();
    }
    private void showDownloadPicker(DownloadEpisodes catalog){
        boolean[] checked=catalog.initialSelection();
        LinearLayout title=column();title.setPadding(dp(24),dp(20),dp(24),dp(10));
        title.addView(text("选择下载集数",20,true,"detail.title"));
        TextView context=text(catalog.title()+" · "+ServerLabels.displayName(catalog.server)+"\n全部季，共 "+checked.length+" 集",12,false,"detail.caption");
        title.addView(context,marginTop(6));
        AlertDialog picker=new AlertDialog.Builder(this,Ui.alertTheme(this)).setCustomTitle(title)
                .setMultiChoiceItems(catalog.labels(),checked,(dialog,which,on)->{checked[which]=on;updateDownloadSelection((AlertDialog)dialog,checked);})
                .setNeutralButton("全选",null).setNegativeButton("取消",null).setPositiveButton("下载",null).create();
        downloadPicker=picker;picker.show();GlassButton.styleDialog(picker);updateDownloadSelection(picker,checked);
        picker.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            boolean all=selectedDownloadCount(checked)<checked.length;
            for(int i=0;i<checked.length;i++){checked[i]=all;picker.getListView().setItemChecked(i,all);}
            updateDownloadSelection(picker,checked);
        });
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            List<PlaybackDownloads.Request> requests=catalog.requests(checked);if(requests.isEmpty())return;
            picker.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            picker.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
            picker.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);picker.setCancelable(false);
            picker.getListView().setEnabled(false);
            new Thread(()->{
                boolean added=PlaybackDownloadService.enqueueBatch(getApplicationContext(),catalog.server,requests);
                ui.post(()->{
                    if(downloadPicker!=picker||dead||isFinishing()||isDestroyed())return;
                    if(added){closeDownloadPicker();stopHeroTrailer();toast("已将 "+requests.size()+" 集加入下载队列");startActivity(new Intent(this,DownloadsActivity.class));}
                    else{
                        picker.setCancelable(true);picker.getListView().setEnabled(true);picker.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                        updateDownloadSelection(picker,checked);toast("无法启动下载，请检查后台运行权限");
                    }
                });
            },"download-selection-submit").start();
        });
    }
    private static int selectedDownloadCount(boolean[] checked){int count=0;for(boolean on:checked)if(on)count++;return count;}
    private void updateDownloadSelection(AlertDialog picker,boolean[] checked){
        int count=selectedDownloadCount(checked);
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setText("下载（"+count+" 集）");
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(count>0);
        picker.getButton(AlertDialog.BUTTON_NEUTRAL).setText(count==checked.length?"取消全选":"全选");
        picker.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
    }
    private void buildOverview(LinearLayout content,JSONObject j) {
        String overview=j==null?"":j.optString("Overview","").trim();if(overview.isEmpty())return;
        TextView o=text(overview,14,false,"detail.body");o.setTextColor(Ui.TEXT);o.setLineSpacing(dp(1),1.08f);
        o.setMaxLines(3);o.setEllipsize(TextUtils.TruncateAt.END);o.setOnClickListener(v->{boolean more=o.getMaxLines()==3;o.setMaxLines(more?Integer.MAX_VALUE:3);o.setEllipsize(more?null:TextUtils.TruncateAt.END);});
        o.setContentDescription("剧情简介，点击展开或收起");content.addView(o,marginTop(16));
    }
    private void buildResources() {
        LinearLayout head=row();head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name=text("资源",18,true,"detail.title");head.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        FrameLayout more=iconButton(PlayerIcons.MORE,"资源排序与全部片源",this::openResourceSheet);
        head.addView(more,new LinearLayout.LayoutParams(dp(48),dp(44)));resources.addView(head,marginTop(20));
        resourceStatus=text("",12,false,"detail.caption");resourceStatus.setTextColor(Ui.TEXT);
        resources.addView(resourceStatus,marginTop(2));resourceRailSlot=column();resources.addView(resourceRailSlot,marginTop(10));
    }
    private void beginResources(JSONObject media) {
        cancelResourceWork();String next=mediaId(media);
        if(!next.equals(resourceItemId))wantedResourceKey="";
        resourceItemId=next;resourceMedia=media;selectedResource=null;resourceGroups.clear();
        resourcePending=0;resourceErrors=0;remoteResourcesStarted=false;
        if(media==null||next.isEmpty()){renderResourceViews();return;}
        resourceGroups.put(server.id,resourceEntries(server,media));
        renderResourceViews();
        boolean episode="Episode".equals(media.optString("Type"));
        String seriesId=episode?media.optString("SeriesId",""):"";
        JSONObject series=episode&&"Series".equals(itemType)?item:null;
        if(episode&&!seriesId.isEmpty()) {
            if(!seriesId.equals(mediaId(series)))series=seriesId.equals(mediaId(resourceSeries))?resourceSeries:null;
        }
        final JSONObject parent=series;
        boolean hydrate=media!=item&&(episode||DetailData.sources(media).isEmpty());
        boolean needSeries=episode&&parent==null&&!seriesId.isEmpty()&&!seriesId.equals(lastSeriesRequestId);
        if(!hydrate&&!needSeries){startRemoteResources(media,parent);return;}
        final int token=loadToken,rt=resourceToken;
        ++resourcePending;renderResourceViews();
        resourceWork.add(RESOURCE_WORKERS.submit(()->{
            JSONObject current=null,show=parent;
            if(hydrate)current=detailPayload(EmbyApi.itemDetail(server,next));
            if(needSeries&&!Thread.currentThread().isInterrupted())show=detailPayload(EmbyApi.itemDetail(server,seriesId));
            final JSONObject detail=next.equals(mediaId(current))?current:null;
            final JSONObject identity=seriesId.equals(mediaId(show))?show:parent;
            ui.post(()->{
                if(!active(token)||rt!=resourceToken)return;
                --resourcePending;
                if(needSeries&&(identity!=null||media.optJSONObject("SeriesProviderIds")!=null))lastSeriesRequestId=seriesId;
                if(identity!=null)resourceSeries=identity;
                if(hydrate&&detail==null&&resourceGroups.get(server.id).isEmpty())++resourceErrors;
                if(detail!=null){
                    resourceMedia=mergeMedia(media,detail);
                    List<DetailResourceLookup.Entry> entries=resourceEntries(server,resourceMedia);
                    if(!entries.isEmpty()||resourceGroups.get(server.id).isEmpty())resourceGroups.put(server.id,entries);
                }
                startRemoteResources(resourceMedia,identity);
            });
        }));
    }
    private void startRemoteResources(JSONObject media,JSONObject series) {
        if(remoteResourcesStarted||media==null)return;
        remoteResourcesStarted=true;
        String type=media.optString("Type","");
        if(!"Movie".equals(type)&&!"Episode".equals(type)){renderResourceViews();return;}
        final int token=loadToken,rt=resourceToken;
        for(Server target:PocketApp.store().servers()) {
            if(target.id==null||target.id.isEmpty()||resourceGroups.containsKey(target.id)||!target.signedIn()
                    ||target.userId==null||target.userId.isEmpty())continue;
            resourceGroups.put(target.id,new ArrayList<>());++resourcePending;
            resourceWork.add(RESOURCE_WORKERS.submit(()->{
                DetailResourceLookup.Result result=null;
                try {result=DetailResourceLookup.lookup(target,media,series);}catch(RuntimeException ignored){}
                final DetailResourceLookup.Result answer=result;
                ui.post(()->{
                    if(!active(token)||rt!=resourceToken)return;
                    --resourcePending;
                    if(answer==null||answer.failed)++resourceErrors;
                    if(answer!=null)resourceGroups.put(target.id,answer.entries);
                    renderResourceViews();
                });
            }));
        }
        renderResourceViews();
    }
    private void cancelResourceWork() {
        ++resourceToken;
        for(Future<?> work:resourceWork)work.cancel(true);
        resourceWork.clear();RESOURCE_WORKERS.purge();
    }
    private List<DetailResourceLookup.Entry> resourceEntries(Server account,JSONObject media) {
        Map<String,DetailResourceLookup.Entry> entries=new LinkedHashMap<>();
        for(JSONObject source:DetailData.sources(media)){
            DetailResourceLookup.Entry entry=new DetailResourceLookup.Entry(account,media,source);
            if(!entry.itemId.isEmpty()&&!entry.sourceId.isEmpty())entries.put(entry.key,entry);
        }
        return new ArrayList<>(entries.values());
    }
    private DetailResourceQuality.Sort resourceOrder() {
        if(resourceSort!=null)return resourceSort;
        try {resourceSort=DetailResourceQuality.Sort.valueOf(getPreferences(MODE_PRIVATE).getString("detail_resource_sort","ORIGINAL"));}
        catch(IllegalArgumentException ignored){resourceSort=DetailResourceQuality.Sort.ORIGINAL;}
        return resourceSort;
    }
    private List<DetailResourceLookup.Entry> sortedResources() {
        List<DetailResourceLookup.Entry> entries=new ArrayList<>();
        for(List<DetailResourceLookup.Entry> batch:resourceGroups.values())entries.addAll(batch);
        DetailResourceQuality.Sort order=resourceOrder();
        entries.sort((a,b)->DetailResourceQuality.compare(a.source,b.source,order));
        return entries;
    }
    private void syncResourceSelection() {
        selectedResource=null;
        // An explicit selection must not silently fall back while a server is refreshing.
        if(!wantedResourceKey.isEmpty()) {
            for(List<DetailResourceLookup.Entry> batch:resourceGroups.values())
                for(DetailResourceLookup.Entry entry:batch)if(entry.key.equals(wantedResourceKey)){selectedResource=entry;return;}
            return;
        }
        List<DetailResourceLookup.Entry> local=resourceGroups.get(server.id);
        if(local!=null&&!local.isEmpty())selectedResource=local.get(0);
    }
    private String resourceSummary(List<DetailResourceLookup.Entry> entries) {
        if(resourceMedia==null)return isEpisodeCollection()?"选择剧集后查看本集片源":"正在读取片源";
        String code=DetailPresentation.episodeCode(resourceMedia);
        int servers=0;for(List<DetailResourceLookup.Entry> batch:resourceGroups.values())if(!batch.isEmpty())servers++;
        String count=servers+" 台服务器 · "+entries.size()+" 个版本";
        if(resourcePending>0)count+=" · 匹配中";
        if(resourceErrors>0)count+=" · "+resourceErrors+" 台读取失败";
        return (code.isEmpty()?"":code+" · ")+count;
    }
    private void renderResourceViews() {
        if(resourceRailSlot==null||resourceStatus==null)return;
        syncResourceSelection();List<DetailResourceLookup.Entry> entries=sortedResources();
        String status=resourceSummary(entries);resourceStatus.setText(status);
        View previous=resourceRailSlot.getChildAt(0);
        int oldX=previous instanceof HorizontalScrollView?previous.getScrollX():0;
        resourceRailSlot.removeAllViews();sourceCards.clear();
        if(entries.isEmpty())resourceRailSlot.addView(note(resourceEmptyMessage()));
        else {
            int width=detailRailWidth(.61f,302);
            LinearLayout row=row();
            for(int i=0;i<entries.size();i++){
                ResourceTile card=resourceCard(entries.get(i),i,false);sourceCards.add(card);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(width,-2);
                if(i>0)lp.leftMargin=dp(11);row.addView(card.view,lp);
            }
            HorizontalScrollView rail=horizontal(row);resourceRailSlot.addView(rail);
            final int token=loadToken,rt=resourceToken;
            if(oldX>0)rail.post(()->{if(active(token)&&resourceToken==rt&&rail.getParent()==resourceRailSlot)rail.scrollTo(oldX,0);});
        }
        if(sheetRows!=null&&resourceDialog!=null)renderResourceSheet(entries,status);
        updateSources();updatePlayLabel();
    }
    private String resourceEmptyMessage(){
        if(resourceMedia==null)return isEpisodeCollection()?"先选一集，再找对应资源":"详情暂未加载";
        if(resourcePending>0)return "正在查找对应版本…";
        return resourceErrors>0?"部分服务器暂未返回资源，可从「⋯」刷新":"服务器未返回匹配版本";
    }
    private static final class ResourceTile {
        final View view;
        final TextView state;
        final DetailResourceLookup.Entry entry;
        ResourceTile(View view,TextView state,DetailResourceLookup.Entry entry){this.view=view;this.state=state;this.entry=entry;}
    }
    private ResourceTile resourceCard(DetailResourceLookup.Entry entry,int index,boolean sheet) {
        LinearLayout card=column();card.setPadding(dp(13),dp(11),dp(13),dp(12));card.setMinimumHeight(dp(96));
        glass(card,14f);
        UiStyle.protect(card);card.setFocusable(true);
        LinearLayout heading=row();heading.setGravity(Gravity.CENTER_VERTICAL);
        String serverName=ServerLabels.displayName(entry.server);
        TextView name=text(serverName,14,true,"detail.body");name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        TextView state=text("",10,true,"detail.caption");state.setPadding(dp(6),dp(3),0,dp(3));state.setSingleLine(true);heading.addView(state);
        card.addView(heading);
        String version=entry.source.optString("Name","").trim();
        if(version.isEmpty()||"null".equalsIgnoreCase(version)||version.contains("://")||version.startsWith("/")||version.indexOf('\\')>=0){
            String container=entry.source.optString("Container","");
            version=container.matches("[A-Za-z0-9]{1,12}")?container.toUpperCase(Locale.US)+" 版本":"媒体版本";
        }
        TextView source=text(version,11,false,"detail.caption");source.setTextColor(Ui.TEXT);source.setSingleLine(true);
        source.setEllipsize(TextUtils.TruncateAt.END);card.addView(source,marginTop(6));
        String facts=DetailResourceQuality.facts(entry.source);
        TextView quality=text(facts.isEmpty()?"服务器未返回画质参数":facts,11,false,"detail.body");
        quality.setTextColor(Ui.TEXT);quality.setLineSpacing(dp(2),1f);quality.setMaxLines(3);quality.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(quality,marginTop(7));
        card.setContentDescription(serverName+"，"+version+(facts.isEmpty()?"":"，"+facts));
        card.setOnClickListener(v->{
            if(!resourceItemId.equals(mediaId(playableItem())))return;
            wantedResourceKey=entry.key;selectedResource=entry;
            updateSources();updatePlayLabel();
            if(sheet&&resourceDialog!=null)resourceDialog.dismiss();
        });
        return new ResourceTile(card,state,entry);
    }
    private void updateSources() {
        for(List<ResourceTile> tiles:java.util.Arrays.asList(sourceCards,sheetCards)) for(ResourceTile tile:tiles){
            boolean chosen=selectedResource!=null&&selectedResource.key.equals(tile.entry.key);
            tile.view.setSelected(chosen);
            tile.state.setText(chosen?"已选":server.id.equals(tile.entry.server.id)?"当前服":"");
            tile.state.setTextColor(chosen?Ui.ACCENT:Ui.TEXT);
            tile.view.setForeground(Ui.roundStroke(Color.TRANSPARENT,dp(14),dp(chosen?2:1),chosen?Ui.alpha(Ui.ACCENT,.9f):Ui.LINE));
        }
    }
    private void openResourceSheet() {
        if(resourceDialog!=null||!active(loadToken))return;
        Dialog dialog=new Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        // The header no longer carries a close chip, so tapping the dim area must dismiss it.
        dialog.setCanceledOnTouchOutside(true);
        resourceDialog=dialog;
        LinearLayout panel=column();panel.setPadding(dp(16),dp(12),dp(16),dp(12));
        sheetSurface=panel;
        float arc=dp(23);
        float[] corners=new float[]{arc,arc,arc,arc,0,0,0,0};
        // Rounded, clipped stack: blurred wallpaper, the white frost, then the content. Without
        // the wallpaper layer the detail page underneath reads straight through the frost.
        FrameLayout root=new FrameLayout(this);
        GradientDrawable outline=new GradientDrawable();outline.setCornerRadii(corners);outline.setColor(Color.TRANSPARENT);
        root.setBackground(outline);root.setClipToOutline(true);
        WallpaperView veil=new WallpaperView(this);
        root.addView(veil,new FrameLayout.LayoutParams(-1,-1));veil.sync();
        View scrim=new View(this);scrim.setBackgroundColor(sheetScrim());
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(scrim,new FrameLayout.LayoutParams(-1,-1));
        View film=new View(this);
        GradientDrawable plate=new GradientDrawable();plate.setCornerRadii(corners);plate.setColor(sheetTone());
        film.setBackground(plate);film.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(film,new FrameLayout.LayoutParams(-1,-1));
        root.addView(panel,new FrameLayout.LayoutParams(-1,-1));
        UiStyle.protect(root);UiStyle.protect(film);
        LinearLayout heading=row();heading.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout headerText=column();headerText.setPadding(0,0,dp(5),0);
        headerText.addView(text("资源",20,true,"detail.title"));
        sheetContext=text("",11,false,"detail.caption");sheetContext.setTextColor(Ui.TEXT);headerText.addView(sheetContext,marginTop(5));
        heading.addView(headerText,new LinearLayout.LayoutParams(0,-2,1));
        heading.addView(compactAction("刷新",()->beginResources(playableItem())));
        // No explicit close chip: the scrim/back key dismisses the sheet, and the header
        // stays down to one action so it cannot crowd the sort controls underneath.
        panel.addView(heading);
        sheetSorts=row();HorizontalScrollView sortScroller=horizontal(sheetSorts);panel.addView(sortScroller,marginTop(10));
        View separator=new View(this);separator.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(-1,dp(1));rule.topMargin=dp(8);panel.addView(separator,rule);
        sheetScroll=new ScrollView(this);sheetScroll.setVerticalScrollBarEnabled(false);
        sheetRows=column();sheetScroll.addView(sheetRows,new ScrollView.LayoutParams(-1,-2));
        panel.addView(sheetScroll,new LinearLayout.LayoutParams(-1,0,1));
        dialog.setContentView(root);
        dialog.setOnDismissListener(d->{
            if(resourceDialog!=dialog)return;
            resourceDialog=null;sheetSurface=null;sheetContext=null;sheetRows=null;sheetScroll=null;sheetSorts=null;sheetCards.clear();
        });
        Window window=dialog.getWindow();
        if(window!=null){
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));window.setGravity(Gravity.BOTTOM);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);window.setDimAmount(.32f);
        }
        dialog.show();
        if(window!=null){
            int screen=stage.getHeight()>0?stage.getHeight():getResources().getDisplayMetrics().heightPixels;
            int height=Math.min(Math.max(dp(164),screen-safeTop),Math.max(dp(270),Math.round(screen*.68f)));
            window.setLayout(-1,height);
            window.setNavigationBarColor(Ui.BG_ELEV);
        }
        paintSortControls();renderResourceSheet(sortedResources(),resourceSummary(sortedResources()));updateSources();
        for(Map.Entry<View,Float> entry:glassTargets.entrySet())frosted(entry.getKey(),entry.getValue());
    }
    private void paintSortControls() {
        if(sheetSorts==null)return;sheetSorts.removeAllViews();
        DetailResourceQuality.Sort activeSort=resourceOrder();
        String[] groups={"画质","SDR / HDR","比特率","帧率","字幕"};
        for(String group:groups){
            boolean selected=group.equals(activeSort.group);
            TextView chip=compactAction((selected?activeSort.shortLabel:group)+"  ⌄",()->showResourceSort(group));
            if(selected){chip.setTextColor(Ui.ACCENT);chip.setBackground(detailRipple(Ui.alpha(Ui.ACCENT,.17f),Ui.ACCENT,11));}
            chip.setContentDescription(group+"排序"+(selected?"，"+activeSort.label:""));addSpaced(sheetSorts,chip,7);
        }
        if(activeSort!=DetailResourceQuality.Sort.ORIGINAL)
            addSpaced(sheetSorts,compactAction("恢复默认",()->setResourceOrder(DetailResourceQuality.Sort.ORIGINAL)),7);
    }
    private void showResourceSort(String group) {
        List<DetailResourceQuality.Sort> options=new ArrayList<>();
        List<String> titles=new ArrayList<>();int checked=-1;
        for(DetailResourceQuality.Sort option:DetailResourceQuality.Sort.values())if(group.equals(option.group)){
            if(option==resourceOrder())checked=options.size();options.add(option);titles.add(option.label);
        }
        options.add(DetailResourceQuality.Sort.ORIGINAL);titles.add("默认顺序");
        if(resourceOrder()==DetailResourceQuality.Sort.ORIGINAL)checked=options.size()-1;
        final Dialog parent=resourceDialog;
        glassDialog().setTitle(group+"排序").setSingleChoiceItems(titles.toArray(new String[0]),checked,(d,i)->{
            d.dismiss();if(resourceDialog==parent&&parent!=null)setResourceOrder(options.get(i));
        }).setNegativeButton("取消",null).show();
    }
    private void setResourceOrder(DetailResourceQuality.Sort order) {
        resourceSort=order;getPreferences(MODE_PRIVATE).edit().putString("detail_resource_sort",order.name()).apply();
        paintSortControls();if(sheetScroll!=null)sheetScroll.scrollTo(0,0);
        renderResourceViews();
    }
    private void renderResourceSheet(List<DetailResourceLookup.Entry> entries,String status) {
        sheetContext.setText(status);sheetRows.removeAllViews();sheetCards.clear();
        if(entries.isEmpty())sheetRows.addView(note(resourceEmptyMessage()),marginTop(12));
        else for(int i=0;i<entries.size();i++){
            ResourceTile tile=resourceCard(entries.get(i),i,true);sheetCards.add(tile);sheetRows.addView(tile.view,marginTop(9));
        }
    }
    private static JSONObject detailPayload(JSONObject response) {
        return response!=null&&response.optBoolean("ok",false)?response.optJSONObject("json"):null;
    }
    private static String mediaId(JSONObject media) {
        Object value=media==null?null:media.opt("Id");
        String id=value instanceof String?((String)value).trim():"";
        return "null".equalsIgnoreCase(id)?"":id;
    }
    private static JSONObject mergeMedia(JSONObject listed,JSONObject full) {
        JSONObject merged=new JSONObject();
        try {
            for(java.util.Iterator<String> it=listed.keys();it.hasNext();){String key=it.next();merged.put(key,listed.opt(key));}
            for(java.util.Iterator<String> it=full.keys();it.hasNext();){String key=it.next();if(!full.isNull(key))merged.put(key,full.opt(key));}
        } catch(org.json.JSONException ignored) {return listed;}
        return merged;
    }
    private void fillCast() {
        castSlot.removeAllViews();List<JSONObject> actors=DetailData.people(item);
        section(castSlot,"演员阵容","CAST");if(actors.isEmpty()){castSlot.addView(note("服务器暂无演员资料"));return;}
        LinearLayout rail=row();
        for(JSONObject person:actors) {
            LinearLayout cell=column();cell.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView portrait=new ImageView(this);portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
            portrait.setBackground(Ui.round(Ui.CARD,dp(38)));portrait.setClipToOutline(true);
            cell.addView(portrait,new LinearLayout.LayoutParams(dp(76),dp(76)));
            showPortraitFallback(portrait);
            String id=person.optString("Id",""),tag=person.optString("PrimaryImageTag","");
            final int token=loadToken;
            if(!id.isEmpty()&&!tag.isEmpty())ImgLoader.load(EmbyApi.imageUrl(server,id,"Primary",tag,240),imageHeaders(),240,portrait,new ImgLoader.Cb(){
                public void ok(android.graphics.Bitmap bitmap){if(active(token))portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);}
                public void fail(){if(active(token))showPortraitFallback(portrait);}
            });
            TextView name=text(person.optString("Name",""),12,true,"detail.body");name.setMaxLines(2);name.setGravity(Gravity.CENTER);name.setEllipsize(TextUtils.TruncateAt.END);cell.addView(name,marginTop(8));
            String role=person.optString("Role","");if(!role.isEmpty()){TextView r=text(role,11,false,"detail.caption");r.setMaxLines(2);r.setGravity(Gravity.CENTER);r.setTextColor(Ui.TEXT);cell.addView(r,marginTop(3));}
            LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(dp(90),-2);if(rail.getChildCount()>0)cp.leftMargin=dp(14);rail.addView(cell,cp);
            cell.setOnClickListener(v->glassDialog().setTitle(person.optString("Name","")).setMessage(roleText(person)).setPositiveButton("关闭",null).show());
        }
        castSlot.addView(horizontal(rail));
    }
    private void showPortraitFallback(ImageView portrait) {
        portrait.setScaleType(ImageView.ScaleType.FIT_CENTER);
        android.graphics.drawable.Drawable fallback=new DetailIcons(DetailIcons.PERSON,Ui.TEXT);
        portrait.setImageDrawable(new android.graphics.drawable.InsetDrawable(fallback,dp(24)));
    }
    private String roleText(JSONObject person){String role=person.optString("Role","");return role.isEmpty()?person.optString("Type","演员"):"饰演 / 配音："+role;}
    private void fillArt(JSONObject response) {
        artSlot.removeAllViews();section(artSlot,"艺术图","ARTWORK");
        List<JSONObject> art=new ArrayList<>(DetailData.artwork(item));
        JSONObject payload=response!=null&&response.optBoolean("ok")?response.optJSONObject("json"):null;
        JSONArray all=payload==null?null:payload.optJSONArray("Items");
        if(all!=null)for(int i=0;i<all.length();i++) {
            JSONObject image=all.optJSONObject(i);if(image==null)continue;String type=image.optString("ImageType","");
            if(!"Backdrop".equals(type)&&!"Primary".equals(type)&&!"Thumb".equals(type)&&!"Art".equals(type))continue;
            int index=image.optInt("ImageIndex",0);boolean duplicate=false;
            for(JSONObject old:art)if(itemId.equals(old.optString("ItemId"))&&type.equals(old.optString("Type"))&&index==old.optInt("Index",0))duplicate=true;
            if(duplicate)continue;
            try {JSONObject o=new JSONObject();o.put("ItemId",itemId);o.put("Type",type);o.put("Tag",image.optString("ImageTag",image.optString("Tag","")));o.put("Index",index);
                o.put("Ratio",image.optInt("Height",0)>0?image.optDouble("Width",1)/image.optDouble("Height",1):"Primary".equals(type)?.667:1.778);art.add(o);
            }catch(Exception ignored){}
        }
        if(art.isEmpty()){artSlot.addView(note("服务器暂无艺术图"));return;}
        LinearLayout rail=row();
        for(int i=0;i<art.size();i++) {
            JSONObject image=art.get(i);double ratio=image.optDouble("Ratio",1.778);int width=dp(ratio<1?110:255);
            ImageView iv=new ImageView(this);iv.setScaleType(ImageView.ScaleType.CENTER_CROP);iv.setBackground(Ui.round(Ui.CARD,dp(14)));iv.setClipToOutline(true);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(width,dp(155));if(i>0)lp.leftMargin=dp(12);rail.addView(iv,lp);loadImage(image,iv,640,null);
            final int at=i;iv.setOnClickListener(v->showGallery(art,at));iv.setContentDescription("查看艺术图 "+(i+1));
        }
        artSlot.addView(horizontal(rail));UiStyle.applyTree(artSlot,"detail");
    }
    private void showGallery(List<JSONObject> images,int selected) {
        final int[] at={selected};LinearLayout box=column();box.setPadding(dp(12),dp(12),dp(12),dp(12));
        ImageView full=new ImageView(this);full.setScaleType(ImageView.ScaleType.FIT_CENTER);box.addView(full,new LinearLayout.LayoutParams(-1,dp(360)));
        TextView index=text("",12,false,"detail.caption");index.setGravity(Gravity.CENTER);box.addView(index);
        Runnable paint=()->{full.setImageDrawable(null);loadImage(images.get(at[0]),full,1600,null);index.setText((at[0]+1)+" / "+images.size());};
        LinearLayout nav=row();TextView prev=text("上一张",14,true,"detail.body"),next=text("下一张",14,true,"detail.body");
        prev.setPadding(dp(14),dp(15),dp(14),dp(15));next.setPadding(dp(14),dp(15),dp(14),dp(15));prev.setGravity(Gravity.CENTER);next.setGravity(Gravity.CENTER);
        prev.setOnClickListener(v->{at[0]=(at[0]+images.size()-1)%images.size();paint.run();});next.setOnClickListener(v->{at[0]=(at[0]+1)%images.size();paint.run();});
        UiStyle.materialButton(prev);UiStyle.materialButton(next);nav.addView(prev,new LinearLayout.LayoutParams(0,-2,1));nav.addView(next,new LinearLayout.LayoutParams(0,-2,1));box.addView(nav);paint.run();
        glassDialog().setTitle("艺术图").setView(box).setPositiveButton("关闭",null).show();
    }
    private void fillSimilar(JSONObject response) {
        similarSlot.removeAllViews();section(similarSlot,"类似作品","RELATED");
        JSONObject payload=response!=null&&response.optBoolean("ok")?response.optJSONObject("json"):null;
        JSONArray all=payload==null?null:payload.optJSONArray("Items");List<JSONObject> list=new ArrayList<>();
        if(all!=null)for(int i=0;i<all.length();i++){JSONObject it=all.optJSONObject(i);if(it!=null&&!it.optString("Id","").isEmpty()&&!itemId.equals(it.optString("Id")))list.add(it);}
        if(list.isEmpty()){similarSlot.addView(note(response!=null&&response.optBoolean("ok")?"服务器暂无类似作品":"类似作品暂未获取成功"));return;}
        LinearLayout rail=row();
        for(JSONObject related:list) {
            LinearLayout card=column();ImageView poster=new ImageView(this);poster.setScaleType(ImageView.ScaleType.CENTER_CROP);poster.setBackground(Ui.round(Ui.CARD,dp(14)));poster.setClipToOutline(true);
            card.addView(poster,new LinearLayout.LayoutParams(dp(120),dp(180)));loadImage(DetailData.hero(related),poster,360,null);
            TextView name=text(DetailData.name(related,"未命名"),12,true,"detail.body");name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);card.addView(name,marginTop(8));
            String year=related.optString("ProductionYear","");if(!year.isEmpty()&&!"0".equals(year))card.addView(text(year,10,false,"detail.caption"),marginTop(3));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(120),-2);if(rail.getChildCount()>0)lp.leftMargin=dp(12);rail.addView(card,lp);
            card.setOnClickListener(v->open(this,server.id,related.optString("Id"),DetailData.name(related,"")));
        }
        similarSlot.addView(horizontal(rail));UiStyle.applyTree(similarSlot,"detail");
    }
    private boolean isEpisodeCollection() {
        return "Series".equals(itemType)||"Season".equals(itemType)||"BoxSet".equals(itemType)||"Folder".equals(itemType);
    }
    private void buildEpisodes(JSONObject seasonsObj) {
        if(!isEpisodeCollection())return;
        LinearLayout heading=row();heading.setGravity(Gravity.CENTER_VERTICAL);
        seasonButton=text("剧集",17,true,"detail.title");seasonButton.setGravity(Gravity.CENTER_VERTICAL);
        seasonButton.setMinHeight(dp(48));seasonButton.setMaxLines(1);seasonButton.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(seasonButton,new LinearLayout.LayoutParams(0,-2,1));
        allEpisodesButton=compactAction("查看全部",this::showAllEpisodes);heading.addView(allEpisodesButton);
        allEpisodesButton.setEnabled(false);allEpisodesButton.setAlpha(.55f);
        episodeSlot.addView(heading,marginTop(17));
        LinearLayout holder=column();episodeHolder=holder;episodeSlot.addView(holder,marginTop(4));
        JSONArray seasons=seasonsObj==null?null:seasonsObj.optJSONArray("Items");
        if("Series".equals(itemType)&&seasons!=null) {
            for(int i=0;i<seasons.length();i++){
                JSONObject season=seasons.optJSONObject(i);
                if(season!=null&&!mediaId(season).isEmpty())seasonRows.add(season);
            }
        }
        JSONObject chosen=null;
        if(!pendingSeasonId.isEmpty()&&seasonRows.isEmpty()==false){
            for(JSONObject season:seasonRows)if(mediaId(season).equals(pendingSeasonId)){chosen=season;break;}
            if(chosen!=null)selectedSeasonId=pendingSeasonId;
        }
        if(!seasonRows.isEmpty()) {
            if(chosen==null)for(JSONObject season:seasonRows)if(mediaId(season).equals(selectedSeasonId)){chosen=season;break;}
            if(chosen==null)for(JSONObject season:seasonRows)if(season.optInt("IndexNumber",0)>0){chosen=season;break;}
            if(chosen==null)chosen=seasonRows.get(0);
            setSeasonHeading(chosen);
            seasonButton.setOnClickListener(v->showSeasonPicker());seasonButton.setFocusable(true);
        } else if("Season".equals(itemType)) seasonButton.setText(DetailData.name(item,"剧集"));
        loadEpisodes(chosen==null?null:mediaId(chosen),holder);
    }
    private void setSeasonHeading(JSONObject season) {
        selectedSeasonId=mediaId(season);
        String name=DetailData.name(season,"选季");
        seasonButton.setText(name+"  ⌄");seasonButton.setContentDescription(name+"，切换季");
    }
    private void showSeasonPicker() {
        String[] names=new String[seasonRows.size()];int checked=-1;
        for(int i=0;i<names.length;i++){
            JSONObject season=seasonRows.get(i);names[i]=DetailData.name(season,"未命名季");
            if(mediaId(season).equals(selectedSeasonId))checked=i;
        }
        final int token=loadToken;
        glassDialog().setTitle("选择季").setSingleChoiceItems(names,checked,(dialog,index)->{
            dialog.dismiss();if(!active(token)||index<0||index>=seasonRows.size())return;
            JSONObject season=seasonRows.get(index);
            if(mediaId(season).equals(selectedSeasonId)&&!episodeRows.isEmpty())return;
            setSeasonHeading(season);selectedEpisodeId="";selectedEpisode=null;
            beginResources(null);updatePlayLabel();loadEpisodes(selectedSeasonId,episodeHolder);
        }).setNegativeButton("取消",null).show();
    }
    private int episodeToken;
    private void loadEpisodes(String seasonId,LinearLayout holder) {
        final int token=loadToken,et=++episodeToken;final boolean series="Series".equals(itemType);
        episodeRows.clear();episodeFrames.clear();episodeScroller=null;
        allEpisodesButton.setEnabled(false);allEpisodesButton.setAlpha(.55f);
        holder.removeAllViews();holder.addView(note("正在加载剧集…"));
        new Thread(()-> {
            JSONObject response=series?EmbyApi.episodes(server,itemId,seasonId):EmbyApi.children(server,itemId,"Episode,Movie,Video",120);
            ui.post(()-> {
                if(!active(token)||et!=episodeToken)return;
                holder.removeAllViews();
                JSONObject payload=detailPayload(response);JSONArray episodes=payload==null?null:payload.optJSONArray("Items");
                if(episodes==null){
                    TextView retry=compactAction("剧集加载失败 · 重试",()->loadEpisodes(seasonId,holder));
                    holder.addView(retry);return;
                }
                for(int i=0;i<episodes.length();i++){
                    JSONObject ep=episodes.optJSONObject(i);
                    if(ep!=null&&!mediaId(ep).isEmpty()&&!ep.optBoolean("IsMissing",false))episodeRows.add(ep);
                }
                if(episodeRows.isEmpty()){holder.addView(note("暂未找到可播放剧集"));return;}
                allEpisodesButton.setEnabled(true);allEpisodesButton.setAlpha(1f);
                String prefer=selectedEpisodeId;
                if(!pendingEpisodeId.isEmpty()){
                    for(JSONObject ep:episodeRows)if(pendingEpisodeId.equals(mediaId(ep))){prefer=pendingEpisodeId;break;}
                    pendingEpisodeId="";
                } else if(!prefer.isEmpty()&&pendingSeasonId.isEmpty()){
                    prefer="";
                }
                selectEpisode(DetailPresentation.pickEpisode(episodeRows,prefer),true);
            });
        },"detail-episodes").start();
    }
    /**
     * The season as its own page, the way the reference client shows "查看全部": season art on
     * top, then every episode as a still plus title and synopsis. It is a full-screen dialog so
     * the loaded episode list and the selection listener stay in this Activity - no re-fetch,
     * no second copy of the season to keep in sync.
     */
    private void showAllEpisodes() {
        if(!active(loadToken)||episodeSheet!=null||episodeRows.isEmpty())return;
        final int token=loadToken,season=episodeToken;
        final List<JSONObject> episodes=new ArrayList<>(episodeRows);
        JSONObject chosen=null;
        for(JSONObject row:seasonRows)if(mediaId(row).equals(selectedSeasonId)){chosen=row;break;}
        final JSONObject holder=chosen==null?item:chosen;

        final FrameLayout dialog=new FrameLayout(this);
        episodeSheet=dialog;

        final int screen=getResources().getDisplayMetrics().widthPixels;
        final int side=Math.max(dp(18),(screen-DetailLayout.bodyWidth(screen))/2);
        final int heroHeight=Math.max(dp(190),Math.round(getResources().getDisplayMetrics().heightPixels*.46f));
        // Same treatment as the detail page: full-bleed artwork with the season name sitting on
        // it, melting into the wallpaper underneath. No panel - a stacked sheet of frost was what
        // made this page read as a pasted-on box.
        FrameLayout page=dialog;page.setBackgroundColor(pageTone());
        page.setClickable(true);
        WallpaperView veil=new WallpaperView(this);
        page.addView(veil,new FrameLayout.LayoutParams(-1,-1));
        veil.sync();
        ScrollView view=new ScrollView(this);view.setFillViewport(true);view.setVerticalScrollBarEnabled(false);

        LinearLayout body=column();
        view.addView(body,new ScrollView.LayoutParams(-1,-2));
        page.addView(view,new FrameLayout.LayoutParams(-1,-1));

        FrameLayout art=new FrameLayout(this);art.setBackgroundColor(pageTone());
        body.addView(art,new LinearLayout.LayoutParams(-1,heroHeight));
        FadeImageView still=new FadeImageView(this);still.setFade(.45f);
        still.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(still,new FrameLayout.LayoutParams(-1,-1));
        JSONObject cover=DetailData.hero(holder);
        if(cover==null)cover=DetailData.hero(item);
        loadImage(cover,still,Math.min(1600,Math.max(screen,720)),null);
        View tone=new View(this);tone.setBackground(detailScrim());
        art.addView(tone,new FrameLayout.LayoutParams(-1,-1));UiStyle.protect(tone);
        LinearLayout titleBox=column();
        FrameLayout.LayoutParams tp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        tp.leftMargin=side;tp.rightMargin=side;tp.bottomMargin=dp(16);
        art.addView(titleBox,tp);
        titleBox.addView(text(DetailData.name(holder,"剧集"),25,true,"detail.title"));

        LinearLayout head=column();head.setPadding(side,dp(14),side,dp(26));
        body.addView(head,new LinearLayout.LayoutParams(-1,-2));
        String series=DetailData.name(item,fallbackName);
        if(!series.isEmpty()){
            TextView sub=text(series,13,false,"detail.caption");sub.setTextColor(Ui.TEXT);
            head.addView(sub,marginTop(6));
        }
        String meta=DetailData.metadata(holder);
        if(meta.isEmpty()&&item!=null)meta=item.optString("ProductionYear","");
        String count=episodes.size()+" 剧集";
        TextView facts=text((meta.isEmpty()?"":meta+"  ·  ")+count,13,false,"detail.caption");
        facts.setTextColor(Ui.TEXT);head.addView(facts,marginTop(7));
        String overview=holder==null?"":holder.optString("Overview","").trim();
        if(overview.isEmpty()||"null".equalsIgnoreCase(overview))
            overview=item==null?"":item.optString("Overview","").trim();
        if(!overview.isEmpty()&&!"null".equalsIgnoreCase(overview)){
            TextView summary=text(overview,13,false,"detail.body");summary.setTextColor(Ui.TEXT);
            summary.setLineSpacing(dp(2),1.08f);head.addView(summary,marginTop(16));
        }
        head.addView(text("剧集",17,true,"detail.title"),marginTop(22));

        for(int i=0;i<episodes.size();i++)head.addView(seasonRow(episodes.get(i),i,side,dialog,token,season),marginTop(i==0?10:9));
        UiStyle.applyTree(page,"detail");
        for(Map.Entry<View,Float> entry:glassTargets.entrySet())frosted(entry.getKey(),entry.getValue());

        // Mount in this activity's own layer. A Dialog would bring its own window, which does
        // not inherit the activity's LAYOUT_FULLSCREEN, and the artwork then started below the
        // status bar. This layer is already laid out edge to edge.
        page.setBackgroundColor(pageTone());
        stage.addView(page,new FrameLayout.LayoutParams(-1,-1));
        // No in-page back button: the system back gesture/key closes this page, and a
        // floating circle over the artwork only covered the poster.
        view.setPadding(0,0,0,safeBottom);
    }

    private View seasonRow(final JSONObject ep,final int position,int side,final FrameLayout dialog,
                           final int token,final int season) {
        final boolean chosen=mediaId(ep).equals(selectedEpisodeId);
        LinearLayout line=row();line.setGravity(Gravity.TOP);
        line.setPadding(dp(8),dp(8),dp(8),dp(9));
        glass(line,14f);
        line.setForeground(Ui.roundStroke(Color.TRANSPARENT,dp(14),dp(chosen?2:1),chosen?Ui.ACCENT:Ui.LINE));
        line.setFocusable(true);

        int screen=getResources().getDisplayMetrics().widthPixels;
        int thumb=Math.max(dp(120),Math.round((screen-2*(side+dp(8)))*.40f));
        FrameLayout picture=new FrameLayout(this);
        picture.setBackground(Ui.round(Ui.BG_ELEV,dp(10)));picture.setClipToOutline(true);
        line.addView(picture,new LinearLayout.LayoutParams(thumb,Math.round(thumb*9f/16f)));
        ImageView cover=new ImageView(this);cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        JSONObject art=DetailPresentation.episodeArt(ep);
        if(art!=null)loadImage(art,cover,Math.max(dp(220),thumb),null);
        else {
            ImageView glyph=new ImageView(this);
            glyph.setImageDrawable(new PlayerIcons(this,PlayerIcons.QUEUE,Ui.TEXT,1.7f,22));
            picture.addView(glyph,new FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER));
        }
        String stamp=DetailPresentation.stamp(DetailPresentation.ticks(ep));
        if(!stamp.isEmpty()){
            LinearLayout quick=row();quick.setGravity(Gravity.CENTER);
            quick.setPadding(dp(8),0,dp(8),0);quick.setFocusable(true);
            quick.setBackground(detailRipple(0xC911151C,Color.WHITE,9));
            ImageView glyph=new ImageView(this);
            glyph.setImageDrawable(new PlayerIcons(this,PlayerIcons.PLAY,Color.WHITE,1.7f,13));
            quick.addView(glyph,new LinearLayout.LayoutParams(dp(15),dp(15)));
            TextView time=text(stamp,10,true,"detail.caption");time.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams timeLp=new LinearLayout.LayoutParams(-2,-2);timeLp.leftMargin=dp(4);
            quick.addView(time,timeLp);
            FrameLayout.LayoutParams quickLp=new FrameLayout.LayoutParams(-2,dp(34),Gravity.BOTTOM|Gravity.END);
            quickLp.rightMargin=dp(6);quickLp.bottomMargin=dp(6);picture.addView(quick,quickLp);
            quick.setContentDescription("播放 "+episodeTitle(ep,position));
            quick.setOnClickListener(v->chooseSeasonEpisode(ep,dialog,token,season));
        }
        float progress=DetailPresentation.progress(ep);
        if(progress>0){
            android.widget.ProgressBar bar=new android.widget.ProgressBar(this,null,
                    android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);bar.setProgress(Math.round(1000*progress));
            bar.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x80596168));
            bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            picture.addView(bar,new FrameLayout.LayoutParams(-1,dp(4),Gravity.BOTTOM));
        }

        LinearLayout info=column();
        info.setPadding(dp(11),dp(2),0,0);
        line.addView(info,new LinearLayout.LayoutParams(0,-2,1f));
        TextView title=text(episodeTitle(ep,position),14,true,"detail.body");
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);info.addView(title);
        String overview=ep.optString("Overview","").trim();
        if(!overview.isEmpty()&&!"null".equalsIgnoreCase(overview)){
            TextView summary=text(overview,12,false,"detail.body");summary.setTextColor(Ui.TEXT);
            summary.setMaxLines(3);summary.setEllipsize(TextUtils.TruncateAt.END);
            summary.setLineSpacing(dp(1),1.05f);info.addView(summary,marginTop(5));
        }
        line.setOnClickListener(v->chooseSeasonEpisode(ep,dialog,token,season));
        line.setContentDescription(episodeTitle(ep,position)+"，选择这一集");
        return line;
    }

    private void chooseSeasonEpisode(JSONObject ep,FrameLayout dialog,int token,int season) {
        closeSeasonPage();
        if(active(token)&&season==episodeToken)selectEpisode(ep,true);
    }

    private void closeSeasonPage() {
        FrameLayout page=episodeSheet;
        if(page==null)return;
        episodeSheet=null;
        ViewGroup parent=(ViewGroup)page.getParent();
        if(parent!=null)parent.removeView(page);
    }
    private void selectEpisode(JSONObject ep,boolean bringIntoView) {
        if(ep==null)return;
        boolean changed=!mediaId(ep).equals(mediaId(selectedEpisode));
        selectedEpisode=ep;selectedEpisodeId=mediaId(ep);
        if(!heroLogoUrl.isEmpty())TitleArt.remember(server==null?"":server.id,mediaId(ep),heroLogoUrl,heroLogoWidth);
        refreshPlayedState();
        // 换集后版本/音轨跟着这一集走
        bindPreselect(ep);
        int index=episodeRows.indexOf(ep);
        if(episodeScroller==null||index<firstEpisodeCard||index>=firstEpisodeCard+EPISODE_PREVIEW_LIMIT)
            paintEpisodeRail(bringIntoView);
        else {
            updateEpisodeHighlight();
            if(bringIntoView)scrollToSelectedEpisode();
        }
        if(changed)beginResources(ep);
        updatePlayLabel();
    }
    private void paintEpisodeRail(boolean bringIntoView) {
        int oldX=episodeScroller==null?0:episodeScroller.getScrollX();
        int index=Math.max(0,episodeRows.indexOf(selectedEpisode));
        firstEpisodeCard=index/EPISODE_PREVIEW_LIMIT*EPISODE_PREVIEW_LIMIT;
        episodeHolder.removeAllViews();episodeFrames.clear();
        LinearLayout rail=row();int width=detailRailWidth(.66f,306);
        int end=Math.min(episodeRows.size(),firstEpisodeCard+EPISODE_PREVIEW_LIMIT);
        for(int i=firstEpisodeCard;i<end;i++){
            View card=episodeCard(episodeRows.get(i),i,width);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(width,-2);if(i>firstEpisodeCard)lp.leftMargin=dp(12);
            rail.addView(card,lp);
        }
        episodeScroller=horizontal(rail);episodeHolder.addView(episodeScroller);
        updateEpisodeHighlight();
        if(bringIntoView)scrollToSelectedEpisode();
        else if(oldX>0){final int token=loadToken;final HorizontalScrollView bound=episodeScroller;bound.post(()->{if(active(token)&&bound==episodeScroller)bound.scrollTo(oldX,0);});}
        UiStyle.applyTree(episodeHolder,"detail");
    }
    private String episodeTitle(JSONObject ep,int position) {
        return "Episode".equals(ep.optString("Type"))?DetailPresentation.episodeTitle(ep,position):DetailData.name(ep,"未命名");
    }
    private View episodeCard(JSONObject ep,int position,int width) {
        LinearLayout line=column();line.setPadding(dp(8),dp(8),dp(8),dp(11));
        GlassButton.apply(line,12f);glass(line,12f);UiStyle.protect(line);line.setFocusable(true);
        FrameLayout still=new FrameLayout(this);still.setBackground(Ui.round(Ui.BG_ELEV,dp(10)));still.setClipToOutline(true);
        int imageWidth=Math.max(dp(80),width-dp(16));
        line.addView(still,new LinearLayout.LayoutParams(-1,Math.round(imageWidth*9f/16f)));
        ImageView cover=new ImageView(this);cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        still.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        JSONObject art=DetailPresentation.episodeArt(ep);
        if(art!=null)loadImage(art,cover,Math.max(dp(256),imageWidth),null);
        else {
            ImageView fallback=new ImageView(this);fallback.setImageDrawable(new PlayerIcons(this,PlayerIcons.QUEUE,Ui.TEXT,1.7f,24));
            still.addView(fallback,new FrameLayout.LayoutParams(dp(27),dp(27),Gravity.CENTER));
        }
        String name=episodeTitle(ep,position),stamp=DetailPresentation.stamp(DetailPresentation.ticks(ep));
        LinearLayout quick=row();quick.setGravity(Gravity.CENTER);quick.setPadding(dp(10),0,dp(10),0);
        quick.setMinimumWidth(dp(44));quick.setBackground(detailRipple(0xC911151C,Color.WHITE,10));
        ImageView play=new ImageView(this);play.setImageDrawable(new PlayerIcons(this,PlayerIcons.PLAY,Color.WHITE,1.7f,16));
        quick.addView(play,new LinearLayout.LayoutParams(dp(18),dp(18)));
        if(!stamp.isEmpty()){
            TextView time=text(stamp,11,true,"detail.caption");time.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.leftMargin=dp(5);quick.addView(time,lp);
        }
        FrameLayout.LayoutParams qp=new FrameLayout.LayoutParams(-2,dp(44),Gravity.BOTTOM|Gravity.END);
        qp.rightMargin=qp.bottomMargin=dp(8);still.addView(quick,qp);quick.setFocusable(true);
        quick.setContentDescription("播放 "+name+(stamp.isEmpty()?"":"，从 "+stamp+" 继续"));
        quick.setOnClickListener(v->{selectEpisode(ep,false);startDetailPlayback(name,false);});
        float pct=DetailPresentation.progress(ep);
        if(pct>0){
            android.widget.ProgressBar progress=new android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            progress.setMax(1000);progress.setProgress(Math.round(1000*pct));
            progress.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x80596168));
            progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            still.addView(progress,new FrameLayout.LayoutParams(-1,dp(4),Gravity.BOTTOM));
        }
        TextView title=text(name,14,true,"detail.body");title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(title,marginTop(10));
        String meta=DetailPresentation.episodeMeta(ep);
        if(!meta.isEmpty()){TextView info=text(meta,11,false,"detail.caption");info.setTextColor(Ui.TEXT);line.addView(info,marginTop(5));}
        String overview=ep.optString("Overview","").trim();
        if(!overview.isEmpty()&&!"null".equals(overview)){
            TextView summary=text(overview,12,false,"detail.body");summary.setTextColor(Ui.TEXT);
            summary.setMaxLines(2);summary.setEllipsize(TextUtils.TruncateAt.END);summary.setLineSpacing(dp(2),1f);
            line.addView(summary,marginTop(6));
        }
        line.setOnClickListener(v->selectEpisode(ep,false));
        line.setContentDescription(name+"，选择这一项并查看资源");
        line.setTag(mediaId(ep));episodeFrames.add(line);
        return line;
    }
    private void updateEpisodeHighlight() {
        for(View card:episodeFrames){
            boolean chosen=selectedEpisodeId.equals(card.getTag());card.setSelected(chosen);
            card.setForeground(Ui.roundStroke(Color.TRANSPARENT,dp(12),dp(chosen?2:1),chosen?Ui.ACCENT:Ui.LINE));
        }
    }
    private void scrollToSelectedEpisode(){
        final HorizontalScrollView rail=episodeScroller;final int token=loadToken;
        final int index=episodeRows.indexOf(selectedEpisode)-firstEpisodeCard;
        if(rail==null||index<0||index>=episodeFrames.size())return;
        final View card=episodeFrames.get(index);final String selected=selectedEpisodeId;
        rail.post(()->{
            if(!active(token)||rail!=episodeScroller||!selected.equals(selectedEpisodeId))return;
            if(card.getLeft()<rail.getScrollX()||card.getRight()>rail.getScrollX()+rail.getWidth())
                rail.scrollTo(card.getLeft(),0);
        });
    }
    private int detailRailWidth(float fraction,int maxDp) {
        int screen=stage.getWidth()>0?stage.getWidth():getResources().getDisplayMetrics().widthPixels;
        int body=Math.min(DetailLayout.bodyWidth(screen),Math.max(1,screen-dp(36)));
        return Math.max(1,Math.min(body,Math.max(dp(155),Math.min(dp(maxDp),Math.round(body*fraction)))));
    }
    private TextView compactAction(String label,Runnable action) {
        TextView button=text(label,12,true,"detail.body");button.setGravity(Gravity.CENTER);
        button.setPadding(dp(12),dp(7),dp(12),dp(7));button.setMinHeight(dp(44));button.setFocusable(true);
        glass(button,11f);
        button.setOnClickListener(v->action.run());UiStyle.protect(button);return button;
    }
    private void buildLinks(LinearLayout content,JSONObject j) {
        List<JSONObject> links=DetailData.externalLinks(j);if(links.isEmpty())return;
        section(content,"外部链接","DATABASE");LinearLayout rail=row();
        for(JSONObject link:links){TextView button=text(link.optString("Name","数据库"),12,true,"detail.body");button.setPadding(dp(14),dp(10),dp(14),dp(10));glass(button,10f);
            addSpaced(rail,button,10);button.setOnClickListener(v->openExternal(link.optString("Url","")));}
        content.addView(horizontal(rail));content.addView(note("元数据与图片由当前 Emby 服务器提供"),marginTop(14));
    }
    private void openExternal(String url){try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(Exception e){toast("没有可打开该链接的浏览器");}}
    private void showMore() {
        glassDialog().setTitle(DetailData.name(item,fallbackName))
            .setItems(new String[]{"刷新详情","查看媒体信息","查看外部链接"},(d,which)-> {
                if(which==0)load();else if(which==1)showAudio();else {
                    List<JSONObject> links=DetailData.externalLinks(item);if(links.isEmpty()){toast("服务器暂无外部数据库链接");return;}
                    String[] names=new String[links.size()];for(int i=0;i<names.length;i++)names[i]=links.get(i).optString("Name");
                    glassDialog().setItems(names,(dialog,n)->openExternal(links.get(n).optString("Url"))).show();
                }
            }).show();
    }
    private void showAudio() {
        DetailResourceLookup.Entry choice=selectedResource;
        JSONObject selected=choice==null?null:choice.source;
        JSONObject media=choice==null?playableItem():choice.item;
        JSONArray streams=selected==null?null:selected.optJSONArray("MediaStreams");
        if(streams==null&&media!=null)streams=media.optJSONArray("MediaStreams");
        StringBuilder info=new StringBuilder();if(selected!=null)info.append(DetailData.sourceSummary(selected)).append("\n\n");
        if(streams!=null)for(int i=0;i<streams.length();i++) {
            JSONObject stream=streams.optJSONObject(i);if(stream==null||!"Audio".equalsIgnoreCase(stream.optString("Type")))continue;
            String title=stream.optString("DisplayTitle",stream.optString("Title",""));
            if(title.isEmpty())title=(stream.optString("Codec","")+"  "+stream.optString("Language","")+"  "+stream.optInt("Channels",0)+"声道").trim();
            info.append(title).append("\n");
        }
        if(info.length()==0)info.append("服务器暂无音轨信息。播放后的音轨菜单可切换实际音轨。");
        glassDialog().setTitle("媒体与音轨").setMessage(info.toString()).setPositiveButton("关闭",null).show();
    }
    private void toggleFav() {
        if(item==null||favBusy)return;final boolean next=!favOn;final int token=loadToken;favBusy=true;
        new Thread(()->{JSONObject result=EmbyApi.raw(server,next?"POST":"DELETE","Users/"+EmbyApi.enc(server.userId)+"/FavoriteItems/"+EmbyApi.enc(itemId),null,null,20);
            ui.post(()->{favBusy=false;if(!active(token))return;if(result!=null&&result.optBoolean("ok")){favOn=next;PocketApp.store().toggleFavorite(server.id,itemId,item,next);updateToggles();toast(next?"已加入收藏":"已取消收藏");}else toast("收藏状态更新失败");});
        },"detail-favorite").start();
    }
    /**
     * The item this button acts on. For a series that is the *selected episode*, never the
     * series itself - marking the series id tells the server the whole show was watched.
     * Returns null while no episode has been picked yet, so the button is simply inert.
     */
    private JSONObject playedTarget() {
        if (isEpisodeCollection()) return selectedEpisode;
        return item;
    }

    private void togglePlayed() {
        if(item==null||playedBusy)return;
        final JSONObject target=playedTarget();
        if(target==null)return;
        final String targetId=mediaId(target);
        if(targetId.isEmpty())return;
        final boolean next=!playedOn;final int token=loadToken;playedBusy=true;
        new Thread(()->{JSONObject result=EmbyApi.raw(server,next?"POST":"DELETE","Users/"+EmbyApi.enc(server.userId)+"/PlayedItems/"+EmbyApi.enc(targetId),null,null,20);
            ui.post(()->{playedBusy=false;if(!active(token))return;if(result!=null&&result.optBoolean("ok")){
                markPlayedLocally(target,next);playedOn=next;updateToggles();
                if(target!=item)paintEpisodeRail(false);
                toast(next?"已标记观看":"已取消观看标记");
            }else toast("观看状态更新失败");});
        },"detail-played").start();
    }

    /** Keeps the in-memory copy honest so the rail and the button agree without a refetch. */
    private void markPlayedLocally(JSONObject target,boolean played){
        try{
            JSONObject ud=target.optJSONObject("UserData");
            if(ud==null){ud=new JSONObject();target.put("UserData",ud);}
            ud.put("Played",played);
            if(played){ud.put("PlaybackPositionTicks",0);ud.put("PlayedPercentage",0);}
        }catch(Throwable ignored){}
    }

    /** Reads the watched flag off the row the button actually targets. */
    private void refreshPlayedState(){
        JSONObject target=playedTarget();
        JSONObject ud=target==null?null:target.optJSONObject("UserData");
        playedOn=ud!=null&&ud.optBoolean("Played");
        updateToggles();
    }
    private void updateToggles(){if(favLabel==null)return;favLabel.setText(favOn?"已收藏":"收藏");favGlyph.setImageDrawable(new DetailIcons(favOn?DetailIcons.HEART_FILL:DetailIcons.HEART,favOn?Ui.ACCENT:Ui.TEXT));watchedLabel.setText(playedOn?"已观看":"标记观看");watchedGlyph.setImageDrawable(new DetailIcons(DetailIcons.CHECK,playedOn?Ui.ACCENT:Ui.TEXT));}
    private void loadImage(JSONObject image,ImageView into,int maxWidth,ImgLoader.Cb callback){
        final int token=loadToken;if(!active(token))return;
        if(image==null){if(callback!=null)callback.fail();return;}
        String id=image.optString("ItemId",itemId),type=image.optString("Type","Primary"),tag=image.optString("Tag","");
        ImgLoader.load(EmbyApi.imageUrl(server,id,type,tag,maxWidth,image.optInt("Index",0)),imageHeaders(),maxWidth,into,new ImgLoader.Cb(){
            public void ok(android.graphics.Bitmap bitmap){if(active(token)&&callback!=null)callback.ok(bitmap);}
            public void fail(){if(active(token)&&callback!=null)callback.fail();}
        });
    }
    private Map<String,String> imageHeaders(){return EmbyApi.headers(server,false);}
    private FrameLayout iconButton(int kind,String description,Runnable click){FrameLayout b=new FrameLayout(this);glass(b,22f);ImageView icon=new ImageView(this);icon.setImageDrawable(new PlayerIcons(this,kind,Ui.TEXT,1.7f,20));FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER);b.addView(icon,lp);b.setContentDescription(description);b.setOnClickListener(v->click.run());return b;}
    /**
     * Remote trailers the server already knows about (Emby's RemoteTrailers field: {Name, Url}).
     * A direct media file plays in our own player; anything else (YouTube and friends) is handed
     * to the system, because ExoPlayer cannot open a watch page.
     */
    private void buildTrailers(LinearLayout parent, JSONObject j) {
        JSONArray trailers = j == null ? null : j.optJSONArray("RemoteTrailers");
        if (trailers == null || trailers.length() == 0) return;
        LinearLayout list = column();
        int shown = 0;
        for (int i = 0; i < trailers.length() && shown < 6; i++) {
            JSONObject row = trailers.optJSONObject(i);
            if (row == null) continue;
            String url = row.isNull("Url") ? "" : row.optString("Url", "");
            if (url == null || url.isEmpty()) continue;
            String label = row.isNull("Name") ? "" : row.optString("Name", "");
            if (label == null || label.isEmpty()) label = "预告片 " + (shown + 1);
            final String target = url;
            final String name = label;
            TextView item = compactAction("▶  " + label, () -> playTrailer(target, name));
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setSingleLine(true);
            item.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(46));
            if (shown > 0) lp.topMargin = dp(8);
            list.addView(item, lp);
            shown++;
        }
        if (shown == 0) return;
        section(parent, "预告片", "TRAILER");
        parent.addView(list, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Direct media in our player, everything else to the browser/YouTube app. */
    private void playTrailer(String url, String title) {
        String lower = url.toLowerCase(Locale.US);
        boolean direct = lower.contains(".mp4") || lower.contains(".m3u8")
                || lower.contains(".webm") || lower.contains(".mkv") || lower.contains(".mov")
                || lower.contains("/videos/") || lower.contains("format=mp4")
                || lower.contains("/trailer") || lower.contains("/trailers/");
        if (!direct) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                toast("没有可以打开这个链接的应用");
            }
            return;
        }
        stopHeroTrailer();   // opening any player must silence the preview first
        Intent i = PlayerActivity.intent(this, server, "", title, url, "", 0, "",
                "", "");
        startActivity(i);
    }

    private void section(LinearLayout parent,String title,String label){
        LinearLayout heading=column();
        View rule=new View(this);rule.setBackgroundColor(Ui.alpha(Ui.TEXT,.07f));
        heading.addView(rule,new LinearLayout.LayoutParams(-1,dp(1)));
        TextView name=text(title,17,true,"detail.title");heading.addView(name,marginTop(16));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(22);lp.bottomMargin=dp(12);parent.addView(heading,lp);
    }
    private TextView text(String value,float sp,boolean bold,String role){TextView v=new TextView(this);v.setText(value==null?"":value);v.setTextColor(Ui.TEXT);v.setTextSize(sp);v.setIncludeFontPadding(false);if(bold)v.setTypeface(null,Typeface.BOLD);UiStyle.role(v,role);return v;}
    private TextView note(String s){TextView n=text(s,12,false,"detail.caption");n.setTextColor(Ui.TEXT);n.setPadding(0,dp(6),0,dp(8));return n;}
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    private LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.HORIZONTAL);return v;}
    private HorizontalScrollView horizontal(LinearLayout row){HorizontalScrollView rail=new HorizontalScrollView(this);rail.setHorizontalScrollBarEnabled(false);rail.setClipToPadding(false);rail.addView(row,new HorizontalScrollView.LayoutParams(-2,-2));return rail;}
    private void addSpaced(LinearLayout parent,View child,int gap){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);if(parent.getChildCount()>0)lp.leftMargin=dp(gap);parent.addView(child,lp);}
    private LinearLayout.LayoutParams marginTop(int gap){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(gap);return lp;}
    private int dp(float value){return Ui.dp(this,value);}
    private int contrast(int color){return .2126*Color.red(color)+.7152*Color.green(color)+.0722*Color.blue(color)>155?0xFF11151A:0xFFF6F7FA;}
    private AlertDialog.Builder glassDialog(){
        return new AlertDialog.Builder(this,Ui.alertTheme(this)){@Override public AlertDialog show(){
            AlertDialog dialog=super.show();
            GlassButton.styleDialog(dialog);
            // styleDialog applies the theme material, which is opaque on a dark theme. Swap it
            // for the page frost so the wallpaper stays faintly visible behind the menu.
            android.view.Window window=dialog.getWindow();
            if(window!=null){
                // The default scrim kills 60% of the wallpaper, which turns the frost grey.
                window.setDimAmount(.32f);
                window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            }
            frostPanel(window==null?null:window.getDecorView(),18f);
            return dialog;
        }};
    }

    /** Same frost as the small controls, applied to a dialog's framework panel. */
    private void frostPanel(View view,float radius){
        try{
            View panel = view==null?null:panelOf(view);
            if(panel==null)return;
            panel.setBackground(frostRipple(Ui.TEXT,Math.round(radius)));
            panel.setClipToOutline(true);
            UiStyle.protect(panel);
            frostButtons(panel);
        }catch(RuntimeException ignored){
            // Cosmetic only — never let the frost take the dialog (and the screen) down with it.
        }
    }

    /** The action row keeps its theme plate; swap it for the same frost so it does not punch holes. */
    private void frostButtons(View root){
        if(root instanceof android.widget.Button){
            root.setBackground(frostRipple(Ui.TEXT,13));
            UiStyle.protect(root);
            return;
        }
        if(root instanceof android.view.ViewGroup){
            android.view.ViewGroup group=(android.view.ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++)frostButtons(group.getChildAt(i));
        }
    }

    private View panelOf(View view){
        if(view==null)return null;
        // getResourceEntryName() throws for NO_ID (-1) and for any framework id that is not
        // resolvable through the app resources. getResourceName() returns a plain string instead,
        // and the whole lookup is guarded so a weird framework child can never abort the dialog.
        try{
            int id=view.getId();
            if(id!=View.NO_ID){
                String name=view.getResources().getResourceName(id);
                if(name!=null&&name.endsWith(":id/parentPanel"))return view;
            }
        }catch(RuntimeException ignored){}
        if(view instanceof android.view.ViewGroup){
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=panelOf(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }
    private void toast(String value){android.widget.Toast.makeText(this,value,android.widget.Toast.LENGTH_SHORT).show();}
    @Override protected void onPause(){
        stopHeroTrailer();
        super.onPause();refreshOnResume=true;
    }

    @Override protected void onStop(){
        stopHeroTrailer();
        super.onStop();
    }

    /** Cuts the trailer immediately: no sound may survive leaving this screen. */
    private void stopHeroTrailer(){
        // Clearing the marker also cancels a lookup that is still in flight: its callback
        // compares the title and returns, so a resolved clip cannot start later.
        heroTrailerTitle = "";
        if(heroTrailer!=null)heroTrailer.stop();
    }
    @Override protected void onResume(){
        super.onResume();if(!refreshOnResume||server==null||itemId==null)return;
        refreshOnResume=false;final int token=loadToken,rt=resourceToken;
        if(wallpaper!=null){wallpaper.sync();GlassButton.refresh(wallpaper);}
        final JSONObject media=playableItem();final String localId=mediaId(media);
        final DetailResourceLookup.Entry choice=selectedResource;
        boolean remote=choice!=null&&!server.id.equals(choice.server.id);
        PlaybackReport.runAfterPending(()->{
            if(dead)return;
            JSONObject fresh=detailPayload(EmbyApi.itemDetail(server,itemId));
            JSONObject child=localId.isEmpty()||localId.equals(itemId)?fresh:detailPayload(EmbyApi.itemDetail(server,localId));
            JSONObject other=remote?detailPayload(EmbyApi.itemDetail(choice.server,choice.itemId)):null;
            ui.post(()->{
                if(!active(token)||item==null)return;
                JSONObject data=fresh==null?null:fresh.optJSONObject("UserData");
                if(data!=null){copyUserData(item,fresh);favOn=data.optBoolean("IsFavorite");}
                if(data!=null)refreshPlayedState();
                if(resourceToken!=rt)return;
                copyUserData(media,child);copyUserData(resourceMedia,child);
                List<DetailResourceLookup.Entry> local=resourceGroups.get(server.id);
                if(local!=null)for(DetailResourceLookup.Entry entry:local)copyUserData(entry.item,child);
                if(other!=null&&choice!=null){
                    List<DetailResourceLookup.Entry> versions=resourceGroups.get(choice.server.id);
                    if(versions!=null)for(DetailResourceLookup.Entry entry:versions)copyUserData(entry.item,other);
                }
                if(episodeScroller!=null)paintEpisodeRail(false);
                updatePlayLabel();
            });
        });
    }
    private void copyUserData(JSONObject to,JSONObject from) {
        if(to==null||from==null||!mediaId(to).equals(mediaId(from)))return;
        JSONObject data=from.optJSONObject("UserData");
        if(data!=null)try{to.put("UserData",data);}catch(org.json.JSONException ignored){}
    }
    @Override public void onBackPressed(){
        if(episodeSheet!=null){closeSeasonPage();return;}
        super.onBackPressed();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config){
        super.onConfigurationChanged(config);if(item==null)return;final int token=loadToken;
        render(item,lastSeasons);
        new Thread(()->{JSONObject related=EmbyApi.similarItems(server,itemId,16),images=EmbyApi.itemImages(server,itemId);
            ui.post(()->{if(active(token)){fillSimilar(related);fillArt(images);}});
        },"detail-layout-data").start();
    }
    @Override protected void onDestroy(){
        dead=true;++loadToken;++episodeToken;
        closeDownloadPicker();
        cancelResourceWork();
        if(resourceDialog!=null)resourceDialog.dismiss();
        closeSeasonPage();
        if(heroTrailer!=null){heroTrailer.release();heroTrailer=null;}
        GlassButton.release(this);ui.removeCallbacksAndMessages(null);super.onDestroy();
    }
}
