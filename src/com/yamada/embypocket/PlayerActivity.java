package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.text.TextUtils;
import android.os.Build;
import android.os.Bundle;
import java.io.File;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.yamada.embypocket.play.ExoBackend;
import com.yamada.embypocket.play.MpvBackend;
import com.yamada.embypocket.play.PlaybackBackend;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in player screen. Owns all chrome and switches between the ExoPlayer and
 * libmpv kernels at runtime; nothing here hands playback to an external app.
 */
public class PlayerActivity extends Activity implements PlaybackBackend.Listener {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_START_MS = "start_ms";
    public static final String EXTRA_SERVER_ID = "server_id";
    public static final String EXTRA_ITEM_ID = "item_id";
    public static final String EXTRA_MEDIA_SOURCE_ID = "media_source_id";
    public static final String EXTRA_SUB_URL = "sub_url";
    public static final String EXTRA_SUB_LANG = "sub_lang";
    public static final String EXTRA_AUTH = "auth_header";
    public static final String EXTRA_CORE = "core";
    public static final String EXTRA_PLAY_SESSION_ID = "play_session_id";
    public static final String EXTRA_LIVE_STREAM_ID = "live_stream_id";
    public static final String EXTRA_PLAY_METHOD = "play_method";
    /** Set when the file's audio cannot be decoded here; skip Exo instead of failing into mpv. */
    public static final String EXTRA_AUDIO_UNSUPPORTED = "audio_unsupported";
    /** 详情页预选的音轨（MediaStream.Index），-1 表示沿用记忆/默认。 */
    public static final String EXTRA_AUDIO_INDEX = "audio_stream_index";
    public static final String EXTRA_RUNTIME_TICKS = "runtime_ticks";
    private static final String EXTRA_REPORT_USER_ID = "report_user_id";
    private static final String EXTRA_REPORT_USER_AGENT = "report_user_agent";
    private static final String EXTRA_REPORT_URL = "report_url";
    private static final String EXTRA_REPORT_DEVICE_ID = "report_device_id";

    public static final String PREF_CORE = "player_core";
    public static final String CORE_EXO = "exo";
    public static final String CORE_MPV = "mpv";
    /** Preferred player chosen in settings: "auto" follows the device, or a pinned core. */
    public static final String CORE_AUTO = "auto";
    public static final String PREF_CORE_DEFAULT = "player_core_default";

    /** Shared key so NativeApi can persist "open with built-in player" too. */
    public static final String PREFS = "embypocket";

    private FrameLayout root;
    private FrameLayout videoBox;
    private PlayerDrawer drawer;
    private DanmakuView danmakuView;
    private DanmakuController danmaku;
    private android.widget.ImageView btnDanmaku;
    private PlaybackBackend backend;
    private String core;

    private String url, title, auth, subUrl, subLang, serverId, itemId, mediaSourceId;
    private long startMs;
    private PlaybackReport playbackReport;
    private Server reportingAccount;
    private String playSessionId, liveStreamId, playMethod;
    private long lastKnownPositionMs;
    private long viewSegmentMs, viewMonthlyCreditedMs, viewMarkPos=-1, viewReportedAt=-1;
    private int viewMonthKey;
    private boolean positionObserved, explicitPaused, backgrounded, playbackFailed, terminalEnded;
    private boolean everPrepared;
    private int backendGeneration;
    private boolean silentAudioFallbackDone;
    /** Wall-clock of the last audio-track switch, so a decoder error right after it can be told apart. */
    private long audioSwitchAt;
    /** An Exo audio switch already paid for itself with a core fallback; do not loop. */
    private boolean audioSwitchFallbackDone;
    private long pendingSeekMs = -1;

    /* Audio menu state. tracks comes from the server (DisplayTitle reads "English EAC3 5.1"),
       picked is the backend ordinal the user last chose, and audioApplied stops the restore
       from re-running on every onPrepared that follows an internal core switch. */
    private List<AudioTracks.Track> audioTracks = new ArrayList<>();
    private int audioPicked = -1;
    /** 详情页预选的音轨序号（MediaStream.Index）；-1 表示没有预选。 */
    private int pendingAudioIndex = -1;
    private boolean audioRestored;
    /* Subtitle menu state, mirroring the audio fields above. subtitleOff records an
       explicit "关闭字幕" so the memory can restore that choice and not just a track. */
    private List<Subtitles.Track> subtitleTracks = new ArrayList<>();
    private JSONObject itemDetail;
    private boolean audioTracksLoaded;
    private boolean subtitleTracksLoaded;
    private int subtitlePicked = -1;
    private boolean subtitleOff;
    private boolean subtitleRestored;


    private View chromeTop, chromeBottom;
    private TextView titleView, subView;
    /** Server wordmark for the current title; replaces the text once it loads. */
    private ImageView titleLogo;
    private String technicalSummary="";
    /** 只为杜比视界自动切过一次内核，避免来回跳。 */
    private boolean dvSwitched;
    private SeekBar seek;
    /** Animated sticker that runs along the grass bar; only visible with that skin. */
    private ImageView shinOverlay;
    /** Which skin the overlay's GIF was loaded for, so switching styles swaps the character. */
    private String shinStyle = "";
    private ProgressBar buffering;
    private TextView bufferRateView,bufferCenterText;
    private String videoLayoutMode="fit";
    private android.widget.ImageView btnAudio, btnSub, previousButton, lockButton;
    private android.widget.ImageView btnPlay;
    /** Aspect control in the top bar; its tint reports whether the picture is untouched. */
    private android.widget.ImageView cropButton;
    /** MPV 内核下的解码模式徽标：HW / HW+ / SW / Auto。 */
    private TextView hwChip;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean dragging;
    private boolean chromeVisible = true;
    private boolean released;
    private long fetchedDuration;
    private float speed = 1f;
    private int audioCount, subCount;

    /** How long the controls stay up after they appear. */
    private static final long CHROME_HIDE_MS = 3000L;
    private final Runnable hideChrome = () -> setChromeVisible(false);
    private final Runnable progressTick = new Runnable() {
        @Override public void run() {
            if (released) return;
            tick();
            ui.postDelayed(this, 500);
        }
    };
    /* ---------------------------------------------------------------- lifecycle */

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        KeepAliveJobs.playerStarted(this);
        try {
            Server playing = PocketApp.store().server(getIntent().getStringExtra(EXTRA_SERVER_ID));
            if (playing != null) ResumeHidden.forget(this, playing, getIntent().getStringExtra(EXTRA_ITEM_ID));
        } catch (Throwable ignored) {}
        manualPortrait=b!=null&&b.getBoolean("orientation_portrait",false);
        if(b!=null) videoLayoutMode=b.getString("video_layout_mode",videoLayoutMode);
        setRequestedOrientation(manualPortrait?android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                :android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        }

        url = getIntent().getStringExtra(EXTRA_URL);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        startMs = getIntent().getLongExtra(EXTRA_START_MS, 0);
        serverId = getIntent().getStringExtra(EXTRA_SERVER_ID);
        itemId = getIntent().getStringExtra(EXTRA_ITEM_ID);
        mediaSourceId = getIntent().getStringExtra(EXTRA_MEDIA_SOURCE_ID);
        subUrl = getIntent().getStringExtra(EXTRA_SUB_URL);
        subLang = getIntent().getStringExtra(EXTRA_SUB_LANG);
        auth = getIntent().getStringExtra(EXTRA_AUTH);
        playSessionId = getIntent().getStringExtra(EXTRA_PLAY_SESSION_ID);
        liveStreamId = getIntent().getStringExtra(EXTRA_LIVE_STREAM_ID);
        playMethod = getIntent().getStringExtra(EXTRA_PLAY_METHOD);
        fetchedDuration = Math.max(0, getIntent().getLongExtra(EXTRA_RUNTIME_TICKS, 0)) / 10000L;
        pendingAudioIndex = getIntent().getIntExtra(EXTRA_AUDIO_INDEX, -1);
        if (b != null) startMs = b.getLong("playback_position_ms", startMs);
        startMs = Math.max(0, startMs);
        lastKnownPositionMs = startMs;
        pendingSeekMs = startMs > 0 ? startMs : -1;
        // New native intents freeze account and connection before an async resolver can outlive its caller.
        reportingAccount = new Server();
        if (getIntent().hasExtra(EXTRA_REPORT_USER_ID)) {
            reportingAccount.id = serverId;
            reportingAccount.url = getIntent().getStringExtra(EXTRA_REPORT_URL);
            reportingAccount.userId = getIntent().getStringExtra(EXTRA_REPORT_USER_ID);
            reportingAccount.userAgent = getIntent().getStringExtra(EXTRA_REPORT_USER_AGENT);
            reportingAccount.deviceId = getIntent().getStringExtra(EXTRA_REPORT_DEVICE_ID);
            // 固定身份：不再从 Intent 带入可伪装 UA
        } else {
            // Compatibility with older launchers: freeze once, never query the store during reporting.
            reportingAccount = EmbyApi.playbackServer(PocketApp.store().server(serverId));
        }
        newReporter();

        core = getIntent().getStringExtra(EXTRA_CORE);
        boolean forced = core != null && !core.isEmpty();
        if (!forced) core = resolveCore(this);
        if (CORE_MPV.equals(core) && !isMpvAvailable()) core = CORE_EXO;
        // AC-3 / E-AC-3 / DTS / TrueHD: ExoPlayer has no decoder for these and most phones do
        // not either. Switching to mpv up front avoids a failed playback, an error toast and a
        // re-open; an explicit core choice from the user is still respected.
        // Even a pinned ExoPlayer gives way here: without a decoder there is no sound at all, so
        // the switch happens and the user is told why instead of being left with a silent film.
        /*
         * Only give up on ExoPlayer when the app truly cannot decode the audio.
         *
         * The launcher sets EXTRA_AUDIO_UNSUPPORTED from AudioCaps, which since 2.33.0 also
         * considers the bundled FFmpeg extension renderer. Re-checking here means a stale
         * intent (or a build where the extension failed to load) still lands on the right
         * kernel, while an extension-capable build keeps the session in ExoPlayer instead of
         * tearing it down to mpv for no reason.
         */
        boolean audioNeedsMpv = getIntent().getBooleanExtra(EXTRA_AUDIO_UNSUPPORTED, false)
                && !AudioCaps.ffmpegExtension();
        if (CORE_EXO.equals(core) && audioNeedsMpv && isMpvAvailable()) {
            core = CORE_MPV;
            android.util.Log.i("EP_PLAY", "audio needs mpv (no ffmpeg ext); item=" + itemId);
            try {
                android.widget.Toast.makeText(this, "音轨为 AC-3 / DTS 类编码，ExoPlayer 解不了，已用 MPV 播放",
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {}
        }

        buildUi();
        loadTitleLogo();
        android.util.Log.i("EP_PLAY", "onCreate item=" + itemId + " ms=" + startMs + " core=" + core);
        startBackend(core);
        loadContext();
        ui.postDelayed(progressTick, 500);

    }

    public static SharedPreferences prefs() {
        Context c = PocketApp.ctx();
        if (c == null) throw new IllegalStateException("no app context");
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * ExoPlayer is the default again: the FFmpeg extension covers what used to send us to mpv.
     *
     * Before 2.33.0 mpv was the default because ExoPlayer had no AC-3 / E-AC-3 / DTS / TrueHD
     * decoder, so an untouched MKV played silent video. With FfmpegAudioRenderer appended
     * after the MediaCodec renderer those codecs decode in-process, and ExoPlayer is the
     * better citizen: in-process track switching, no context switch, no surface re-creation,
     * and the whole media3 toolchain (cache, HLS/DASH, track selection) stays in play.
     *
     * mpv remains the fallback whenever the extension is unavailable (non-arm64 build, failed
     * .so load), and the user can still pin either core in settings.
     */
    public static String defaultCore() {
        if (!isMpvAvailable()) return CORE_EXO;
        return AudioCaps.ffmpegExtension() ? CORE_EXO : CORE_MPV;
    }

    /** True only when the bundled libmpv actually shipped for this device's ABI. */
    public static boolean isMpvAvailable() {
        try {
            Context c = PocketApp.ctx();
            if (c == null) return false;
            boolean arm64 = false;
            if (Build.SUPPORTED_ABIS != null) {
                for (String a : Build.SUPPORTED_ABIS) {
                    if ("arm64-v8a".equals(a)) { arm64 = true; break; }
                }
            }
            if (!arm64) return false;
            String dir = c.getApplicationInfo().nativeLibraryDir;
            if (dir == null) return false;
            File f = new File(dir, "libmpv.so");
            if (!f.exists() || f.length() < 1024) return false;
            Class.forName("is.xyz.mpv.MPVLib");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Effective core: stored preference, validated against what the device can run. */
    /** Raw setting: "auto", "exo", "mpv", or "" when the user never chose one. */
    public static String coreDefaultChoice() {
        try {
            return PocketApp.store().settings().optString(PREF_CORE_DEFAULT, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** What the settings row shows. */
    public static String coreDefaultLabel() {
        String choice = coreDefaultChoice();
        if (CORE_EXO.equals(choice)) return "ExoPlayer";
        if (CORE_MPV.equals(choice)) return "MPV";
        return "自动";
    }

    /** Persist the preferred player; both the store and the local prefs copy are written. */
    public static void setCoreDefault(String choice) {
        if (choice == null || choice.isEmpty()) return;
        try {
            prefs().edit().putString(PREF_CORE_DEFAULT, choice).apply();
        } catch (Throwable ignored) {}
        try {
            org.json.JSONObject patch = new org.json.JSONObject();
            patch.put(PREF_CORE_DEFAULT, choice);
            PocketApp.store().mergeSettings(patch);
        } catch (Throwable ignored) {}
    }

    public static String resolveCore(Context c) {
        String choice = coreDefaultChoice();
        String core;
        if (CORE_AUTO.equals(choice)) {
            core = defaultCore();
        } else if (CORE_EXO.equals(choice) || CORE_MPV.equals(choice)) {
            core = choice;
        } else {
            // Legacy: before the setting existed the player menu wrote the last core used.
            core = CORE_EXO;
            try {
                core = PocketApp.store().settings().optString(PREF_CORE, defaultCore());
            } catch (Throwable ignored) {}
        }
        if (CORE_MPV.equals(core) && !isMpvAvailable()) core = CORE_EXO;
        return core;
    }

    /* ---------------------------------------------------------------- ui */

private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f};



    private void bumpSpeed(int dir) {
        int at = 0;
        for (int i = 0; i < SPEEDS.length; i++) if (Math.abs(SPEEDS[i] - speed) < 0.001f) at = i;
        int next = Math.max(0, Math.min(SPEEDS.length - 1, at + dir));
        speed = SPEEDS[next];
        if (backend != null) backend.setSpeed(speed);
        updateSpeedViews();
        showChrome();
    }

    private void updateSpeedViews() {
        String label = String.format(java.util.Locale.US,"%.2f",speed).replaceAll("0$", "") + "×";
        
        if (speedPillValue != null) speedPillValue.setText(label);
    }

    /** Chapters + the next episode, taken from the item detail. */
    private void loadContext() {
        final String sid = serverId, iid = itemId;
        if (sid == null || iid == null || iid.isEmpty()) return;
        new Thread(() -> {
            Server s = PocketApp.store().server(sid);
            if (s == null) return;
            JSONObject detail = null;
            try {
                JSONObject r = EmbyApi.itemDetail(s, iid);
                detail = r == null ? null : r.optJSONObject("json");
            } catch (Throwable ignored) {}
            if (detail == null) return;

            final List<float[]> starts = new ArrayList<>();
            final List<String> names = new ArrayList<>();
            final long total = detail.optLong("RunTimeTicks", 0);
            JSONArray chapters = detail.optJSONArray("Chapters");
            if (chapters != null && total > 0) {
                for (int i = 0; i < chapters.length(); i++) {
                    JSONObject c = chapters.optJSONObject(i);
                    if (c == null) continue;
                    long start = c.optLong("StartPositionTicks", 0);
                    starts.add(new float[]{(float) ((double) start / total)});
                    names.add(c.optString("Name", ""));
                }
            }

            String seasonId = detail.optString("ParentId", "");
            int index = detail.optInt("IndexNumber", 0);
            String nextId = "", nextTitle = "", prevId="",prevTitle="";
            final List<JSONObject> queue=new ArrayList<>();
            final int seasonNumber=detail.optInt("ParentIndexNumber",0);
            final String seriesTitle=detail.optString("SeriesName",detail.optString("Name",title));
            /* SeasonName carries the arc title ("长安"), which the danmaku mirrors use as the
               release name instead of "第3季". */
            final String seasonTitle=detail.optString("SeasonName","").trim();
            final String episodeTitle=detail.optString("Type","").equals("Episode")
                    ? "S"+seasonNumber+":E"+index+" · "+detail.optString("Name",title) : title;
            if ("Episode".equals(detail.optString("Type","")) && !seasonId.isEmpty()) {
                /*
                 * 整季取全，而不是只取前 80 集。
                 *
                 * 之前固定 Limit=80，第 111 集两边都落在窗口外：上一集/下一集按钮拿不到 Id
                 * 就一直是半透明不可点，选集列表也不含当前集，所以永远停在第一集。
                 */
                final String episodeFields = "UserData,PrimaryImageAspectRatio,RunTimeTicks,ProductionYear,Container,IndexNumber,ParentIndexNumber,SeriesName,ImageTags,BackdropImageTags,ParentThumbItemId,ParentThumbImageTag,ParentBackdropItemId,ParentBackdropImageTags,ParentPrimaryImageItemId,ParentPrimaryImageTag,SeriesId,SeriesPrimaryImageTag";
                final int pageSize = 200;
                for (int start = 0; start < 4000; start += pageSize) {
                    JSONObject resp = null;
                    try {
                        resp = EmbyApi.items(s, seasonId, "Episode", pageSize, start,
                                "ParentIndexNumber,IndexNumber", null, episodeFields,
                                false, "Ascending");
                    } catch (Throwable ignored) {}
                    JSONObject json = resp == null ? null : resp.optJSONObject("json");
                    JSONArray items = json == null ? null : json.optJSONArray("Items");
                    if (items == null || items.length() == 0) break;
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.optJSONObject(i);
                        if (it != null) queue.add(it);
                    }
                    if (items.length() < pageSize) break;
                }
                // 当前集在队列中的位置：先按 Id 找，找不到再退回 IndexNumber 匹配。
                int pos = -1;
                for (int i = 0; i < queue.size(); i++) {
                    if (queue.get(i).optString("Id", "").equals(itemId)) { pos = i; break; }
                }
                if (pos < 0) {
                    for (int i = 0; i < queue.size(); i++) {
                        if (queue.get(i).optInt("IndexNumber", -1) == index) { pos = i; break; }
                    }
                }
                if (pos > 0) {
                    JSONObject prev = queue.get(pos - 1);
                    prevId = prev.optString("Id", "");
                    prevTitle = HomePage.displayTitle(prev);
                }
                if (pos >= 0 && pos < queue.size() - 1) {
                    JSONObject next = queue.get(pos + 1);
                    nextId = next.optString("Id", "");
                    nextTitle = HomePage.displayTitle(next);
                }
            }
            final String fNext = nextId, fTitle = nextTitle, fPrevious=prevId,fPreviousTitle=prevTitle;
            final List<AudioTracks.Track> fAudio = AudioTracks.parse(detail, mediaSourceId);
            final List<Subtitles.Track> fSubs = Subtitles.parse(detail, mediaSourceId);
            final JSONObject fDetail = detail;
            ui.post(() -> {
                if(released||isFinishing()) return;
                audioTracks.clear();
                audioTracks.addAll(fAudio);
                audioTracksLoaded = true;
                subtitleTracks.clear();
                subtitleTracks.addAll(fSubs);
                subtitleTracksLoaded = true;
                itemDetail = fDetail;
                // 杜比视界 P5：用户开了修正档就直接换到 mpv + gpu-next（Hills 同一个判断）
                if (dvWantsMpv() && !CORE_MPV.equals(core) && !dvSwitched) {
                    dvSwitched = true;
                    onInfo("杜比视界 P5 片源，已按设置切到 MPV 重新上色");
                    switchCore(CORE_MPV, false);
                    return;
                }
                // 已经在用 MPV、片源是 P5、但修正档还关着 → 颜色必然是灰的/发绿，自动开硬件修正
                if (!dvSwitched && needsDvCorrection() && "off".equals(MpvPrefs.dvCorrection(this))
                        && CORE_MPV.equals(core) && isMpvAvailable()) {
                    dvSwitched = true;
                    MpvPrefs.setDvCorrection(this, "hw");
                    onInfo("检测到杜比视界 P5，已自动开启重新上色（硬件修正）");
                    reopenCurrentCore();
                    return;
                }
                restoreAudioTrack();
                restoreSubtitle();
                if (total > 0 && fetchedDuration <= 0) fetchedDuration = total / 10000L;
                chapterStarts.clear();
                chapterNames.clear();
                chapterStarts.addAll(starts);
                chapterNames.addAll(names);
                nextItemId = fNext;
                nextItemTitle = fTitle;
                previousItemId=fPrevious;previousItemTitle=fPreviousTitle;
                episodeQueue.clear();episodeQueue.addAll(queue);
                titleView.setText(seriesTitle);captionView.setText(episodeTitle);
                if(danmaku!=null)danmaku.metadata(seriesTitle,index,seasonNumber,seasonTitle);
                if(nextChip!=null) nextChip.setAlpha(fNext.isEmpty()?.4f:1f);
                if(nextChip!=null) preloadReady = nextItemId.isEmpty() ? false : preloadReady;
                tintNextChip();
                if(previousButton!=null) previousButton.setAlpha(fPrevious.isEmpty()?.4f:1f);
            });
        }, "player-context").start();
    }

    /**
     * Gold means "the next episode is already on disk", so the switch will be instant.
     * Grey stays grey: no next episode, or nothing cached yet.
     */
    private void tintNextChip() {
        if (nextChip == null) return;
        boolean hasNext = nextItemId != null && !nextItemId.isEmpty();
        if (!hasNext) {
            nextChip.setColorFilter(null);
            nextChip.setAlpha(.4f);
            nextChip.setContentDescription("下一集，没有更多剧集");
            return;
        }
        nextChip.setAlpha(1f);
        if (preloadReady) {
            nextChip.setColorFilter(Ui.ACCENT);
            nextChip.setContentDescription("下一集，已预加载");
        } else {
            nextChip.setColorFilter(null);
            nextChip.setContentDescription("下一集");
        }
    }

    private String chapterNameAt(long ms) {
        if (chapterStarts.isEmpty()) return "";
        long duration = effectiveDuration();
        if (duration <= 0) return "";
        float f = ms / (float) duration;
        int best = -1;
        for (int i = 0; i < chapterStarts.size(); i++) {
            if (chapterStarts.get(i)[0] <= f) best = i;
        }
        return best < 0 || best >= chapterNames.size() ? "" : chapterNames.get(best);
    }

    private void playNext() {
        if (nextItemId == null || nextItemId.isEmpty()) return;
        if (backend instanceof com.yamada.embypocket.play.ExoBackend
                && ((com.yamada.embypocket.play.ExoBackend) backend).seekToAppendedNext()) {
            adoptQueuedEpisode(nextItemId, nextItemTitle);
            return;
        }
        switchEpisode(nextItemId, nextItemTitle);
    }

    /** Same bookkeeping as applyEpisode, but the player keeps running: no re-open, no buffer. */
    private void adoptQueuedEpisode(String item, String name) {
        if (playbackReport != null && !playbackReport.isStopped()) {
            playbackReport.duration(effectiveDuration());
            playbackReport.finish(reportPosition(), true, effectiveDuration() > 0, curVol <= 0, false);
        }
        ++backendGeneration;
        itemId = item;
        title = name == null ? "" : name;
        startMs = 0;
        lastKnownPositionMs = 0;
        pendingSeekMs = 0;
        positionObserved = false;
        everPrepared = false;
        preparedFlag = false;
        terminalEnded = false;
        playbackFailed = false;
        preloadFired = false;
        preloadAttempts = 0;
        preloadNote = "未触发";
        preloadReady = false;
        nextItemId = "";
        nextItemTitle = "";
        tintNextChip();
        newReporter();
        loadContext();
    }

    /**
     * Queues the next episode inside ExoPlayer so it is already prepared when the user
     * switches. Falls back to nothing for mpv, which has no equivalent in stock libmpv.
     */
    private void maybePreloadNext(long position, long duration) {
        final String preloadCore = CORE_MPV.equals(core) ? "mpv" : "exo";
        if (!PreloadNext.enabled(this, preloadCore)) { preloadNote = "已关闭"; return; }
        if (position <= 0 || duration <= 0) return;
        if (nextItemId == null || nextItemId.isEmpty()) { preloadNote = "没有下一集"; return; }
        if (preloadAttempts >= 3) return;
        int percent = Math.min(100, PreloadNext.startPercent(this, preloadCore) + preloadAttempts * 4);
        if (position * 100 < duration * percent) return;
        final boolean exo = backend instanceof com.yamada.embypocket.play.ExoBackend;
        if (!exo && !CORE_MPV.equals(core)) { preloadNote = "当前内核不支持"; return; }
        Server account = reportingAccount != null ? reportingAccount : PocketApp.store().server(serverId);
        if (account == null) { preloadNote = "未登录"; return; }
        preloadAttempts++;
        preloadFired = true;
        preloadNote = "正在准备下一集…";
        final String target = nextItemId;
        final String targetName = nextItemTitle;
        new Thread(() -> {
            Playback.Target resolved = null;
            try { resolved = Playback.resolve(account, target, ""); } catch (Throwable ignored) {}
            final String url = resolved == null || resolved.url == null ? "" : resolved.url;
            if (url.isEmpty()) { ui.post(() -> { preloadNote = "解析不到下一集"; }); return; }
            if (exo) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || released) return;
                    boolean ok = ((com.yamada.embypocket.play.ExoBackend) backend)
                            .appendNext(url, targetName);
                    preloadReady = ok;
                    preloadNote = ok ? "已排队，切集秒开" : "排队失败";
                    tintNextChip();
                    android.util.Log.i("EP_PRELOAD", ok ? "queued next episode" : "queue failed");
                });
            } else {
                // mpv has no player-side prefetcher: fetch the head to disk, the proxy serves it
                // ahead of the network when the episode is opened.
                long written = PreloadNext.downloadHead(this, account, url,
                        PreloadNext.maxMs(this, "mpv"));
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || released) return;
                    preloadReady = written > 0;
                    preloadNote = written > 0
                            ? "已缓存 " + PreloadNext.formatSize(written)
                            : "下载失败";
                    tintNextChip();
                    android.util.Log.i("EP_PRELOAD", "mpv head " + written);
                });
            }
        }, "next-episode-preload").start();
    }

    private boolean autoNext() {
        try { return prefs().getBoolean("auto_next", true); } catch (Throwable t) { return true; }
    }

    private void enterPip() {
        if(drawer!=null) drawer.closeImmediately();
        if (Build.VERSION.SDK_INT < 26) { toast("系统不支持画中画"); return; }
        try {
            android.util.Rational ratio = videoW > 0 && videoH > 0
                    ? new android.util.Rational(videoW, videoH)
                    : new android.util.Rational(16, 9);
            android.app.PictureInPictureParams params =
                    new android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).build();
            enterPictureInPictureMode(params);
        } catch (Throwable t) {
            toast("画中画失败: " + t);
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        if (inPip) {
            wasPip=true;
            if(drawer!=null) drawer.closeImmediately();
            setChromeVisible(false);
            subView.setVisibility(View.GONE);
        } else {
            subView.setVisibility(View.VISIBLE);
            showChrome();
        }
    }

    /** Every double tap on the video toggles pause/play; never seeks. */
    private void doubleTap(float x,int width) {
        if(locked) return;
        togglePlay();
        showHud(explicitPaused?"暂停":"继续播放",fmt(reportPosition()),0);
        hideHudSoon();
    }
    /* ------------------------------------------------------------- chrome/ui */

    private FlipClockView clock;
    private TextView durationView, captionView, hudTitle, hudValue;
    private android.widget.ImageView lockChip;
    private LinearLayout seekRow, transportRow, optionsRow;
    private int safeLeft,safeRight,safeTop,safeBottom;
    private float osdScale=1f;
    private View gestureLayer, hudBox, leftRail, hudBarFill;
    private boolean locked;
    private long seekBasePos, seekTargetPos;
    private boolean wasPip;
    private boolean manualPortrait;
    private boolean seeking;
    private float touchDownX, touchDownY;
    private float gestureBrightness;
    private int gestureVolume;

    private final PlayerGestures gestures = new PlayerGestures(28);

    private ChapterBar chapterBar;
    private View speedPill;
    private TextView speedPillValue;
    private android.widget.ImageView nextChip;
    /** True once the next episode's head is actually sitting in the disk cache. */
    private boolean preloadReady;
    /** Manual attempts made this playback; a failure may be retried a couple of times. */
    private int preloadAttempts;
    /** Last preload outcome, shown in the player menu so it is never a mystery. */
    private String preloadNote = "未触发";
    private String previousItemId="", previousItemTitle="";
    private final List<JSONObject> episodeQueue=new ArrayList<>();
    private final List<float[]> chapterStarts = new ArrayList<>();
    private final List<String> chapterNames = new ArrayList<>();
    private String nextItemId = "", nextItemTitle = "";
    /** Preload fires once per playback, at the configured percentage of the runtime. */
    private boolean preloadFired;
    private long lastTapAt;
    private float lastTapX;
    private final Runnable singleTap = () -> { if (!locked) toggleChrome(); };

    private android.graphics.drawable.Drawable osdCapsule() {
        // 全屏播放界面不跟随页面主题：始终是深色磨砂影院胶囊。
        // （液态玻璃的折射会在动画面板下糊成彩边，莫奈/白天的实心底又会白底白字。）
        Theme t = Theme.get();
        int rim = t.day ? 0x30FFFFFF : 0x2EFFFFFF;
        return Ui.roundStroke(0xB812151E, dp(99), Math.max(1, Ui.dp(this, 0.75f)), rim);
    }

    private static int mixColor(int a, int b, float ratio) {
        float k = Math.max(0f, Math.min(1f, ratio));
        return Color.rgb(
                Math.round(Color.red(a) * (1f - k) + Color.red(b) * k),
                Math.round(Color.green(a) * (1f - k) + Color.green(b) * k),
                Math.round(Color.blue(a) * (1f - k) + Color.blue(b) * k));
    }

    private View buildSpeedPill() {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(0,dp(5),0,dp(5));
        pill.setBackground(osdCapsule());
        TextView plus=plainText("+",24f,false);
        plus.setGravity(Gravity.CENTER);
        plus.setContentDescription("加快播放速度");
        plus.setOnClickListener(v -> bumpSpeed(1));
        pill.addView(plus,new LinearLayout.LayoutParams(-1,0,1f));
        speedPillValue=plainText("1.0×",14f,false);
        speedPillValue.setGravity(Gravity.CENTER);
        speedPillValue.setOnClickListener(v -> pickSpeed());
        pill.addView(speedPillValue,new LinearLayout.LayoutParams(-1,0,1f));
        TextView minus=plainText("−",24f,false);
        minus.setGravity(Gravity.CENTER);
        minus.setContentDescription("减慢播放速度");
        minus.setOnClickListener(v -> bumpSpeed(-1));
        pill.addView(minus,new LinearLayout.LayoutParams(-1,0,1f));
        return pill;
    }

    /** Pulls the item's Logo image and swaps it in for the text title, silently failing to text. */
    private void loadTitleLogo() {
        final Server server = logoServer();
        final String id = itemId;
        if (server == null || id == null || id.isEmpty()) return;
        // The detail page already downloaded this exact url; ImgLoader answers from memory.
        final TitleArt.Entry known = TitleArt.recall(serverId != null ? serverId : server.id, id);
        if (known != null) {
            final java.util.Map<String, String> knownHeaders = EmbyApi.headers(server, false);
            ui.post(() -> applyTitleLogo(known.url, knownHeaders, known.width));
            return;
        }
        new Thread(() -> {
            JSONObject response = null;
            try { response = EmbyApi.itemDetail(server, id); } catch (Throwable ignored) {}
            // itemDetail returns the transport envelope; the item itself lives under "json".
            final JSONObject detail = response != null && response.optBoolean("ok", false)
                    ? response.optJSONObject("json") : null;
            final JSONObject logo = DetailData.logo(detail);
            android.util.Log.i("EP_LOGO", "title logo item=" + id
                    + " ok=" + (detail != null)
                    + " tags=" + (detail == null ? "-" : String.valueOf(detail.optJSONObject("ImageTags")))
                    + " picked=" + (logo == null ? "none" : logo.optString("ItemId", "?")));
            if (logo == null) return;
            if (logo == null) return;
            final String logoId = logo.optString("ItemId", id);
            final String tag = logo.optString("Tag", "");
            if (logoId.isEmpty() || tag.isEmpty()) return;
            final String url = EmbyApi.imageUrl(server, logoId, logo.optString("Type", "Logo"), tag, 640);
            final java.util.Map<String, String> headers = EmbyApi.headers(server, false);
            android.util.Log.i("EP_LOGO", "logo request url=" + url
                    + " token=" + (server.token != null && !server.token.isEmpty()));
            ui.post(() -> applyTitleLogo(url, headers, 640));
        }, "player-logo").start();
    }

    /** Shows the wordmark and hides the text title once the bitmap is in. */
    private void applyTitleLogo(String url, java.util.Map<String, String> headers, int maxWidth) {
        if (released || titleLogo == null || url == null || url.isEmpty()) return;
        ImgLoader.load(url, headers, Math.max(1, maxWidth), titleLogo, new ImgLoader.Cb() {
            public void ok(android.graphics.Bitmap bitmap) {
                if (released || titleLogo == null || titleView == null) return;
                titleLogo.setVisibility(View.VISIBLE);
                titleView.setVisibility(View.GONE);
            }
            public void fail() {
                android.util.Log.w("EP_LOGO", "title logo download failed: " + url);
            }
        });
    }

    /**
     * Account the image request should be signed with. The reporting snapshot is built from intent
     * extras and carries no token, so prefer the stored record - without a token both the api_key
     * in the url and the X-Emby-Token header are missing and the server answers 401.
     */
    private Server logoServer() {
        try {
            Server stored = PocketApp.store().server(serverId);
            if (stored != null && stored.token != null && !stored.token.isEmpty()) return stored;
            if (reportingAccount != null && reportingAccount.userId != null && !reportingAccount.userId.isEmpty())
                return reportingAccount;
            return stored;
        } catch (Throwable t) {
            return null;
        }
    }

    private View buildTopBar() {
        LinearLayout bar=new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10),dp(4),dp(6),dp(4));
        bar.setBackground(osdCapsule());
        android.widget.ImageView back=icon(PlayerIcons.BACK,"返回",22);
        back.setOnClickListener(v -> finish());
        bar.addView(back,new LinearLayout.LayoutParams(dp(36),-1));
        titleView=plainText(title==null?"":title,18f,true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams titleLp=new LinearLayout.LayoutParams(0,-1,1f);
        titleLp.leftMargin=dp(12);
        titleLp.rightMargin=dp(16);
        // The wordmark the server ships for this title sits exactly where the name is drawn;
        // the text stays as the fallback for libraries that have no Logo image.
        FrameLayout titleHost=new FrameLayout(this);
        titleHost.addView(titleView,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER_VERTICAL));
        titleLogo=new ImageView(this);
        titleLogo.setScaleType(ImageView.ScaleType.FIT_START);
        titleLogo.setVisibility(View.GONE);
        FrameLayout.LayoutParams logoLp=new FrameLayout.LayoutParams(-2,dp(38),Gravity.START|Gravity.CENTER_VERTICAL);
        titleHost.addView(titleLogo,logoLp);
        bar.addView(titleHost,titleLp);
        bufferRateView=plainText("0.0 KB/s",11f,false);
        bufferRateView.setSingleLine(true);
        bufferRateView.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rateLp=new LinearLayout.LayoutParams(-2,-1);
        rateLp.rightMargin=dp(10);
        bar.addView(bufferRateView,rateLp);
        UiStyle.protect(bufferRateView);
        // 解码模式徽标（照 Hills）：只在 MPV 内核下显示，点一下循环 HW → HW+ → SW → Auto
        hwChip = new TextView(this);
        hwChip.setTextSize(11.5f);
        hwChip.setTypeface(null, Typeface.BOLD);
        hwChip.setIncludeFontPadding(false);
        hwChip.setGravity(Gravity.CENTER);
        hwChip.setPadding(dp(9), dp(4), dp(9), dp(4));
        hwChip.setBackground(Ui.roundStroke(0x5510141B, dp(99), Math.max(1, Ui.dp(this, 0.7f)), 0x33FFFFFF));
        hwChip.setContentDescription("MPV 解码模式，点按切换");
        hwChip.setOnClickListener(v -> cycleHwdec());
        LinearLayout.LayoutParams hwLp = new LinearLayout.LayoutParams(-2, dp(30));
        hwLp.rightMargin = dp(6);
        bar.addView(hwChip, hwLp);
        // The framed icon is the aspect control: one tap walks fit -> crop -> 16:9 -> 4:3 -> fit.
        cropButton=icon(PlayerIcons.CROP,"画幅 / 裁剪",24);
        cropButton.setOnClickListener(v -> cycleVideoLayout());
        bar.addView(cropButton,new LinearLayout.LayoutParams(dp(52),-1));
        android.widget.ImageView pip=icon(PlayerIcons.PIP,"画中画",24);
        pip.setOnClickListener(v -> enterPip());
        bar.addView(pip,new LinearLayout.LayoutParams(dp(52),-1));
        android.widget.ImageView menu=icon(PlayerIcons.MORE,"更多播放选项",24);
        menu.setOnClickListener(v -> showMenu());
        bar.addView(menu,new LinearLayout.LayoutParams(dp(44),-1));
        return bar;
    }

    private View buildLeftRail() {
        LinearLayout rail=new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setGravity(Gravity.CENTER);
        rail.setBackground(osdCapsule());
        android.widget.ImageView shot=icon(PlayerIcons.CAMERA,"截图",22);
        shot.setOnClickListener(v -> captureFrame());
        rail.addView(shot,new LinearLayout.LayoutParams(-1,dp(40)));
        rail.addView(new View(this),new LinearLayout.LayoutParams(1,0,1f));
        lockButton=icon(PlayerIcons.UNLOCK,"锁定控制",24);
        lockButton.setOnClickListener(v -> setLocked(true));
        rail.addView(lockButton,new LinearLayout.LayoutParams(-1,dp(40)));
        return rail;
    }

    /** Overlay container fills the viewport; its individual rows have reference anchors. */
    private View buildBottomBar() {
        FrameLayout bar=new FrameLayout(this);
        captionView=plainText(title==null?"":title,19f,false);
        captionView.setSingleLine(true);
        captionView.setEllipsize(TextUtils.TruncateAt.END);
        captionView.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(captionView,new FrameLayout.LayoutParams(1,1));

        /*
         * Times sit in their own row under the bar. With the clock on the left and the
         * duration on the right, the bar was squeezed between them and could never be
         * centred - and the whole thing shifted whenever a digit changed width.
         */
        seekRow=new LinearLayout(this);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        clock=new FlipClockView(this);
        clock.setTextSize(13f);
        clock.setTextColor(Color.WHITE);
        clock.setText("00:00");
        seekRow.addView(clock,new LinearLayout.LayoutParams(-2,-2));
        durationView=plainText("00:00",13f,false);
        durationView.setGravity(Gravity.END);
        durationView.setSingleLine(true);
        durationView.setTypeface(Typeface.create(Typeface.MONOSPACE,Typeface.BOLD));
        FrameLayout seekHost=new FrameLayout(this);
        LinearLayout.LayoutParams seekLp=new LinearLayout.LayoutParams(0,-1,1f);
        seekLp.leftMargin=dp(12);
        seekLp.rightMargin=dp(12);
        seekRow.addView(seekHost,seekLp);
        seekRow.addView(durationView,new LinearLayout.LayoutParams(-2,-2));
        seek=new SeekBar(this);
        seek.setMax(1000);
        configureSeekAppearance();
        seekHost.addView(seek,new FrameLayout.LayoutParams(-1,-1));
        // Grass skin only: the sticker rides on top of the bar, drawn outside its bounds.
        seekRow.setClipChildren(false);
        seekHost.setClipChildren(false);
        shinOverlay=new ImageView(this);
        shinOverlay.setVisibility(View.GONE);
        shinOverlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams shinLp=new FrameLayout.LayoutParams(dp(42),dp(42));
        shinLp.gravity=Gravity.TOP|Gravity.START;
        seekHost.addView(shinOverlay,shinLp);
        // No chapter tick rail: the scrub bar itself carries played / buffered in two tones.
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb,int value,boolean fromUser) {
                if(fromUser&&effectiveDuration()>0) {
                    long target=effectiveDuration()*value/1000;
                    clock.setText(fmt(target));
                    String chapter=chapterNameAt(target);
                    if(!chapter.isEmpty()) showHud(chapter,fmt(target),target/(float)effectiveDuration());
                }
            }
            public void onStartTrackingTouch(SeekBar sb) {
                dragging=true;ui.removeCallbacks(hideChrome);
            }
            public void onStopTrackingTouch(SeekBar sb) {
                long d=effectiveDuration();
                if(d>0&&backend!=null) seekToReported(d*sb.getProgress()/1000);
                dragging=false;ui.postDelayed(hideChrome, CHROME_HIDE_MS);
            }
        });
        bar.setClipChildren(false);
        bar.addView(seekRow,new FrameLayout.LayoutParams(1,1));

        transportRow=new LinearLayout(this);
        transportRow.setGravity(Gravity.CENTER_VERTICAL);
        transportRow.setPadding(dp(6),0,dp(6),0);
        transportRow.setBackground(osdCapsule());
        previousButton=icon(PlayerIcons.PREVIOUS,"上一集",22);
        previousButton.setOnClickListener(v -> {if(!previousItemId.isEmpty()) playPrevious();});

        transportRow.addView(previousButton,new LinearLayout.LayoutParams(0,-1,1f));
        btnPlay=icon(PlayerIcons.PAUSE,"播放 / 暂停",24);
        btnPlay.setOnClickListener(v -> togglePlay());
        transportRow.addView(btnPlay,new LinearLayout.LayoutParams(0,-1,1f));
        nextChip=icon(PlayerIcons.NEXT,"下一集",22);
        nextChip.setAlpha(.4f);
        nextChip.setOnClickListener(v -> {if(!nextItemId.isEmpty()) playNext();});

        transportRow.addView(nextChip,new LinearLayout.LayoutParams(0,-1,1f));
        bar.addView(transportRow,new FrameLayout.LayoutParams(1,1));

        optionsRow=new LinearLayout(this);
        optionsRow.setGravity(Gravity.CENTER_VERTICAL);
        optionsRow.setPadding(dp(6),0,dp(6),0);
        optionsRow.setBackground(osdCapsule());
        btnDanmaku=icon(PlayerIcons.DANMAKU,"弹幕",22);
        optionsRow.addView(btnDanmaku,new LinearLayout.LayoutParams(0,-1,1f));
        btnAudio=icon(PlayerIcons.AUDIO,"音轨",22);
        btnAudio.setOnClickListener(v -> pickAudio());
        optionsRow.addView(btnAudio,new LinearLayout.LayoutParams(0,-1,1f));
        btnSub=icon(PlayerIcons.SUBTITLE,"字幕",22);
        btnSub.setOnClickListener(v -> pickSubtitle());
        optionsRow.addView(btnSub,new LinearLayout.LayoutParams(0,-1,1f));
        android.widget.ImageView queue=icon(PlayerIcons.QUEUE,"选集 / 播放列表",22);
        queue.setOnClickListener(v -> showEpisodeQueue());
        optionsRow.addView(queue,new LinearLayout.LayoutParams(0,-1,1f));
        bar.addView(optionsRow,new FrameLayout.LayoutParams(1,1));
        return bar;
    }

    private TextView plainText(String label,float size,boolean bold) {
        TextView v=new TextView(this);
        v.setText(label);v.setTextSize(size);v.setTextColor(Color.WHITE);
        v.setTypeface(null,bold?Typeface.BOLD:Typeface.NORMAL);
        v.setIncludeFontPadding(false);
        v.setShadowLayer(dp(2),0,dp(1),0xAA000000);
        return v;
    }

    /**
     * Keeps the sticker on the playhead, standing on the bar. It is a sibling of the SeekBar,
     * so nothing clips it: its feet sit exactly on the bar's top edge.
     */
    private void placeShin(int played) {
        if (!ensureShinVisible()) return;
        positionShin(Math.max(0f, Math.min(1f, played / 1000f)));
    }

    /** Creates/shows the sticker when the grass skin is active; hides it otherwise. */
    private boolean ensureShinVisible() {
        if (shinOverlay == null) return false;
        String style = SeekSkin.current(this);
        if (!SeekSkin.hasSticker(style)) {
            if (shinOverlay.getVisibility() != View.GONE) shinOverlay.setVisibility(View.GONE);
            return false;
        }
        if (!style.equals(shinStyle) || shinOverlay.getDrawable() == null) {
            android.graphics.drawable.Drawable d =
                    SeekSkin.GifThumb.create(this, SeekSkin.thumbAsset(style), dp(42));
            if (d == null) return false;
            shinOverlay.setImageDrawable(d);
            shinStyle = style;
        }
        if (shinOverlay.getVisibility() != View.VISIBLE) shinOverlay.setVisibility(View.VISIBLE);
        return true;
    }

    private void positionShin(float fraction) {
        int track = seek.getWidth() - seek.getPaddingLeft() - seek.getPaddingRight();
        if (track <= 0) return;
        float centerX = seek.getPaddingLeft() + track * Math.max(0f, Math.min(1f, fraction));
        int size = shinOverlay.getWidth() <= 0 ? dp(42) : shinOverlay.getWidth();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) shinOverlay.getLayoutParams();
        lp.leftMargin = Math.round(centerX - size / 2f);
        // Feet rest on the bar's top edge, body above it.
        lp.topMargin = Math.round(seek.getTop() + seek.getHeight() / 2f - dp(5) - size);
        shinOverlay.setLayoutParams(lp);
    }

    /** 30 fps follow so the runner moves smoothly instead of jumping twice a second. */
    private final Runnable shinTick = new Runnable() {
        @Override public void run() {
            if (released || isFinishing()) return;
            if (!ensureShinVisible()) return;
            long d = effectiveDuration();
            if (d > 0) positionShin(smoothedPosition(d) / (float) d);
            ui.postDelayed(this, 33);
        }
    };

    private void startShinTicker() {
        ui.removeCallbacks(shinTick);
        if (SeekSkin.hasSticker(SeekSkin.current(this))) ui.post(shinTick);
    }

    private void configureSeekAppearance() {
        // Both looks live in SeekSkin; the classic one is the default.
        SeekSkin.apply(this, seek, SeekSkin.current(this));
        placeShin(lastDrawnProgress);
        startShinTicker();
    }

    private void configureReferenceWindow() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=28) {
            WindowManager.LayoutParams lp=getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        if(Build.VERSION.SDK_INT>=29) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        updateSystemBars();
        root.setOnApplyWindowInsetsListener((v,insets) -> {
            safeLeft=0;safeRight=0;safeTop=0;safeBottom=0;
            if(Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets cut=insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.displayCutout());
                safeLeft=cut.left;safeRight=cut.right;
                safeTop=cut.top;safeBottom=cut.bottom;
            } else if(insets.getDisplayCutout()!=null) {
                safeTop=insets.getDisplayCutout().getSafeInsetTop();
                safeLeft=insets.getDisplayCutout().getSafeInsetLeft();
                safeRight=insets.getDisplayCutout().getSafeInsetRight();
                safeBottom=insets.getDisplayCutout().getSafeInsetBottom();
            }
            if(drawer!=null) drawer.setSafeInsets(safeLeft,safeTop,safeRight,safeBottom);
            layoutReferenceChrome();
            return insets;
        });
        root.requestApplyInsets();
    }

    private void updateSystemBars() {
        int flags=View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                |View.SYSTEM_UI_FLAG_FULLSCREEN
                |View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                |View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private void place(View view,int kind) {
        PlayerOsdGeometry.Box box=PlayerOsdGeometry.box(kind,root.getWidth(),root.getHeight(),safeLeft,safeTop,safeRight,safeBottom);
        FrameLayout.LayoutParams old=(FrameLayout.LayoutParams)view.getLayoutParams();
        if(old.width==box.w&&old.height==box.h&&old.leftMargin==box.x&&old.topMargin==box.y) return;
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(box.w,box.h);
        p.leftMargin=box.x;p.topMargin=box.y;
        view.setLayoutParams(p);
    }

    private void layoutReferenceChrome() {
        int width=root.getWidth(),height=root.getHeight();
        if(width<=0||height<=0) return;
        osdScale=PlayerOsdGeometry.scale(width,height)/getResources().getDisplayMetrics().density;
        place(chromeTop,PlayerOsdGeometry.TOP);
        place(captionView,PlayerOsdGeometry.CAPTION);
        place(seekRow,PlayerOsdGeometry.SEEK);
        place(transportRow,PlayerOsdGeometry.TRANSPORT);
        place(optionsRow,PlayerOsdGeometry.OPTIONS);
        place(leftRail,PlayerOsdGeometry.LEFT);
        place(speedPill,PlayerOsdGeometry.SPEED);
        place(lockChip,PlayerOsdGeometry.UNLOCK);
        titleView.setTextSize(18f*osdScale);
        if(titleLogo!=null&&titleLogo.getLayoutParams()!=null){titleLogo.getLayoutParams().height=Math.round(dp(38)*osdScale);titleLogo.requestLayout();}
        captionView.setTextSize(19f*osdScale);
        clock.setTextSize(13f*osdScale);
        durationView.setTextSize(13f*osdScale);
        speedPillValue.setTextSize(14f*osdScale);
        resizeIcons(chromeTop);resizeIcons(chromeBottom);resizeIcons(leftRail);
        resizeIcons(lockChip);
        // resizeIcons keeps the drawable but not the state tint, so re-assert the aspect state
        // after every geometry pass (rotation, insets, aspect change).
        updateCropIcon();
    }

    private void resizeIcons(View view) {
        if(view instanceof android.widget.ImageView) {
            android.graphics.drawable.Drawable drawable=((android.widget.ImageView)view).getDrawable();
            if(drawable instanceof PlayerIcons&&((PlayerIcons)drawable).setViewportDp((view==btnPlay?26:24)*osdScale)) {
                android.widget.ImageView image=(android.widget.ImageView)view;
                image.setImageDrawable(null);image.setImageDrawable(drawable);
            }
        }
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) resizeIcons(group.getChildAt(i));
        }
    }

    private void playPrevious() {
        if(previousItemId.isEmpty()) return;
        switchEpisode(previousItemId, previousItemTitle);
    }

    /**
     * Swap the playing item inside this Activity: resolve the new stream, restart the same
     * core, and rebuild the reporting session. No trip back to the detail page, no second
     * copy of the player in the back stack.
     */
    private void switchEpisode(final String item, final String name) {
        final Server s = PocketApp.store().server(serverId);
        if (s == null) return;
        toast((name == null || name.isEmpty() ? "切换剧集" : name) + " · 加载中");
        new Thread(() -> {
            Playback.Target target = null;
            try { target = Playback.resolve(s, item, ""); } catch (Throwable ignored) {}
            final Playback.Target resolved = target;
            ui.post(() -> applyEpisode(s, item, name, resolved));
        }, "episode-switch").start();
    }

    private void applyEpisode(Server s, String item, String name, Playback.Target target) {
        if (released || isFinishing() || target == null || target.url == null || target.url.isEmpty()) {
            if (!released && !isFinishing()) toast("这一集暂时取不到播放地址");
            return;
        }
        // Close the previous playback report cleanly, then start a fresh one for the new item.
        if (playbackReport != null && !playbackReport.isStopped()) {
            playbackReport.duration(effectiveDuration());
            playbackReport.finish(reportPosition(), true, effectiveDuration() > 0, curVol <= 0, false);
        }
        ++backendGeneration;
        itemId = item;
        title = name == null ? "" : name;
        url = target.url;
        mediaSourceId = target.mediaSourceId;
        playSessionId = target.playSessionId;
        liveStreamId = target.liveStreamId;
        playMethod = target.playMethod;
        subUrl = "";
        subLang = "";
        startMs = 0;
        lastKnownPositionMs = 0;
        pendingSeekMs = 0;
        positionObserved = false;
        everPrepared = false;
        preparedFlag = false;
        terminalEnded = false;
        playbackFailed = false;
        preloadFired = false;
        preloadAttempts = 0;
        preloadNote = "未触发";
        fetchedDuration = target.runtimeTicks / 10_000L;
        audioTracks.clear();
        subtitleTracks.clear();
        audioTracksLoaded = false;
        subtitleTracksLoaded = false;
        nextItemId = "";
        nextItemTitle = "";
        previousItemId = "";
        previousItemTitle = "";
        episodeQueue.clear();
        if (nextChip != null) nextChip.setAlpha(.4f);
        preloadReady = false;
        tintNextChip();
        if (previousButton != null) previousButton.setAlpha(.4f);
        newReporter();
        startBackend(core);
        loadContext();
        try { ResumeHidden.forget(this, s, item); } catch (Throwable ignored) {}
    }

    private void showEpisodeQueue() {
        if(episodeQueue.isEmpty()) {
            toast("这部影片没有可选剧集");return;
        }
        final String[] labels=new String[episodeQueue.size()];
        final List<PlayerDrawer.Row> choices=new ArrayList<>();
        final Server account=EmbyApi.playbackServer(PocketApp.store().server(serverId));
        final Map<String,String> imageHeaders=account==null?null:EmbyApi.headers(account,false);
        for(int i=0;i<labels.length;i++) {
            JSONObject it=episodeQueue.get(i);
            labels[i]=HomePage.displayTitle(it); // Original Playback.start title is unchanged.
            String label="S"+it.optInt("ParentIndexNumber",0)+":E"+it.optInt("IndexNumber",0)
                    +" · "+it.optString("Name",labels[i]);
            long duration=Math.max(0,it.optLong("RunTimeTicks",0))/10000L;
            boolean current=itemId!=null&&itemId.equals(it.optString("Id",""));
            String detail=(duration>0?fmt(duration):"时长未知")+(current?" · 正在播放":"");
            choices.add(new PlayerDrawer.Row(label,detail,episodeImageUrl(account,it),imageHeaders,current));
        }
        drawer.showChoice("选集",choices,index -> {
            JSONObject it=episodeQueue.get(index);
            if(itemId.equals(it.optString("Id",""))) return;
            Server s=PocketApp.store().server(serverId);
            if(s==null) return;
            JSONObject data=it.optJSONObject("UserData");
            long ticks=data==null?0:data.optLong("PlaybackPositionTicks",0);
            switchEpisode(it.optString("Id",""), labels[index]);
            finish();
        });
    }

    /** Only tagged real artwork; absent metadata leaves an empty thumbnail. */
    private String episodeImageUrl(Server server,JSONObject item) {
        if(server==null) return "";
        String id=item.optString("Id","");
        JSONObject tags=item.optJSONObject("ImageTags");
        if(tags!=null) for(String type:new String[]{"Thumb","Primary","Backdrop"}) {
            String tag=tags.optString(type,"");
            if(!tag.isEmpty()) return EmbyApi.imageUrl(server,id,type,tag,360,0);
        }
        JSONArray backdrops=item.optJSONArray("BackdropImageTags");
        if(backdrops!=null&&!backdrops.optString(0,"").isEmpty())
            return EmbyApi.imageUrl(server,id,"Backdrop",backdrops.optString(0),360,0);
        String parent=item.optString("ParentThumbItemId",""),tag=item.optString("ParentThumbImageTag","");
        if(!parent.isEmpty()&&!tag.isEmpty()) return EmbyApi.imageUrl(server,parent,"Thumb",tag,360,0);
        parent=item.optString("ParentBackdropItemId","");
        backdrops=item.optJSONArray("ParentBackdropImageTags");
        if(!parent.isEmpty()&&backdrops!=null&&!backdrops.optString(0,"").isEmpty())
            return EmbyApi.imageUrl(server,parent,"Backdrop",backdrops.optString(0),360,0);
        parent=item.optString("ParentPrimaryImageItemId","");tag=item.optString("ParentPrimaryImageTag","");
        if(!parent.isEmpty()&&!tag.isEmpty()) return EmbyApi.imageUrl(server,parent,"Primary",tag,360,0);
        parent=item.optString("SeriesId","");tag=item.optString("SeriesPrimaryImageTag","");
        return !parent.isEmpty()&&!tag.isEmpty()?EmbyApi.imageUrl(server,parent,"Primary",tag,360,0):"";
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        UiStyle.role(root, "player");

        videoBox = new FrameLayout(this);
        root.addView(videoBox, new FrameLayout.LayoutParams(-1, -1));

        danmakuView=new DanmakuView(this);
        danmakuView.setClock(new DanmakuView.Clock() {
            public long positionMs(){return backend==null?lastKnownPositionMs:backend.positionMs();}
            public boolean moving(){return backend!=null&&backend.isPlaying()&&!backend.isBuffering()
                    &&!explicitPaused&&!backgrounded&&!released&&!terminalEnded&&!playbackFailed;}
        });
        root.addView(danmakuView,new FrameLayout.LayoutParams(-1,-1));
        UiStyle.protect(danmakuView);

        // Gesture surface sits right on the video; chrome goes above it.
        gestureLayer = new View(this);
        root.addView(gestureLayer, new FrameLayout.LayoutParams(-1, -1));
        gestureLayer.setOnTouchListener(this::onGestureTouch);

        subView = new TextView(this);
        subView.setTextColor(Theme.get().style.subtitleText);
        subView.setTextSize(Theme.get().style.subtitleSize);
        subView.setBackgroundColor(Theme.get().style.subtitleBackground);
        subView.setGravity(Gravity.CENTER);
        subView.setShadowLayer(6f, 0, 2, Color.BLACK);
        subView.setPadding(dp(24), 0, dp(24), 0);
        UiStyle.role(subView, "player.subtitle");
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        sp.bottomMargin = Ui.dp(this, Theme.get().style.subtitleBottom);
        root.addView(subView, sp);

        buffering = new ProgressBar(this);
        root.addView(buffering, new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER));
        bufferCenterText=plainText("缓冲中…",13f,false);
        bufferCenterText.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams bcp=new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER);
        bcp.topMargin=dp(40);root.addView(bufferCenterText,bcp);
        UiStyle.protect(bufferCenterText);

        hudBox = buildHud();
        root.addView(hudBox, new FrameLayout.LayoutParams(dp(196), -2, Gravity.CENTER));

        chromeTop = buildTopBar();
        root.addView(chromeTop, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        leftRail = buildLeftRail();
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                -2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        llp.leftMargin = dp(12);
        root.addView(leftRail, llp);

        chromeBottom = buildBottomBar();
        root.addView(chromeBottom, new FrameLayout.LayoutParams(-1, -1));

        speedPill = buildSpeedPill();
        FrameLayout.LayoutParams spp = new FrameLayout.LayoutParams(
                dp(44), -2, Gravity.END | Gravity.CENTER_VERTICAL);
        spp.rightMargin = dp(8);
        root.addView(speedPill, spp);

        lockChip=icon(PlayerIcons.UNLOCK,"解锁控制",24);
        lockChip.setVisibility(View.GONE);
        lockChip.setOnClickListener(v -> setLocked(false));
        root.addView(lockChip,new FrameLayout.LayoutParams(dp(44),dp(44)));
        // Protect native reference chrome from global style observer: it previously
        // repainted gradients as solid playerBarOpacity sheets and tinted the seek orange.
        for(View overlay:new View[]{chromeTop,chromeBottom,leftRail,speedPill,lockChip,hudBox,gestureLayer,videoBox})
            UiStyle.protect(overlay);
        drawer = new PlayerDrawer(root,videoBox);
        // The frosted panel samples the video frame; tell it when the picture is actually
        // moving so a paused film does not keep the sampler spinning at video rate.
        drawer.setMotion(() -> backend != null && backend.isPlaying() && !explicitPaused
                && !backgrounded && !released && !terminalEnded && !playbackFailed);
        danmaku=new DanmakuController(this,drawer,danmakuView,btnDanmaku);
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> layoutReferenceChrome());
        setContentView(root);
        configureReferenceWindow();
        root.post(this::layoutReferenceChrome);
        UiStyle.applyTree(root, "player");
        ui.postDelayed(hideChrome, CHROME_HIDE_MS);
    }

    private View buildHud() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));
        box.setBackground(Ui.round(0x7A000000, dp(14)));
        box.setVisibility(View.GONE);

        hudTitle = new TextView(this);
        hudTitle.setTextColor(0xFFB9C0C8);
        hudTitle.setTextSize(11);
        hudTitle.setGravity(Gravity.CENTER);
        box.addView(hudTitle);

        hudValue = new TextView(this);
        hudValue.setTextColor(Color.WHITE);
        hudValue.setTextSize(17);
        hudValue.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        hudValue.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
        vp.topMargin = dp(3);
        box.addView(hudValue, vp);

        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(0x33FFFFFF);
        hudBarFill = new View(this);
        hudBarFill.setBackgroundColor(Ui.ACCENT);
        track.addView(hudBarFill, new FrameLayout.LayoutParams(0, -1));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(3));
        tp.topMargin = dp(9);
        box.addView(track, tp);
        return box;
    }















    private void showMenu() {
        final Server live = PocketApp.store().server(serverId);
        final int versions = mediaSources().length();
        final int lineCount = live == null ? 1 : live.lines.size() + 1;
        final String lineName = currentLineName(live);
        String[] items = {
                "播放信息",
                "切换内核（当前 " + coreLabel() + "）",
                "自动连播：" + (autoNext() ? "开" : "关"),
                versions > 1 ? "版本切换（" + versions + " 个版本）" : "版本切换（仅 1 个）",
                lineCount > 1 ? "线路切换（" + lineName + " · 共 " + lineCount + " 条）" : "线路切换（" + lineName + "）",
                "播放诊断（贴给作者看）"
        };
        drawer.showChoice("播放选项",PlayerDrawer.choices(items,-1),w -> {
            switch (w) {
                case 0: showInfo(); break;
                case 1: switchCoreDialog(); break;
                case 2:
                    prefs().edit().putBoolean("auto_next", !autoNext()).apply();
                    toast("自动连播已" + (autoNext() ? "打开" : "关闭"));
                    break;
                case 3: pickVersion(); break;
                case 4: pickLine(); break;
                case 5: showDiagnostics(); break;
                default: break;
            }
        });
    }

    // ------------------------------------------------------- 版本 / 线路切换

    /** 当前条目在服务器上的全部 MediaSources（同影视的不同清晰度/编码/音轨）。 */
    private JSONArray mediaSources() {
        JSONObject detail = itemDetail;
        JSONArray arr = detail == null ? null : detail.optJSONArray("MediaSources");
        return arr == null ? new JSONArray() : arr;
    }

    private String currentLineName(Server s) {
        if (s == null) return "主线路";
        String id = s.activeLineId == null ? "" : s.activeLineId;
        if (id.isEmpty()) return "主线路";
        for (Server.Line line : s.lines) {
            if (line != null && id.equals(line.id)) {
                return line.name == null || line.name.trim().isEmpty() ? "备用线路" : line.name;
            }
        }
        return "主线路";
    }

    private String sourceTitle(JSONObject src) {
        StringBuilder b = new StringBuilder();
        int height = src.optInt("Height", 0);
        if (height >= 2000) b.append("4K");
        else if (height > 0) b.append(height).append("p");
        String name = src.optString("Name", "").trim();
        if (b.length() == 0 && !name.isEmpty() && name.length() <= 28 && !name.contains("://")) {
            b.append(name);
        }
        String container = src.optString("Container", "").toUpperCase(java.util.Locale.US);
        if (!container.isEmpty() && container.length() <= 6) {
            if (b.length() > 0) b.append(" · ");
            b.append(container);
        }
        if (b.length() == 0) b.append("版本");
        return b.toString();
    }

    private String sourceDetail(JSONObject src) {
        StringBuilder b = new StringBuilder();
        String vcodec = src.optString("VideoCodec", "").toUpperCase(java.util.Locale.US);
        if (!vcodec.isEmpty()) b.append(vcodec);
        String acodec = src.optString("AudioCodec", "").toUpperCase(java.util.Locale.US);
        if (!acodec.isEmpty()) {
            if (b.length() > 0) b.append(" · ");
            b.append(acodec);
        }
        long bitrate = src.optLong("Bitrate", 0);
        if (bitrate > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append(String.format(java.util.Locale.US, "%.1f Mbps", bitrate / 1_000_000f));
        }
        long size = src.optLong("Size", 0);
        if (size > 0) {
            if (b.length() > 0) b.append(" · ");
            b.append(String.format(java.util.Locale.US, "%.1f GB", size / 1_073_741_824f));
        }
        return b.toString();
    }

    /** 版本选择：同一个影片在服务器上的多个 MediaSource。 */
    private void pickVersion() {
        JSONArray sources = mediaSources();
        int usable = 0;
        for (int i = 0; i < sources.length(); i++) if (sources.optJSONObject(i) != null) usable++;
        if (usable <= 1) {
            toast(usable == 0 ? "服务器没有返回可选版本" : "服务器只提供了 1 个版本");
            return;
        }
        final java.util.List<String> ids = new ArrayList<>();
        final java.util.List<PlayerDrawer.Row> rows = new ArrayList<>();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject src = sources.optJSONObject(i);
            if (src == null) continue;
            String id = src.optString("Id", "");
            boolean current = id.equals(mediaSourceId) || (id.isEmpty() && (mediaSourceId == null || mediaSourceId.isEmpty()));
            ids.add(id);
            rows.add(new PlayerDrawer.Row(sourceTitle(src), sourceDetail(src), "", null, current));
        }
        drawer.showChoice("版本切换", rows, index -> {
            if (index < 0 || index >= ids.size()) return;
            String id = ids.get(index);
            if (id.equals(mediaSourceId)) { toast("已经是这个版本"); return; }
            switchVersion(id);
        });
    }

    /** 换一个 MediaSource 重新起播，并把进度带到新版本。 */
    private void switchVersion(final String sourceId) {
        final Server s = PocketApp.store().server(serverId);
        if (s == null) { toast("服务器已删除"); return; }
        final long pos = reportPosition();
        final boolean wasPlaying = backend != null && backend.isPlaying() && !explicitPaused;
        toast("正在切换版本…");
        new Thread(() -> {
            Playback.Target target = null;
            try { target = Playback.resolve(s, itemId, sourceId); } catch (Throwable ignored) {}
            final Playback.Target resolved = target;
            ui.post(() -> {
                if (released || isFinishing() || resolved == null || resolved.url == null || resolved.url.isEmpty()) {
                    if (!released && !isFinishing()) toast("切换失败：服务器没有给出播放地址");
                    return;
                }
                applyStreamAndRestart(s, resolved, pos, wasPlaying);
                toast("已切换版本");
            });
        }, "switch-version").start();
    }

    /** 线路选择：同一台服务器的不同入口，切换后沿用当前账号与当前版本。 */
    private void pickLine() {
        final Server s = PocketApp.store().server(serverId);
        if (s == null) { toast("服务器已删除"); return; }
        final java.util.List<String> ids = new ArrayList<>();
        final java.util.List<PlayerDrawer.Row> rows = new ArrayList<>();

        String activeId = s.activeLineId == null ? "" : s.activeLineId;
        rows.add(new PlayerDrawer.Row("主线路", s.url, "", null, activeId.isEmpty()));
        ids.add("");
        for (Server.Line line : s.lines) {
            if (line == null) continue;
            String name = line.name == null || line.name.trim().isEmpty() ? "备用线路" : line.name;
            boolean current = line.id != null && line.id.equals(activeId);
            rows.add(new PlayerDrawer.Row(name, line.url, "", null, current));
            ids.add(line.id == null ? "" : line.id);
        }
        if (rows.size() <= 1) { toast("这台服务器只有主线路"); return; }

        drawer.showChoice("线路切换", rows, index -> {
            if (index < 0 || index >= ids.size()) return;
            String lineId = ids.get(index);
            if (lineId.equals(activeId)) { toast("已经是这条线路"); return; }
            switchLine(s, lineId);
        });
    }

    private void switchLine(final Server server, final String lineId) {
        final long pos = reportPosition();
        final boolean wasPlaying = backend != null && backend.isPlaying() && !explicitPaused;
        Server live = PocketApp.store().server(server.id);
        if (live == null) { toast("服务器已删除"); return; }
        live.activeLineId = lineId == null ? "" : lineId;
        PocketApp.store().putServer(live);
        reportingAccount = EmbyApi.playbackServer(live);
        toast("正在切换线路…");
        final Server account = live;
        new Thread(() -> {
            Playback.Target target = null;
            try { target = Playback.resolve(account, itemId, mediaSourceId); } catch (Throwable ignored) {}
            final Playback.Target resolved = target;
            ui.post(() -> {
                if (released || isFinishing() || resolved == null || resolved.url == null || resolved.url.isEmpty()) {
                    if (!released && !isFinishing()) toast("切换失败：这条线路暂时不可用");
                    return;
                }
                applyStreamAndRestart(account, resolved, pos, wasPlaying);
                toast("已切换到「" + currentLineName(account) + "」");
            });
        }, "switch-line").start();
    }

    /** 用新的流地址重启播放器，进度、速度、内核、画幅都沿用。 */
    private void applyStreamAndRestart(final Server account, final Playback.Target target,
                                       final long pos, final boolean wasPlaying) {
        report(true);
        url = target.url;
        mediaSourceId = target.mediaSourceId;
        playSessionId = target.playSessionId;
        liveStreamId = target.liveStreamId;
        playMethod = target.playMethod;
        fetchedDuration = target.runtimeTicks / 10_000L;
        startMs = Math.max(0, pos);
        pendingSeekMs = startMs;
        lastKnownPositionMs = startMs;
        positionObserved = false;
        preparedFlag = false;
        playbackFailed = false;
        explicitPaused = !wasPlaying;
        if (reportingAccount == null) reportingAccount = account;
        newReporter();
        releaseBackend();
        try {
            if (CORE_MPV.equals(core)) {
                backend = new MpvBackend(this, videoBox, listenerForBackend());
                ((MpvBackend) backend).useStyledTextSubtitles(true);
            } else {
                ExoBackend e = new ExoBackend(this, videoBox, listenerForBackend());
                if (subUrl != null && !subUrl.isEmpty()) e.setExternalSubtitle(subUrl, subLang);
                backend = e;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            if (auth != null && !auth.isEmpty()) headers.put("X-Emby-Authorization", auth);
            headers.put("User-Agent", PlaybackUa.value(this));
            backend.setVideoLayout(videoLayoutMode);
            String openUrl = proxiedUrl(url, headers);
            openedUrl = openUrl;
            backend.open(openUrl, headers, startMs, title);
            backend.setSpeed(speed);
            final int generation = backendGeneration;
            if (!wasPlaying) {
                ui.postDelayed(() -> {
                    if (!released && generation == backendGeneration && backend != null) backend.pause();
                }, 400);
            }
        } catch (Throwable t) {
            onError("切换失败");
            return;
        }
        loadContext();
        showChrome();
    }

    private String videoLayoutLabel() {
        return "crop".equals(videoLayoutMode)?"等比裁剪铺满"
                :"ratio16_9".equals(videoLayoutMode)?"16:9纠正"
                :"ratio4_3".equals(videoLayoutMode)?"4:3纠正":"原始比例";
    }

    /** Cycle order for the top-bar button: fit -> crop -> 16:9 -> 4:3 -> fit. */
    private static final String[] VIDEO_LAYOUTS = {"fit","crop","ratio16_9","ratio4_3"};

    /**
     * One tap advances to the next layout. The choice panel is gone on purpose: this is a
     * two-second decision made while watching, and a full-height drawer to pick one of four
     * states was heavier than the decision itself.
     */
    private void cycleVideoLayout() {
        int at = 0;
        for (int i = 0; i < VIDEO_LAYOUTS.length; i++) if (VIDEO_LAYOUTS[i].equals(videoLayoutMode)) at = i;
        videoLayoutMode = VIDEO_LAYOUTS[(at + 1) % VIDEO_LAYOUTS.length];
        if (backend != null) backend.setVideoLayout(videoLayoutMode);
        updateCropIcon();
        toast(videoLayoutLabel());
        showChrome();
    }

    /**
     * The button carries its own state: white while the file plays untouched, accent once a
     * crop or a ratio correction is active, so the picture can be judged against the icon.
     */
    /** 徽标文字：只在 MPV 内核显示，其它内核隐藏。 */
    private void updateHwChip() {
        if (hwChip == null) return;
        boolean mpv = CORE_MPV.equals(core);
        hwChip.setVisibility(mpv && chromeVisible ? View.VISIBLE : View.GONE);
        if (!mpv) return;
        String label = MpvPrefs.hwdecLabel(this);
        hwChip.setText("Auto".equals(label) ? "AUTO" : label);
        boolean correct = !"off".equals(MpvPrefs.dvCorrection(this));
        // DV 修正开着的用强调色，一眼能看出「当前是重新上色的那条路」
        hwChip.setTextColor(correct ? Ui.ACCENT : 0xFFF3F5FA);
    }

    /** 点一下切一档：HW → HW+ → SW → Auto，立即生效，不用退出重进。 */
    private void cycleHwdec() {
        if (!CORE_MPV.equals(core)) return;
        String now = MpvPrefs.hwdec(this);
        String next;
        if (MpvPrefs.HW.equals(now)) next = MpvPrefs.HW_PLUS;
        else if (MpvPrefs.HW_PLUS.equals(now)) next = MpvPrefs.SW;
        else if (MpvPrefs.SW.equals(now)) next = MpvPrefs.AUTO;
        else next = MpvPrefs.HW;
        MpvPrefs.setHwdec(this, next);
        if (backend instanceof MpvBackend) {
            ((MpvBackend) backend).applyHwdec(MpvPrefs.hwdecValue(next));
        }
        // 软件解码 = 颜色最准的那条；用户手动切到 SW 时顺手打开 DV 修正，
        // 免得「改了 hwdec 但没开 gpu-next」还是发绿。
        if (MpvPrefs.SW.equals(next) && !"off".equals(MpvPrefs.dvCorrection(this))) {
            // 已经在修正模式里，保持即可
        }
        String label = MpvPrefs.hwdecLabel(this);
        toast("解码模式：" + ("Auto".equals(label) ? "自动" : label));
        updateHwChip();
        showChrome();
    }

    private void updateCropIcon() {
        if (cropButton == null) return;
        cropButton.setContentDescription("画幅：" + videoLayoutLabel() + "，点按切换");
    }

    private void updateBufferHud() {
        if(bufferRateView==null||bufferCenterText==null||buffering==null) return;
        boolean pip=Build.VERSION.SDK_INT>=26&&isInPictureInPictureMode();
        boolean failed=playbackFailed||terminalEnded||released;
        boolean waiting=!failed&&backend!=null&&(!preparedFlag||backend.isBuffering())&&!explicitPaused&&!backgrounded;
        long rate=backend==null?0:backend.networkBytesPerSecond();
        bufferRateView.setText(BufferDisplay.speed(rate));
        bufferRateView.setVisibility(chromeVisible&&!locked&&!pip&&!failed?View.VISIBLE:View.GONE);
        bufferCenterText.setText(BufferDisplay.status(waiting));
        bufferCenterText.setVisibility(waiting&&!pip?View.VISIBLE:View.GONE);
        buffering.setVisibility(waiting&&!pip?View.VISIBLE:View.GONE);
    }

    /* --------------------------------------------------------------- gestures */

    private Runnable holdTick;
    /** Speed held while a long press is down; the user's own choice is not overwritten. */
    static final float HOLD_SPEED = 2f;
    private boolean holdBoosting;

    private final Runnable holdStart = () -> {
        if (!gestures.longPress()) return;
        int mode = gestures.mode();
        if (mode != PlayerGestures.HOLD_BACK && mode != PlayerGestures.HOLD_FORWARD) return;
        startSpeedBoost();
        startHoldTicker();
    };

    /**
     * Long press plays at a temporary multiple speed instead of scrubbing the timeline.
     * Deliberately silent: no HUD, no text. The speed pill on the right already shows
     * what is happening, and a caption in the middle of the picture is exactly what the
     * user asked to remove.
     */
    private void startSpeedBoost() {
        if (backend == null || holdBoosting) return;
        holdBoosting = true;
        backend.setSpeed(HOLD_SPEED);
    }

    private void stopSpeedBoost() {
        if (!holdBoosting) return;
        holdBoosting = false;
        if (backend != null) backend.setSpeed(speed);
    }

    /**
     * Keeps the temporary speed applied while the finger stays down: some backends drop a
     * speed change on their own after a seek or a buffer refill. It only re-asserts the
     * speed, it never draws anything.
     */
    private void startHoldTicker() {
        holdTick = () -> {
            if (backend == null) return;
            int mode = gestures.mode();
            if (mode != PlayerGestures.HOLD_BACK && mode != PlayerGestures.HOLD_FORWARD) return;
            if (!holdBoosting) return;
            backend.setSpeed(HOLD_SPEED);
            ui.postDelayed(holdTick, 500);
        };
        ui.post(holdTick);
    }

    private boolean onGestureTouch(View v, MotionEvent e) {
        int width = v.getWidth(), height = v.getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (locked) {
                    lockChip.setVisibility(View.VISIBLE);
                    return true;
                }
                touchDownX = e.getX();
                touchDownY = e.getY();
                gestures.begin(e.getX(), e.getY(), width);
                seeking = false;
                seekBasePos = backend == null ? 0L : backend.positionMs();
                seekTargetPos = seekBasePos;
                gestureBrightness = currentBrightness();
                gestureVolume = audioStreamVolume();
                ui.removeCallbacks(holdStart);
                ui.removeCallbacks(hideChrome);
                ui.postDelayed(holdStart, 420);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if(locked) return true;
                int mode = gestures.move(e.getX(), e.getY(), width, height);
                if(gestures.moved()) ui.removeCallbacks(holdStart);
                if (mode == PlayerGestures.SEEK) {
                    long duration = effectiveDuration();
                    long delta = PlayerGestures.seekDelta(e.getX() - touchDownX, width, duration);
                    long target = seekBasePos + delta;
                    target = duration > 0 ? Math.max(0, Math.min(duration, target)) : Math.max(0, target);
                    seekTargetPos = target;
                    seeking = true;
                    clock.setText(fmt(target));
                    if (duration > 0) seek.setProgress((int) (target * 1000 / duration));
                    String sign = delta >= 0 ? "+" : "−";
                    String chapter = chapterNameAt(target);
                    showHud(chapter.isEmpty() ? "进度  " + sign + fmt(Math.abs(delta))
                                    : chapter + "  " + sign + fmt(Math.abs(delta)),
                            fmt(target), duration > 0 ? target / (float) duration : 0f);
                } else if (mode == PlayerGestures.BRIGHTNESS) {
                    float f = PlayerGestures.fraction(e.getY() - touchDownY, height);
                    float target = Math.max(0.02f, Math.min(1f, gestureBrightness + f * 1.5f));
                    setBrightness(target);
                    showHud("亮度", PlayerGestures.clampPercent(target) + "%", target);
                } else if (mode == PlayerGestures.VOLUME) {
                    float f = PlayerGestures.fraction(e.getY() - touchDownY, height);
                    int max = Math.max(1, audioStream().getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    int target = Math.round(Math.max(0, Math.min(max, gestureVolume + f * max * 1.5f)));
                    audioStream().setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    showHud("音量", PlayerGestures.clampPercent(target / (float) max) + "%",
                            target / (float) max);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                ui.removeCallbacks(holdStart);
                ui.removeCallbacks(holdTick);
                stopSpeedBoost();
                int mode = gestures.mode();
                boolean moved = gestures.moved();
                if (e.getActionMasked()==MotionEvent.ACTION_UP && !locked && mode == PlayerGestures.SEEK
                        && seeking && backend != null) seekToReported(seekTargetPos);
                gestures.cancel();
                seeking = false;
                hideHudSoon();
                if (!locked && e.getActionMasked()==MotionEvent.ACTION_UP && !moved && mode == PlayerGestures.NONE
                        && (e.getEventTime() - e.getDownTime()) < 280) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastTapAt < 320 && Math.abs(e.getX() - lastTapX) < dp(80)) {
                        lastTapAt = 0;
                        ui.removeCallbacks(singleTap);
                        doubleTap(e.getX(), width);
                    } else {
                        lastTapAt = now;
                        lastTapX = e.getX();
                        ui.removeCallbacks(singleTap);
                        ui.postDelayed(singleTap, 300);
                    }
                } else if (chromeVisible) {
                    ui.postDelayed(hideChrome, CHROME_HIDE_MS);
                }
                return true;
            }
            default:
                return false;
        }
    }

    private void animateHudIn() {
        boolean anim = Theme.get().style.animations;
        if (hudBox.getVisibility() != View.VISIBLE) {
            hudBox.setVisibility(View.VISIBLE);
            hudBox.setAlpha(0f);
            if (anim) {
                hudBox.setScaleX(0.95f);
                hudBox.setScaleY(0.95f);
                hudBox.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140)
                        .setInterpolator(new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f)).start();
            } else {
                hudBox.animate().alpha(1f).setDuration(100).start();
            }
        } else {
            hudBox.animate().cancel();
            hudBox.setAlpha(1f);
            hudBox.setScaleX(1f);
            hudBox.setScaleY(1f);
        }
    }

    private void showHud(String title, String value, float level) {
        ui.removeCallbacks(hideHud);
        hudTitle.setText(title);
        hudValue.setText(value);
        animateHudIn();
        float f = Math.max(0f, Math.min(1f, level));
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) hudBarFill.getLayoutParams();
        p.width = Math.round(hudBarFill.getParent() == null ? 0
                : ((View) hudBarFill.getParent()).getWidth() * f);
        hudBarFill.setLayoutParams(p);
    }

    private void hideHudSoon() {
        ui.removeCallbacks(hideHud);
        ui.postDelayed(hideHud, 600);
    }

    private final Runnable hideHud = () -> {
        if (hudBox.getVisibility() != View.VISIBLE) return;
        boolean anim = Theme.get().style.animations;
        hudBox.animate().cancel();
        if (anim) {
            hudBox.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(150)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f))
                    .withEndAction(() -> { if (hudBox.getAlpha() == 0f) hudBox.setVisibility(View.GONE); }).start();
        } else {
            hudBox.animate().alpha(0f).setDuration(100)
                    .withEndAction(() -> { if (hudBox.getAlpha() == 0f) hudBox.setVisibility(View.GONE); }).start();
        }
    };

    private AudioManager audioStream() {
        return (AudioManager) getSystemService(Context.AUDIO_SERVICE);
    }

    private int audioStreamVolume() {
        try { return audioStream().getStreamVolume(AudioManager.STREAM_MUSIC); } catch (Throwable t) { return 0; }
    }

    private float currentBrightness() {
        try {
            float b = getWindow().getAttributes().screenBrightness;
            if (b >= 0f && b <= 1f) return b;
            int sys = android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0.02f, Math.min(1f, sys / 255f));
        } catch (Throwable t) {
            return 0.5f;
        }
    }

    private void setBrightness(float value) {
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = Math.max(0.02f, Math.min(1f, value));
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) {}
    }

    private void setLocked(boolean on) {
        locked = on;
        ui.removeCallbacks(holdStart);
        if(holdTick!=null) ui.removeCallbacks(holdTick);
        gestures.cancel();seeking=false;
        if (on) {
            setChromeVisible(false);
            lockChip.setVisibility(View.VISIBLE);
        } else {
            lockChip.setVisibility(View.GONE);
            showChrome();
        }
    }

    /** Grab the current frame into Pictures/EmbyPocket (API 26+). */
    private void captureFrame() {
        if (Build.VERSION.SDK_INT < 26) { toast("系统版本太低，无法截图"); return; }
        try {
            final android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    root.getWidth(), root.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(getWindow(), bmp, result -> {
                if (result != android.view.PixelCopy.SUCCESS) { toast("截图失败"); return; }
                try {
                    java.io.File dir = new java.io.File(getExternalFilesDir(null), "shots");
                    if (!dir.exists()) dir.mkdirs();
                    java.io.File out = new java.io.File(dir,
                            "shot-" + System.currentTimeMillis() + ".png");
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fos);
                    fos.close();
                    toast("已保存 " + out.getName());
                } catch (Throwable t) {
                    toast("保存失败: " + t);
                }
            }, new android.os.Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            toast("截图失败: " + t);
        }
    }


    private android.widget.ImageView icon(int kind,String desc,int size) {
        android.widget.ImageView v=new android.widget.ImageView(this);
        v.setImageDrawable(new PlayerIcons(this,kind,Color.WHITE,1.8f,size));
        v.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        v.setPadding(0,0,0,0);
        v.setContentDescription(desc);v.setClickable(true);v.setFocusable(true);
        v.setBackgroundColor(Color.TRANSPARENT);
        return v;
    }

    private void setPlayIcon(boolean playing) {
        if (btnPlay == null) return;
        btnPlay.setImageDrawable(new PlayerIcons(this, playing ? PlayerIcons.PAUSE : PlayerIcons.PLAY,
                Color.WHITE, 1.8f,Math.max(16,Math.round(26*osdScale))));
    }

    private TextView iconText(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(Color.WHITE);
        v.setTextSize(13);
        v.setGravity(Gravity.CENTER);
        v.setClickable(true);
        v.setFocusable(true);
        UiStyle.role(v, "player.glyph");
        v.setBackgroundResource(android.R.drawable.list_selector_background);
        return v;
    }

    private String coreLabel() {
        return CORE_MPV.equals(core) ? "MPV" : "Exo";
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    /* ---------------------------------------------------------------- backend */

    /**
     * mpv cannot prefetch by itself, so a previously downloaded head is served by the loopback
     * proxy: the first megabytes come from disk, the rest is fetched over Range normally.
     */
    private String proxiedUrl(String url, Map<String, String> headers) {
        if (!CORE_MPV.equals(core) || url == null || url.isEmpty()) return url;
        // 签名直链（api_key=player_…&exp=…&sig=…）有时效且绑定路径，
        // 走本地代理只会拿到过期/被截断的缓存，直接放行给内核。
        String lower = url.toLowerCase(java.util.Locale.US);
        if (lower.contains("sig=") || lower.contains("api_key=player_") || lower.contains("&exp=")) return url;
        try {
            PreloadNext.Head head = PreloadNext.find(this, url);
            if (head == null) return url;
            String local = StreamProxy.I.publish(url, headers, "video/mp4", title,
                    head.file, head.length, head.total);
            android.util.Log.i("EP_PRELOAD", "mpv via proxy, head=" + head.length);
            return local == null || local.isEmpty() ? url : local;
        } catch (Throwable ignored) { return url; }
    }

    private void startBackend(String which) {
        releaseBackend();
        core = which;
        try {
            if (CORE_MPV.equals(which)) {
                backend = new MpvBackend(this, videoBox, listenerForBackend());
                ((MpvBackend) backend).useStyledTextSubtitles(true);
            } else {
                ExoBackend e = new ExoBackend(this, videoBox, listenerForBackend());
                if (subUrl != null && !subUrl.isEmpty()) e.setExternalSubtitle(subUrl, subLang);
                backend = e;
            }
        } catch (Throwable t) {
            toast("核心启动失败: " + t);
            if (CORE_MPV.equals(which)) {
                backend = new ExoBackend(this, videoBox, listenerForBackend());
                core = CORE_EXO;
            } else {
                return;
            }
        }

        Map<String, String> headers = new LinkedHashMap<>();
        if (auth != null && !auth.isEmpty()) headers.put("X-Emby-Authorization", auth);
        headers.put("User-Agent",PlaybackUa.value(this));
        long pos = startMs; // zero explicitly means start over; no main-thread itemDetail request
        try {
            backend.setVideoLayout(videoLayoutMode);
            backend.open(proxiedUrl(url, headers), headers, pos, title);
        } catch (Throwable t) {
            onError(String.valueOf(t));
        }
        
    }

    private void releaseBackend() {
        if(drawer!=null) drawer.closeImmediately();
        ++backendGeneration;
        preparedFlag = false;
        audioRestored = false; // every new backend has to be told the track again
        subtitleRestored = false;
        if (backend != null) {
            try { backend.release(); } catch (Throwable ignored) {}
            backend = null;
        }
        videoBox.removeAllViews();
    }

    private void switchCore(String which) { switchCore(which, true); }

    /** @param remember persist the choice as the default core; false for automatic fallbacks. */
    /** 用当前内核按当前进度重开一次（改渲染参数后需要它，switchCore 会因为 core 相同直接返回）。 */
    private void reopenCurrentCore() {
        if (backend == null) return;
        final long pos = reportPosition();
        final boolean wasPlaying = backend.isPlaying() && !explicitPaused;
        report(true);
        if (playbackReport == null || playbackReport.isStopped()) newReporter();
        playbackFailed = false;
        explicitPaused = !wasPlaying;
        pendingSeekMs = pos;
        releaseBackend();
        openBackend(pos, wasPlaying);
    }

    private void switchCore(String which, boolean remember) {
        if(url!=null&&url.startsWith("bp-offline://")&&!CORE_EXO.equals(which)){
            toast("此离线下载使用内置离线播放器");return;
        }
        if (which.equals(core)) return;
        long pos = reportPosition();
        boolean wasPlaying = backend != null && backend.isPlaying() && !explicitPaused;
        report(true);
        if (playbackReport == null || playbackReport.isStopped()) newReporter();
        playbackFailed = false;
        explicitPaused = !wasPlaying;
        pendingSeekMs = pos;
        releaseBackend();
        core = which;
        if (remember) {
            prefs().edit().putString(PREF_CORE, which).apply();
            try {
                org.json.JSONObject patch = new org.json.JSONObject();
                patch.put("player_core", which);
                PocketApp.store().mergeSettings(patch);
            } catch (Throwable ignored) {}
        }

        openBackend(pos, wasPlaying);
        toast("已切换到 " + (CORE_MPV.equals(which) ? "MPV 内核" : "ExoPlayer 内核"));
    }

    /** 按当前 core 建后端并从 pos 开始播。 */
    private void openBackend(long pos, boolean wasPlaying) {
        try {
            if (CORE_MPV.equals(core)) {
                backend = new MpvBackend(this, videoBox, listenerForBackend());
                ((MpvBackend) backend).useStyledTextSubtitles(true);
            } else {
                ExoBackend e = new ExoBackend(this, videoBox, listenerForBackend());
                if (subUrl != null && !subUrl.isEmpty()) e.setExternalSubtitle(subUrl, subLang);
                backend = e;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            if (auth != null && !auth.isEmpty()) headers.put("X-Emby-Authorization", auth);
            headers.put("User-Agent", PlaybackUa.value(this));
            backend.setVideoLayout(videoLayoutMode);
            String openUrl = proxiedUrl(url, headers);
            openedUrl = openUrl;
            backend.open(openUrl, headers, pos, title);
            backend.setSpeed(speed);
            final int generation = backendGeneration;
            if (!wasPlaying) ui.postDelayed(() -> {
                if (!released && generation == backendGeneration && backend != null) backend.pause();
            }, 400);
        } catch (Throwable t) {
            onError("打开播放器失败");
        }
    }

    private void switchCoreDialog() {
        String[] items = {
                "ExoPlayer（硬解兼容性好，HLS/DASH）",
                "MPV / libmpv（格式最全，字幕渲染强）",
                "记住选择（在设置里改默认核心）"
        };
        drawer.showChoice("播放核心",PlayerDrawer.choices(items,CORE_MPV.equals(core)?1:0),w -> {
            if (w == 0) switchCore(CORE_EXO);
            else if (w == 1) switchCore(CORE_MPV);
            else toast("当前默认: " + coreLabel());
        });
    }

    /* ---------------------------------------------------------------- controls */

    private long effectiveDuration() {
        if (backend != null && backend.getDuration() > 0) return backend.getDuration();
        return fetchedDuration;
    }

    /**
     * Keeps the subtitle inside the part of the window that is actually visible.
     *
     * The overlay is laid out against the root container, and that container can end up taller
     * than the window (insets after a layout/aspect change), which pushed the cue past the bottom
     * edge - the line was there, just outside the screen. Clamping against the visible frame is
     * cheap and cannot move anything in the normal case, where the margin already fits.
     */
    private void clampSubtitlePosition() {
        if (subView == null || root == null) return;
        if (!(subView.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) subView.getLayoutParams();
        int wanted = Ui.dp(this, Theme.get().style.subtitleBottom);
        android.graphics.Rect visible = new android.graphics.Rect();
        android.view.View decor = getWindow() == null ? null : getWindow().getDecorView();
        if (decor == null) return;
        decor.getWindowVisibleDisplayFrame(visible);
        int[] origin = new int[2];
        root.getLocationOnScreen(origin);
        int room = visible.bottom - origin[1] - subView.getHeight();
        if (room > 0) wanted = Math.min(wanted, Math.max(0, room - dp(6)));
        if (lp.bottomMargin != wanted) {
            lp.bottomMargin = wanted;
            subView.setLayoutParams(lp);
        }
    }

    /** Continuous, unmuted-or-muted does not matter; only real advancing playback while foreground. */
    private void trackViewing(long pos){
        int month=KeepAliveJobs.currentMonthKey(System.currentTimeMillis());
        if(viewMonthKey!=month){
            viewMonthKey=month;viewSegmentMs=0;viewMonthlyCreditedMs=0;
            viewMarkPos=pos>0?pos:-1;
        }
        if(backgrounded||actualPaused()||pos<=0){viewMarkPos=-1;return;}
        if(viewMarkPos<0){viewMarkPos=pos;return;}
        long delta=pos-viewMarkPos;viewMarkPos=pos;
        if(delta<=0||delta>10_000L){viewSegmentMs=0;viewMonthlyCreditedMs=0;return;}
        viewSegmentMs+=delta;
        long now=android.os.SystemClock.elapsedRealtime();
        if(now-viewReportedAt>=60_000L&&reportingAccount!=null){
            viewReportedAt=now;
            if(viewSegmentMs>=600_000L)KeepAliveJobs.foregroundViewing(reportingAccount,viewSegmentMs);
            long monthlyDelta=Math.max(0,viewSegmentMs-viewMonthlyCreditedMs);
            if(monthlyDelta>0&&KeepAliveJobs.foregroundMonthlyViewing(reportingAccount,monthlyDelta))
                viewMonthlyCreditedMs=viewSegmentMs;
        }
    }
    private void tick() {
        if (backend == null) return;
        if(preparedFlag&&!terminalEnded&&!playbackFailed) reportPosition();
        long d = effectiveDuration();
        if (d <= 0) {
            d = resumeKnownDuration();
        }
        long pos = smoothedPosition(d);
        if (!dragging && !seeking && d > 0) {
            int played = (int) Math.max(0, Math.min(1000, pos * 1000 / d));
            // Never move the thumb backwards on its own: a late/duplicated position sample
            // used to make it jump forward and back every second.
            if (played < lastDrawnProgress && lastDrawnProgress - played < 40) played = lastDrawnProgress;
            if (played > lastDrawnProgress) lastDrawnProgress = played;
            seek.setProgress(played);
            placeShin(played);
            long buffered = backend == null ? 0 : backend.bufferedPositionMs();
            int ahead = (int) Math.max(0, Math.min(1000, buffered * 1000 / d));
            // Secondary progress must never move backwards: the buffer readout fluctuates a
            // little every tick, and letting it follow made the bar shrink and grow again.
            if (ahead > secondaryProgress) secondaryProgress = ahead;
            if (secondaryProgress < played) secondaryProgress = played;
            seek.setSecondaryProgress(secondaryProgress);
        }
        maybeMarkWatched(pos, d);
        maybePreloadNext(pos, d);
        trackViewing(pos);
        clampSubtitlePosition();
        if (clock != null && !dragging && !seeking) clock.setText(fmt(pos));
        if (durationView != null) durationView.setText(fmt(d));
        updateBufferHud();
        if(danmaku!=null)danmaku.wake();
    }

    private boolean preparedFlag;

    private long resumeKnownDuration() {
        return fetchedDuration;
    }

    private void togglePlay() {
        if (backend == null) return;
        if (backend.isPlaying() || (!explicitPaused && (!preparedFlag || backend.isBuffering()))) {
            explicitPaused = true;
            backend.pause();
            setPlayIcon(false);
            report(true);
            ui.removeCallbacks(hideChrome);
        } else {
            explicitPaused = false;
            backend.play();
            setPlayIcon(true);
            report(true);
            ui.postDelayed(hideChrome, CHROME_HIDE_MS);
        }
    }

    private void nudge(int sec) {
        if (backend == null) return;
        long p = Math.max(0, backend.positionMs() + sec * 1000L);
        seekToReported(p);
        showChrome();
    }

    private void pickSpeed() {
        final float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f};
        String[] labels = new String[speeds.length + 1];
        for (int i = 0; i < speeds.length; i++) labels[i] = speeds[i] + "×";
        labels[speeds.length] = "音频延迟 / 画面比例…";
        int selected=-1;
        for(int i=0;i<speeds.length;i++) if(Math.abs(speeds[i]-speed)<.001f) selected=i;
        drawer.showChoice("播放速度",PlayerDrawer.choices(labels,selected),w -> {
            if (w < speeds.length) {
                speed = speeds[w];
                if (backend != null) backend.setSpeed(speed);
                updateSpeedViews();
            } else {
                showInfo();
            }
        });
    }

    private void pickAudio() {
        List<String> names = new ArrayList<>();
        for (AudioTracks.Track t : audioTracks) names.add(t.label);
        if (names.isEmpty() && backend instanceof MpvBackend) {
            names.addAll(((MpvBackend) backend).audioTrackNames());
        }
        if (names.isEmpty()) {
            for (int i = 0; i < Math.max(audioCount, 1); i++) names.add("音轨 " + (i + 1));
        }
        names.add(0, "关闭音频");
        int checked = audioPicked < 0 ? 0 : audioPicked + 1;
        drawer.showChoice("音轨", PlayerDrawer.choices(names.toArray(new String[0]), checked), w -> {
            if (backend == null) return;
            int index = w - 1;
            // Exo has no AC-3/EAC3 decoder on most phones; selecting such a track throws a
            // decoder-init error that ends playback. Hand the whole thing to mpv instead,
            // which decodes it in ffmpeg, and keep the position.
            if (index >= 0 && CORE_EXO.equals(core) && isMpvAvailable()
                    && !AudioTracks.decodableByExo(audioPickedCodec(index))) {
                audioPicked = index;
                audioRestored = true;
                switchCore(CORE_MPV, false);
                rememberAudioChoice(index);
                return;
            }
            audioSwitchAt = System.currentTimeMillis();
            backend.selectAudioTrack(index);
            audioPicked = index;
            audioRestored = true;
            rememberAudioChoice(index);
        });
    }

    private String audioPickedCodec(int index) {
        for (AudioTracks.Track t : audioTracks) {
            if (t.ordinal == index) return t.codec;
        }
        return "";
    }

    /** Writes the remembered track for this item, when the preference is on. */
    private void rememberAudioChoice(int index) {
        if (!AudioPrefs.remember(this)) return;
        String key = "", label = "";
        for (AudioTracks.Track t : audioTracks) {
            if (t.ordinal != index) continue;
            key = t.key;
            label = t.label;
            break;
        }
        if (!key.isEmpty()) AudioPrefs.setLast(this, key, label);
    }

    /** Applies the remembered track once per backend, after the first track report. */
    private void restoreAudioTrack() {
        if (audioRestored || backend == null) return;
        if (!audioTracksLoaded) return;
        audioRestored = true;
        // 详情页预选的音轨优先于「记住上次音轨」
        if (pendingAudioIndex >= 0) {
            for (AudioTracks.Track t : audioTracks) {
                if (t.streamIndex == pendingAudioIndex) {
                    backend.selectAudioTrack(t.ordinal);
                    audioPicked = t.ordinal;
                    pendingAudioIndex = -1;
                    return;
                }
            }
            pendingAudioIndex = -1;
        }
        if (audioPicked >= 0) {
            backend.selectAudioTrack(audioPicked);
            return;
        }
        if (!AudioPrefs.remember(this)) return;
        int index = AudioTracks.match(audioTracks, AudioPrefs.lastKey(this));
        if (index < 0) return;
        backend.selectAudioTrack(index);
        audioPicked = index;
    }

    /** The track name shown on the audio button, e.g. "音轨 English EAC3 5.1". */
    private String audioDescription() {
        for (AudioTracks.Track t : audioTracks) {
            if (t.ordinal == audioPicked) return "音轨 " + t.label;
        }
        if (!audioTracks.isEmpty()) return "音轨 " + audioTracks.get(0).label;
        return "音轨（" + audioCount + "条）";
    }

    /**
     * The subtitle names the menu offers, in the order the backends index them.
     *
     * Empty means this item simply has no subtitles. In that case the menu must show only
     * "关闭字幕" — inventing "字幕 1" / "字幕 2" for streams that do not exist was worse
     * than an empty list, because picking one silently did nothing.
     */
    private List<String> subtitleNames() {
        if (subtitleTracks.isEmpty() && itemDetail != null) {
            subtitleTracks.addAll(Subtitles.parse(itemDetail, mediaSourceId));
        }
        List<String> names = new ArrayList<>();
        for (Subtitles.Track t : subtitleTracks) names.add(t.label);
        if (names.isEmpty() && backend instanceof MpvBackend) {
            names.addAll(((MpvBackend) backend).subtitleTrackNames());
        }
        return names;
    }

    private void pickSubtitle() {
        List<String> names = subtitleNames();
        List<String> all = new ArrayList<>();
        all.add("关闭字幕");
        all.addAll(names);
        if (subUrl != null && !subUrl.isEmpty()) all.add("加载外挂字幕");
        int checked = subtitleOff ? 0 : subtitlePicked + 1;
        if (checked > names.size()) checked = 0;
        drawer.showChoice("字幕", PlayerDrawer.choices(all.toArray(new String[0]), checked), w -> {
            if (backend == null) return;
            if (w == 0) {
                backend.setSubtitleEnabled(false);
                subtitleOff = true;
                subtitlePicked = -1;
                subtitleRestored = true;
                if (SubtitlePrefs.remember(this)) SubtitlePrefs.setOff(this);
            } else if (w <= names.size()) {
                int index = w - 1;
                backend.setSubtitleEnabled(true);
                backend.selectSubtitle(index);
                subtitleOff = false;
                subtitlePicked = index;
                subtitleRestored = true;
                String key = "", label = "";
                for (Subtitles.Track t : subtitleTracks) {
                    if (t.ordinal != index) continue;
                    key = t.key;
                    label = t.label;
                    break;
                }
                // mpv-only tracks carry no server key, so there is nothing to match on a
                // later episode; recording one would just override a good server record.
                if (!key.isEmpty()) rememberSubtitle(key, label);
            } else {
                if (backend instanceof ExoBackend) {
                    ((ExoBackend) backend).setExternalSubtitle(subUrl, subLang);
                } else {
                    toast("外挂字幕已随片源加载");
                }
                subtitleRestored = true;
            }
        });
    }

    /** Persists the subtitle pick, keeping the "关闭" case distinct from "never chosen". */
    private void rememberSubtitle(String key, String label) {
        if (!SubtitlePrefs.remember(this)) return;
        SubtitlePrefs.setLast(this, key, label);
    }

    /** Applies the remembered subtitle once per backend, after the first track report. */
    private void restoreSubtitle() {
        if (subtitleRestored || backend == null) return;
        // loadContext is a network round trip; onPrepared can beat it. Waiting for the
        // list is required because onTracks only fires once per playback.
        if (!subtitleTracksLoaded) return;
        subtitleRestored = true;
        if (subtitlePicked >= 0) {
            backend.setSubtitleEnabled(true);
            backend.selectSubtitle(subtitlePicked);
            return;
        }
        if (subtitleOff) {
            backend.setSubtitleEnabled(false);
            return;
        }
        if (!SubtitlePrefs.remember(this)) return;
        String key = SubtitlePrefs.lastKey(this);
        if (SubtitlePrefs.OFF_KEY.equals(key)) {
            backend.setSubtitleEnabled(false); // remembered as "关闭字幕"
            subtitleOff = true;
            return;
        }
        if (subtitleTracks.isEmpty()) return;
        int index = Subtitles.match(subtitleTracks, key);
        if (index < 0) return;
        backend.setSubtitleEnabled(true);
        backend.selectSubtitle(index);
        subtitlePicked = index;
    }

    /** The subtitle name shown on the CC button, e.g. "字幕 简英特效 PGS". */
    private String subtitleDescription() {
        if (subtitleOff) return "字幕 关闭";
        for (Subtitles.Track t : subtitleTracks) {
            if (t.ordinal == subtitlePicked) return "字幕 " + t.label;
        }
        if (!subtitleTracks.isEmpty()) return "字幕 " + subtitleTracks.get(0).label;
        // No subtitle streams at all: say so instead of inventing a count from the
        // backend track report, which counts streams we cannot name.
        return "字幕 无";
    }

    private void rotate() {
        int o = getResources().getConfiguration().orientation;
        if (o == Configuration.ORIENTATION_LANDSCAPE) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            manualPortrait = true;
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            manualPortrait = false;
        }
        ui.postDelayed(this::showChrome, 500);
    }

    /* ------------------------------------------------- Dolby Vision（照 Hills 的做法） */

    /** 片源的杜比视界档位：5 / 8 / 0（0 表示不是 DV 或未知）。 */
    private int dvProfile() {
        JSONObject detail = itemDetail;
        if (detail == null) return 0;
        JSONArray sources = detail.optJSONArray("MediaSources");
        if (sources == null) return 0;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject src = sources.optJSONObject(i);
            if (src == null) continue;
            JSONArray streams = src.optJSONArray("MediaStreams");
            if (streams == null) continue;
            for (int j = 0; j < streams.length(); j++) {
                JSONObject st = streams.optJSONObject(j);
                if (st == null) continue;
                String type = st.optString("VideoRangeType", "").toUpperCase(java.util.Locale.US);
                if (type.contains("DOVI")) {
                    if (type.contains("5")) return 5;   // DOVIProfile5 / DOVIWithHLG 等
                    if (type.contains("8")) return 8;
                    return -1;
                }
                String text = (st.optString("DisplayTitle", "") + " " + st.optString("Title", ""))
                        .toLowerCase(java.util.Locale.US);
                if (text.contains("dolby vision") || text.contains("dovi")) {
                    if (text.contains("p5") || text.contains("profile 5")) return 5;
                    if (text.contains("p8") || text.contains("profile 8")) return 8;
                    return -1;
                }
            }
        }
        return 0;
    }

    /** 只有 P5 才必须重新上色；P8 带 HDR10 兼容层，很多设备能直出。 */
    private boolean needsDvCorrection() {
        int profile = dvProfile();
        return profile == 5 || profile == -1;
    }

    /** 片源是 DV 且用户选了修正档 → 该走 mpv（Hills 就是这么分流的）。 */
    private boolean dvWantsMpv() {
        return needsDvCorrection() && !"off".equals(MpvPrefs.dvCorrection(this)) && isMpvAvailable();
    }

    /**
     * 播放诊断：把「应用以为的 URL / 真实 HTTP 状态 / 内核错误」一次性摊开。
     * 只发 Range: bytes=0-1023，不下载媒体，也不会把 api_key 显示出来。
     */
    private void showDiagnostics() {
        final String target = url == null ? "" : url;
        if (target.isEmpty()) {
            drawer.showMessage("播放诊断", "还没有取到播放地址（PlaybackInfo 可能失败了）。\n\n"
                    + "最近错误：" + (lastBackendError.isEmpty() ? "无" : lastBackendError));
            return;
        }
        final String shown = maskUrl(target);
        drawer.showMessage("播放诊断", "正在探测…\n\n" + shown + "\n内核: " + coreLabel());
        new Thread(() -> {
            StringBuilder out = new StringBuilder();
            out.append("地址: ").append(shown).append('\n');
            if (!openedUrl.isEmpty() && !openedUrl.equals(target)) {
                out.append("实际打开: ").append(maskUrl(openedUrl)).append('\n');
            }
            out.append("内核: ").append(coreLabel()).append('\n');
            out.append("UA: ").append(PlaybackUa.current()).append('\n');
            out.append("MediaSourceId: ").append(mediaSourceId == null || mediaSourceId.isEmpty() ? "（空）" : mediaSourceId).append('\n');
            java.net.HttpURLConnection c = null;
            try {
                c = (java.net.HttpURLConnection) new java.net.URL(target).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("Range", "bytes=0-1023");
                c.setRequestProperty("User-Agent", PlaybackUa.current());
                long t0 = System.currentTimeMillis();
                int code = c.getResponseCode();
                long cost = System.currentTimeMillis() - t0;
                out.append("HTTP: ").append(code).append("（").append(cost).append(" ms）\n");
                out.append("Content-Type: ").append(String.valueOf(c.getContentType())).append('\n');
                out.append("Content-Length: ").append(c.getContentLengthLong()).append('\n');
                out.append("Content-Range: ").append(String.valueOf(c.getHeaderField("Content-Range"))).append('\n');
                out.append("Server: ").append(String.valueOf(c.getHeaderField("Server"))).append('\n');
            } catch (Throwable t) {
                out.append("探测失败: ").append(t.getClass().getSimpleName())
                        .append(' ').append(t.getMessage() == null ? "" : t.getMessage()).append('\n');
            } finally {
                if (c != null) c.disconnect();
            }
            out.append("\n最近内核错误: ").append(lastBackendError.isEmpty() ? "无" : lastBackendError);
            if (backend instanceof MpvBackend) {
                String log = ((MpvBackend) backend).recentLog();
                if (!log.isEmpty()) out.append("\n\nMPV 日志:\n").append(log);
            }
            final String text = out.toString();
            ui.post(() -> { if (!released && !isFinishing()) drawer.showMessage("播放诊断", text); });
        }, "play-diag").start();
    }

    /** 隐去 api_key / 签名等 query，只留主机和路径。 */
    private static String maskUrl(String url) {
        int q = url.indexOf('?');
        return q > 0 ? url.substring(0, q) + "?…" : url;
    }

    private void showInfo() {
        String tech = backend == null ? "" : backend.technicalInfo();
        String msg = "核心: " + (backend == null ? "-" : backend.displayName())
                + "\n分辨率: " + videoW + "x" + videoH
                + "\n时长: " + fmt(effectiveDuration())
                + "\n速度: " + speed + "×"
                + "\n轨道: 视频 " + videoCount + " / 音频 " + audioCount + " / 字幕 " + subCount
                + dvInfoLine()
                + (tech.isEmpty() ? "" : "\n\n" + tech);
        drawer.showMessage("播放信息",msg);
    }

    /** 播放信息面板里的杜比视界一行，和 Hills 的 "Dolby Profile: 5" 对齐。 */
    private String dvInfoLine() {
        int profile = dvProfile();
        if (profile == 0) return "";
        String name = profile > 0 ? String.valueOf(profile) : "未知";
        String mode = MpvPrefs.dvCorrection(this);
        String how = "off".equals(mode) ? "交给系统解码" : ("hw".equals(mode) ? "MPV + 硬件修正" : "MPV + 软件修正");
        return "\n杜比视界: Profile " + name + "（" + how + "）";
    }

    private int videoW, videoH, videoCount;

    /* ---------------------------------------------------------------- chrome */

    private void toggleChrome() {
        if (chromeVisible) {
            ui.removeCallbacks(hideChrome);
            setChromeVisible(false);
        } else {
            // 必须走 showChrome：直接 setChromeVisible(true) 不会安排隐藏，
            // 控制层就再也不会自己消失。
            showChrome();
        }
    }

    private void showChrome() {
        setChromeVisible(true);
        ui.removeCallbacks(hideChrome);
        ui.postDelayed(hideChrome, CHROME_HIDE_MS);
    }

    private void setChromeVisible(boolean v) {
        v=v&&!locked;
        chromeVisible = v;
        animateChromeEdge(chromeTop, v, -dp(10));
        animateChromeEdge(chromeBottom, v, dp(10));
        if (leftRail != null) animateChromeEdge(leftRail, v && !locked, 0);
        if (speedPill != null) animateChromeEdge(speedPill, v && !locked, 0);
        if (lockChip != null) lockChip.setVisibility(locked ? View.VISIBLE : View.GONE);
        if (v && backend != null) setPlayIcon(backend.isPlaying());
        updateHwChip();
        updateSystemBars();
        updateBufferHud();
    }

    private void animateChromeEdge(final View view, final boolean show, final int slidePx) {
        if (view == null) return;
        final boolean anim = Theme.get().style.animations;
        final android.view.animation.PathInterpolator ease = new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f);
        view.animate().cancel();
        if (show) {
            if (view.getVisibility() != View.VISIBLE) {
                view.setAlpha(0f);
                if (anim && slidePx != 0) view.setTranslationY(slidePx);
                view.setVisibility(View.VISIBLE);
            }
            if (anim) {
                view.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(ease).start();
            } else {
                view.animate().alpha(1f).setDuration(120).start();
            }
        } else {
            if (view.getVisibility() != View.VISIBLE) return;
            if (anim) {
                view.animate().alpha(0f).translationY(slidePx).setDuration(150).setInterpolator(ease)
                        .withEndAction(() -> { if (!chromeVisible || locked) view.setVisibility(View.GONE); }).start();
            } else {
                view.animate().alpha(0f).setDuration(120)
                        .withEndAction(() -> { if (!chromeVisible || locked) view.setVisibility(View.GONE); }).start();
            }
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, sec);
        return String.format("%02d:%02d", m, sec);
    }

    /* ---------------------------------------------------------------- playback reporting */

    private void newReporter() {
        playbackReport = EmbyApi.reporter(reportingAccount, auth, itemId, mediaSourceId,
                playSessionId, liveStreamId, playMethod);

        terminalEnded = false;
    }

    private boolean actualPaused() {
        // Poll both cores, not a constant false heartbeat; explicit intent covers MPV's async pause command.
        return explicitPaused || backgrounded || backend == null || !backend.isPlaying();
    }

    private long reportPosition() {
        if (backend == null || terminalEnded || playbackFailed) return lastKnownPositionMs;
        long raw = Math.max(0, backend.positionMs());
        if (pendingSeekMs >= 0) {
            // New-core and async seek positions are temporarily stale. Never report the old file's zero.
            if (Math.abs(raw - pendingSeekMs) <= 2000L) {
                pendingSeekMs = -1;
                lastKnownPositionMs = raw;
                positionObserved = true;
            }
            return lastKnownPositionMs;
        }
        if (raw > 0 || (positionObserved && lastKnownPositionMs == 0)) {
            lastKnownPositionMs = raw;
            positionObserved = true;
        }
        return lastKnownPositionMs;
    }

    /** Highest buffered percentage drawn so far; reset on any seek or item change. */
    private int secondaryProgress;
    /** Last drawn playhead percentage, used to keep the thumb from jittering backwards. */
    private int lastDrawnProgress;
    /** Wall-clock driven playhead, resynced to the backend whenever it drifts. */
    private long smoothPositionMs = -1, smoothAtMs;
    private boolean smoothRunning;

    /**
     * The backend position arrives in uneven steps (a buffered segment, a late property push,
     * a decoder hiccup), so drawing it directly makes the bar creep and stutter. Advance a
     * local clock at play speed instead, and snap back to the real position when it drifts.
     */
    private long smoothedPosition(long duration) {
        long real = backend == null ? 0 : backend.positionMs();
        long now = android.os.SystemClock.elapsedRealtime();
        boolean playing = backend != null && backend.isPlaying() && !explicitPaused
                && !backgrounded && !bufferingNow();
        if (smoothPositionMs < 0 || Math.abs(real - smoothPositionMs) > 900 || !playing) {
            smoothPositionMs = real;
            smoothAtMs = now;
            smoothRunning = playing;
            return real;
        }
        if (playing) {
            long advanced = now - smoothAtMs;
            if (advanced > 0) {
                smoothPositionMs += advanced;
                smoothAtMs = now;
            }
        }
        if (duration > 0 && smoothPositionMs > duration) smoothPositionMs = duration;
        return Math.max(0, smoothPositionMs);
    }

    /** Avoids drifting ahead while the player is not actually advancing frames. */
    private boolean bufferingNow() {
        return backend != null && backend.isBuffering();
    }

    private void seekToReported(long positionMs) {
        if (backend == null || released) return;
        long duration = effectiveDuration();
        long target = Math.max(0, positionMs);
        if (duration > 0) target = Math.min(duration, target);
        pendingSeekMs = target;
        secondaryProgress = 0;
        lastDrawnProgress = 0;
        smoothPositionMs = -1;
        lastKnownPositionMs = target; // an intentional rewind to zero is a valid position
        positionObserved = true;
        backend.seekTo(target);
        if(danmaku!=null)danmaku.seek(target);
        report(true);
    }

    /** Local position capture only. No playback-period HTTP reporting. */
    private void report(boolean force) {
        if(!released&&!terminalEnded) reportPosition();
    }

    private void stopReporting(boolean failed) {
        if(playbackReport==null||playbackReport.isStopped()||!everPrepared) return;
        long pos=reportPosition();
        playbackReport.duration(effectiveDuration());
        // Some Emby servers require a Playing session before accepting Stopped.
        // These requests are queued together only now, never while watching.
        playbackReport.finish(pos,actualPaused(),effectiveDuration()>0,curVol<=0,failed);
    }

    /** Old-core queued END_FILE/SHUTDOWN/READY must not affect the newly opened core. */
    private PlaybackBackend.Listener listenerForBackend() {
        final int generation = backendGeneration;
        return new PlaybackBackend.Listener() {
            private boolean valid() { return !released && !terminalEnded && generation == backendGeneration; }
            public void onPrepared(long d) { if (valid()) PlayerActivity.this.onPrepared(d); }
            public void onProgress(long p, long d) { if (valid()) PlayerActivity.this.onProgress(p, d); }
            public void onEnded() { if (valid()) PlayerActivity.this.onEnded(); }
            public void onError(String m) { if (valid()) PlayerActivity.this.onError(m); }
            public void onTracks(int v, int a, int t) { if (valid()) PlayerActivity.this.onTracks(v, a, t); }
            public void onSubtitleText(String t) { if (valid()) PlayerActivity.this.onSubtitleText(t); }
            public void onVideoSize(int w, int h) { if (valid()) PlayerActivity.this.onVideoSize(w, h); }
            public void onInfo(String t) { if (valid()) PlayerActivity.this.onInfo(t); }
        };
    }

    @Override
    public void onBackPressed() {
        if(drawer!=null&&drawer.close()) return;
        if (chromeVisible && !isFinishing()) {
            finish();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if(drawer!=null&&drawer.isShowing()&&keyCode!=KeyEvent.KEYCODE_BACK)
            return super.onKeyDown(keyCode,e);
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                togglePlay(); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                nudge(10); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                nudge(-10); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (!chromeVisible) { showChrome(); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (backend != null && !chromeVisible) { seekToReported(Math.max(0, backend.positionMs() - 10000)); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (backend != null && !chromeVisible) { seekToReported(backend.positionMs() + 10000); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (!chromeVisible && backend != null) { backend.setVolume(Math.min(1f, curVol + .1f)); curVol = Math.min(1f, curVol + .1f); return true; }
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!chromeVisible && backend != null) { backend.setVolume(Math.max(0f, curVol - .1f)); curVol = Math.max(0f, curVol - .1f); return true; }
                break;
            default:
                break;
        }
        return super.onKeyDown(keyCode, e);
    }

    private float curVol = 1f;

    @Override
    protected void onResume() {
        super.onResume();
        if(Build.VERSION.SDK_INT>=26&&!isInPictureInPictureMode())wasPip=false;
        backgrounded = false;
        if(danmaku!=null)danmaku.foreground(true);
        if (!released && !terminalEnded && !playbackFailed && preparedFlag) {
            if (playbackReport == null || playbackReport.isStopped()) newReporter();
            report(true);
        }
    }

    /* --------------------------------------------------- watched threshold */

    /** Percent of the runtime after which the item is reported as watched. 0 disables it. */
    public static int watchThreshold() {
        try {
            int value = prefs().getInt("watched_threshold", 90);
            return value <= 0 ? 0 : Math.max(50, Math.min(99, value));
        } catch (Throwable t) {
            return 90;
        }
    }

    public static void setWatchThreshold(int percent) {
        try {
            prefs().edit().putInt("watched_threshold", Math.max(0, Math.min(99, percent))).apply();
        } catch (Throwable ignored) {}
    }

    /** Shown by the settings row. */
    public static String watchLabel() {
        int value = watchThreshold();
        return value <= 0 ? "关闭" : value + "%";
    }

    /** Fires once per playback, the moment the position crosses the configured threshold. */
    private void maybeMarkWatched(long position, long duration) {
        if (watchedReported || duration <= 0 || itemId == null || itemId.isEmpty()) return;
        int percent = watchThreshold();
        if (percent <= 0) return;
        if (position * 100 < duration * percent) return;
        watchedReported = true;
        final Server s = reportingAccount;
        if (s == null || s.userId == null || s.userId.isEmpty()) return;
        final String target = itemId;
        // Exact same request the detail page's 标记看完 button sends, and silent on purpose:
        // crossing a threshold is not an event worth interrupting playback for.
        new Thread(() -> EmbyApi.raw(s, "POST",
                "Users/" + EmbyApi.enc(s.userId) + "/PlayedItems/" + EmbyApi.enc(target),
                null, null, 20), "watched-mark").start();
    }

    private boolean watchedReported;

    @Override protected void onPause() {
        if(drawer!=null) drawer.closeImmediately();
        super.onPause();
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode() && !isFinishing()) return;
        backgrounded = true;viewSegmentMs=0;viewMonthlyCreditedMs=0;viewMonthKey=0;viewMarkPos=-1;
        if(danmaku!=null)danmaku.foreground(false);
        explicitPaused = true;
        if (backend != null) {
            reportPosition();
            backend.pause(); // also stop autoplay if the app backgrounds while buffering
            setPlayIcon(false);
        }
        report(true);
        // Enqueue final stop BEFORE the underlying homepage resumes, not only in onDestroy.
        if (isFinishing()) stopReporting(playbackFailed);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Do not end a still-running PiP session.
        if(Build.VERSION.SDK_INT>=26 && (wasPip||isInPictureInPictureMode())&&!isChangingConfigurations()){
            stopReporting(playbackFailed);released=true;ui.removeCallbacksAndMessages(null);releaseBackend();if(!isFinishing())finish();return;
        }
        if(isFinishing()) stopReporting(playbackFailed);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putLong("playback_position_ms", reportPosition());
        state.putBoolean("orientation_portrait", manualPortrait);
        state.putString("video_layout_mode", videoLayoutMode);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        if(danmaku!=null){danmaku.destroy();danmaku=null;}
        if(drawer!=null) {drawer.destroy();drawer=null;}
        stopReporting(playbackFailed);
        released = true;
        ui.removeCallbacksAndMessages(null);
        releaseBackend();
        KeepAliveJobs.playerStopped(this);
        super.onDestroy();
    }

    /* ---------------------------------------------------------------- backend listener */

    @Override
    public void onPrepared(long durationMs) {
        if (released || terminalEnded || playbackFailed) return;
        if (durationMs > 0) fetchedDuration = durationMs;
        preparedFlag = true;
        everPrepared=true;
        updateBufferHud();
        if (backend != null) {
            backend.setSpeed(speed);
            if (explicitPaused || backgrounded) backend.pause();
        }
        restoreAudioTrack();
        restoreSubtitle();
        report(true);
    }

    @Override
    public void onProgress(long positionMs, long durationMs) {
        if(danmaku!=null)danmaku.wake();
        if (released || terminalEnded || playbackFailed) return;
        if (durationMs > 0) fetchedDuration = durationMs;
        reportPosition();
    }

    @Override
    public void onEnded() {
        if (released || terminalEnded || playbackFailed) return;
        long pos = reportPosition();
        long dur = effectiveDuration();
        android.util.Log.i("EP_PLAY", "onEnded at " + pos + " dur=" + dur);
        // MPV maps END_FILE (including a network error) to ended; only near-duration EOF is completion.
        // Never POST PlayedItems: the server applies its configured resume/completion thresholds.
        boolean naturalEnd = preparedFlag && positionObserved && dur > 0 && pos > 0
                && pos >= dur - Math.min(2000L, Math.max(1L, dur / 20));
        if (!naturalEnd) {
            onError("视频流提前结束，已保留实际播放位置。可以换内核重试。");
            return;
        }
        stopReporting(false); // true position, never substitute duration to mark a truncated stream played
        terminalEnded = true;
        if (autoNext() && nextItemId != null && !nextItemId.isEmpty()) {
            toast("下一集：" + nextItemTitle);
            playNext();
            return;
        }
        if (!isFinishing()) finish();
    }

    /** 最近一次内核报错的摘要（已去掉 query，不含令牌），供「播放诊断」展示。 */
    private String lastBackendError = "";
    /** 真正交给内核的地址（可能是本地代理），诊断用。 */
    private String openedUrl = "";

    @Override
    public void onError(String message) {
        try {
            String m = message == null ? "" : message;
            int q = m.indexOf('?');
            if (q > 0) m = m.substring(0, q);
            lastBackendError = m.length() > 400 ? m.substring(0, 400) : m;
        } catch (Throwable ignored) {}
        if (released || terminalEnded || playbackFailed || isFinishing()) return;
        // A failed audio-track switch on Exo is a decoder problem, not a broken stream:
        // hand the item to mpv at the same position instead of ending playback.
        if (CORE_EXO.equals(core) && !audioSwitchFallbackDone) {
            // Exo failures here are decoder-side (high bitrate / 50 fps / 4K): hand the same
            // item to mpv at the current position once instead of bouncing the user back.
            audioSwitchFallbackDone = true;
            onInfo("Exo 解码这一路失败，已自动切到 MPV 内核继续播放");
            switchCore(CORE_MPV, false);
            return;
        }
        reportPosition(); // wait until exit to submit a failed stream position
        playbackFailed = true;
        explicitPaused = true;
        if (backend != null) backend.pause();
        // Backend errors can embed authenticated URLs. Do not log/display their raw message.
        android.util.Log.w("EP_PLAY", "backend playback failure");
        updateBufferHud();
        drawer.showMessage("播放失败",
                "视频流无法继续播放，已保留实际播放位置。\n\n可以换另一个内核再试一次。",
                PlayerDrawer.choices(new String[]{"换内核","退出"},-1),w -> {
                    if(w==0) switchCore(CORE_MPV.equals(core) ? CORE_EXO : CORE_MPV);
                    else finish();
                });
    }

    @Override
    public void onTracks(int videoCount, int audioCount, int subCount) {
        this.videoCount = videoCount;
        this.audioCount = audioCount;
        this.subCount = subCount;
        restoreAudioTrack();
        restoreSubtitle();
        if (btnAudio != null) btnAudio.setContentDescription(audioDescription());
        if (btnSub != null) btnSub.setContentDescription(subtitleDescription());
        // Exo has no AC3/EAC3/DTS/TrueHD decoder. If the server still handed us a stream whose
        // only audio track is one of those, Exo reports video-only tracks and plays silently.
        // Fall back to mpv once, which ships a full ffmpeg audio decoder set.
        if (!released && audioCount <= 0 && videoCount > 0
                && CORE_EXO.equals(core) && !silentAudioFallbackDone
                && isMpvAvailable() && everPrepared) {
            silentAudioFallbackDone = true;
            onInfo("Exo 无可用音轨解码器，已切换到 mpv 内核");
            switchCore(CORE_MPV, false);
        }
    }

    @Override
    public void onSubtitleText(String text) {
        subView.setText(text == null ? "" : text);
        clampSubtitlePosition();
    }

    @Override
    public void onVideoSize(int width, int height) {
        videoW = width;
        videoH = height;
    }

    /** Set once per playback, so a Dolby Vision stream only bounces to mpv a single time. */
    private boolean dvFallbackDone;

    @Override
    public void onInfo(String text) {
        if ("dolby-vision".equals(text)) {
            onDolbyVisionDetected();
            return;
        }
        technicalSummary=text==null?"":text;
    }

    /**
     * HDR/Dolby Vision needs reshaping the platform decoder does not perform here, so the
     * picture comes out green or purple. mpv (libplacebo) does it, and it is already the
     * core used for this case by the reference client.
     */
    private void onDolbyVisionDetected() {
        if (released || isFinishing() || dvFallbackDone) return;
        dvFallbackDone = true;
        technicalSummary = "杜比视界片源";
        // ExoPlayer renders it directly now (SurfaceView keeps the HDR pipeline), so there is
        // no core switch here: the reference client stays on ExoPlayer for these too.
        android.util.Log.i("EP_PLAY", "dolby vision stream, rendering via surface view");
    }

    /* ---------------------------------------------------------------- launcher */

    public static Intent intent(Context ctx, Server s, String itemId, String title,
                                String url, String mediaSourceId, long startMs,
                                String auth, String subUrl, String subLang) {
        Intent i = new Intent(ctx, PlayerActivity.class);
        i.putExtra(EXTRA_URL, url);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_START_MS, startMs);
        i.putExtra(EXTRA_SERVER_ID, s == null ? "" : s.id);
        i.putExtra(EXTRA_REPORT_USER_ID, s == null ? "" : s.userId);
        i.putExtra(EXTRA_REPORT_USER_AGENT, s == null ? "" : s.userAgent);
        i.putExtra(EXTRA_REPORT_URL, s == null ? "" : s.url);
        i.putExtra(EXTRA_REPORT_DEVICE_ID, s == null ? "" : (s.deviceId == null || s.deviceId.isEmpty()
                ? EmbyApi.deviceId(s.url + s.username) : s.deviceId));
        i.putExtra(EXTRA_ITEM_ID, itemId == null ? "" : itemId);
        i.putExtra(EXTRA_MEDIA_SOURCE_ID, mediaSourceId == null ? "" : mediaSourceId);
        i.putExtra(EXTRA_AUTH, auth == null ? "" : auth);
        i.putExtra(EXTRA_SUB_URL, subUrl == null ? "" : subUrl);
        i.putExtra(EXTRA_SUB_LANG, subLang == null ? "" : subLang);
        return i;
    }
}
