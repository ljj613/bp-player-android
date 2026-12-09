package com.yamada.embypocket.play;

import com.yamada.embypocket.PlaybackUa;
import com.yamada.embypocket.ExoPrefs;

import android.content.Context;
import android.os.Build;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import android.os.Handler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ExoPlayer / Media3 backend. Handles HLS, DASH, SmoothStreaming, progressive MP4/MKV,
 * embedded + external subtitles, hardware decoding via MediaCodec.
 */
public class ExoBackend extends PlaybackBackend implements Player.Listener {

    private ExoPlayer player;
    private DefaultMediaSourceFactory mediaSourceFactory;
    /**
     * SurfaceView, not TextureView: a TextureView funnels frames through GL without the HDR
     * transfer function, so Dolby Vision / HDR10 output came out green or purple. SurfaceView
     * is composited by the platform and keeps the colour pipeline intact.
     */
    private final FrameLayout videoFrame;
    private final android.view.SurfaceView surface;
    private final android.view.View.OnLayoutChangeListener layoutListener;
    private String videoLayout = "fit";
    private double sourceAspect;
    private int unappliedRotation;
    private volatile boolean buffering;
    /** A next episode sits in this player's playlist and has not been played yet. */
    private volatile boolean appendedNext;
    private volatile ByteRate byteRate = new ByteRate();
    private String pendingSubtitleUrl;
    private String pendingSubtitleLang;
    private boolean subtitleEnabled = true;
    private final StringBuilder sb = new StringBuilder();

    public ExoBackend(Context ctx, ViewGroup container, Listener listener) {
        super(container, listener);
        videoFrame = new FrameLayout(ctx);
        videoFrame.setClipChildren(true);
        videoFrame.setClipToPadding(true);
        container.setClipChildren(true);
        container.setClipToPadding(true);
        surface = new android.view.SurfaceView(ctx);
        videoFrame.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        container.addView(videoFrame, 0, new ViewGroup.LayoutParams(-1, -1));
        layoutListener = (view, l, t, r, b, oldL, oldT, oldR, oldB) -> updateVideoLayout();
        videoFrame.addOnLayoutChangeListener(layoutListener);
        surface.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB)
                -> updateVideoRotation());
    }

    /**
     * Honours the video/audio decode choice from settings: "hw" keeps only hardware codecs,
     * "sw" keeps only software ones, "auto" passes media3's own ordering through untouched.
     * An empty result falls back to the full list - we never make a stream unplayable.
     */
    private static final class PrefSelector implements MediaCodecSelector {
        private final String video;
        private final String audio;

        PrefSelector(String video, String audio) {
            this.video = video;
            this.audio = audio;
        }

        @Override
        public List<MediaCodecInfo> getDecoderInfos(String mimeType, boolean requiresSecureDecoder,
                                                    boolean requiresTunnelingDecoder)
                throws MediaCodecUtil.DecoderQueryException {
            List<MediaCodecInfo> all = MediaCodecSelector.DEFAULT
                    .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            String pref = mimeType != null && mimeType.startsWith("audio/") ? audio : video;
            if (all == null || all.isEmpty() || ExoPrefs.AUTO.equals(pref)) return all;
            List<MediaCodecInfo> filtered = new ArrayList<>();
            for (MediaCodecInfo info : all) {
                boolean software = isSoftware(info);
                if (ExoPrefs.SW.equals(pref) == software) filtered.add(info);
            }
            return filtered.isEmpty() ? all : filtered;
        }

        private static boolean isSoftware(MediaCodecInfo info) {
            if (info == null) return false;
            if (Build.VERSION.SDK_INT >= 29) return info.softwareOnly;
            String name = info.name == null ? "" : info.name.toLowerCase(java.util.Locale.US);
            return name.startsWith("omx.google.") || name.startsWith("c2.android.")
                    || name.contains("software") || name.contains("sw.decoder");
        }
    }

    @Override
    public String id() {
        return "exo";
    }

    @Override
    public String displayName() {
        return "ExoPlayer";
    }

    public void open(String url, Map<String, String> headers, long startPositionMs, String title) {
        stopPlayer();
        prepared = false;
        durationMs = 0;
        buffering = false;
        sourceAspect = 0;
        unappliedRotation = 0;
        updateVideoLayout();
        // Each open gets its own listener: late callbacks from a released player
        // cannot contaminate the new stream's sliding byte window.
        ByteRate meter = new ByteRate();
        byteRate = meter;
        Context ctx = container.getContext();

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setTransferListener(meter)
                .setUserAgent(PlaybackUa.current())
                .setConnectTimeoutMs(20000)
                .setReadTimeoutMs(20000)
                .setAllowCrossProtocolRedirects(true);
        if (headers != null && !headers.isEmpty()) {
            http.setDefaultRequestProperties(headers);
        }
        DefaultDataSource.Factory ds = new DefaultDataSource.Factory(ctx, http);
        // Optional on-disk cache: keeps re-watched titles off the network entirely.
        long diskBytes = ExoPrefs.diskBytes(ctx);
        DataSource.Factory source = ds;
        MediaItem offlineItem=null;
        if("bp-offline".equals(Uri.parse(url).getScheme())){
            try{
                com.yamada.embypocket.PlaybackDownloads downloads=com.yamada.embypocket.PlaybackDownloads.get(ctx);
                String id=Uri.parse(url).getHost();
                downloads.acquireOfflinePlayback();offlineDownloads=downloads;
                source=downloads.offlineSource(id);offlineItem=downloads.mediaItem(id);
            }catch(java.io.IOException failure){
                if(offlineDownloads!=null){offlineDownloads.releaseOfflinePlayback();offlineDownloads=null;}
                listener.onError(failure.getMessage()==null?"本地下载内容不完整或已被移除":failure.getMessage());return;
            }
        }else if (diskBytes > 0) {
            SimpleCache cache = ExoPrefs.cache(ctx, diskBytes);
            if (cache != null) {
                // Bounded read-ahead: without a flag CacheDataSource reads the WHOLE file
                // before the first frame, which is exactly what made startup crawl on a
                // large buffer setting.
                source = new CacheDataSource.Factory()
                        .setCache(cache)
                        .setUpstreamDataSourceFactory(ds)
                        // No FLAG_BLOCK_ON_CACHE: with only the head of an episode cached it
                        // played the cached part and then stalled. Read-ahead stays continuous.
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
            }
        }
        DefaultRenderersFactory renderers = new FfmpegRenderersFactory(ctx)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector(new PrefSelector(
                        ExoPrefs.videoDecoder(ctx), ExoPrefs.audioDecoder(ctx)));
        DefaultLoadControl.Builder load = new DefaultLoadControl.Builder();
        int bufferSecs = ExoPrefs.bufferSecs(ctx);
        if (bufferSecs > 0) {
            int maxMs = bufferSecs * 1000;
            // Reference values: min == max. This is what keeps the loader topping the buffer
            // up continuously; a small minimum instead let it fill the whole window, stop, and
            // then catch up in a burst after playback drained it.
            load.setBufferDurationsMs(maxMs, maxMs, 500, 2000);
            load.setBackBuffer(15000, false);
        }
        int bufferMb = ExoPrefs.bufferMb(ctx);
        if (bufferMb > 0) load.setTargetBufferBytes(bufferMb * 1024 * 1024);

        mediaSourceFactory = new DefaultMediaSourceFactory(source);
        player = new ExoPlayer.Builder(ctx, renderers)
                .setLoadControl(load.build())
                .setMediaSourceFactory(mediaSourceFactory)
                .build();
        // media3's own prefetcher: a source handed to it is read into the shared cache in the
        // background, so the switch is a cache hit instead of a cold start.
        if (offlineItem==null&&com.yamada.embypocket.PreloadNext.enabled(ctx, "exo")) {
            try {
                player.setPreloadConfiguration(new ExoPlayer.PreloadConfiguration(
                        com.yamada.embypocket.PreloadNext.preloadDurationUs(ctx, "exo")));
            } catch (Throwable ignored) {}
        }
        player.setVideoSurfaceView(surface);
        // Geometry is ours; MediaCodec must not independently crop/stretch the image.
        player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
        player.setHandleAudioBecomingNoisy(true);
        player.addListener(this);

        MediaItem.Builder mb = offlineItem==null?new MediaItem.Builder().setUri(Uri.parse(url)):offlineItem.buildUpon();
        // Same custom key the preload path uses, so a preloaded episode is found on open.
        if(offlineItem==null)mb.setCustomCacheKey(com.yamada.embypocket.PreloadNext.cacheKey(url));
        mb.setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder()
                .setTitle(title == null ? "" : title).build());

        if (pendingSubtitleUrl != null && !pendingSubtitleUrl.isEmpty()) {
            String mime = guessSubtitleMime(pendingSubtitleUrl);
            if (mime != null) {
                MediaItem.SubtitleConfiguration sub = new MediaItem.SubtitleConfiguration.Builder(
                        Uri.parse(pendingSubtitleUrl))
                        .setMimeType(mime)
                        .setLanguage(pendingSubtitleLang == null ? "" : pendingSubtitleLang)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build();
                mb.setSubtitleConfigurations(java.util.Collections.singletonList(sub));
            }
        }

        player.setMediaItem(mb.build());
        if (startPositionMs > 0) player.seekTo(startPositionMs);
        player.prepare();
        player.setPlayWhenReady(true);

        ui.post(() -> listener.onInfo("ExoPlayer " + Util3.version()));
    }

    /** Attach an external subtitle before open(), or later while playing. */
    public void setExternalSubtitle(String url, String lang) {
        this.pendingSubtitleUrl = url;
        this.pendingSubtitleLang = lang;
        if (player == null) return;
        String mime = guessSubtitleMime(url);
        if (mime == null) return;
        MediaItem cur = player.getCurrentMediaItem();
        if (cur == null) return;
        MediaItem sub = cur.buildUpon().setSubtitleConfigurations(
                java.util.Collections.singletonList(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
                        .setMimeType(mime)
                        .setLanguage(lang == null ? "" : lang)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build())).build();
        long pos = player.getCurrentPosition();
        boolean wasPlaying = player.isPlaying();
        player.setMediaItem(sub, pos);
        player.prepare();
        player.setPlayWhenReady(wasPlaying);
    }

    private static String guessSubtitleMime(String url) {
        String u = url.toLowerCase();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        if (u.endsWith(".srt")) return androidx.media3.common.MimeTypes.APPLICATION_SUBRIP;
        if (u.endsWith(".vtt")) return androidx.media3.common.MimeTypes.TEXT_VTT;
        if (u.endsWith(".ass") || u.endsWith(".ssa")) return androidx.media3.common.MimeTypes.TEXT_SSA;
        if (u.endsWith(".ttml") || u.endsWith(".dfxp")) return androidx.media3.common.MimeTypes.APPLICATION_TTML;
        return null;
    }

    @Override
    public void setVideoLayout(String mode) {
        videoLayout = VideoAspect.normalizeMode(mode);
        updateVideoLayout();
    }

    private void updateVideoLayout() {
        VideoAspect.Bounds bounds = VideoAspect.measure(videoFrame.getWidth(),
                videoFrame.getHeight(), sourceAspect, videoLayout);
        if (bounds.width <= 0 || bounds.height <= 0) return;
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (p.width != bounds.width || p.height != bounds.height) {
            p.width = bounds.width;
            p.height = bounds.height;
            p.gravity = Gravity.CENTER;
            surface.setLayoutParams(p);
        }
        updateVideoRotation();
    }

    /** A SurfaceView cannot take a matrix, so an unapplied decoder rotation is applied here. */
    private void updateVideoRotation() {
        if (surface == null) return;
        int rotation = ((unappliedRotation % 360) + 360) % 360;
        surface.setRotation(rotation);
        if (rotation == 90 || rotation == 270) {
            // Rotating around the centre keeps it inside videoFrame for the common case.
            surface.setPivotX(surface.getWidth() / 2f);
            surface.setPivotY(surface.getHeight() / 2f);
        }
    }

    /* -------- controls -------- */

    @Override public void play() { if (player != null) player.play(); }

    /** Ask the player to cache the next item into the same SimpleCache it plays from. */
    @Override public boolean preloadNext(android.net.Uri uri, java.util.Map<String, String> headers, long durationUs) {
        if (player == null || uri == null) return false;
        if (!com.yamada.embypocket.PreloadNext.enabled(container.getContext())) return false;
        try {
            player.setPreloadConfiguration(new ExoPlayer.PreloadConfiguration(durationUs));
            MediaItem item = new MediaItem.Builder()
                    .setUri(uri)
                    .setMediaId(uri.toString())
                    .setCustomCacheKey(com.yamada.embypocket.PreloadNext.cacheKey(uri.toString()))
                    .build();
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory();
            if (headers != null && !headers.isEmpty()) http.setDefaultRequestProperties(headers);
            player.addMediaSource(new DefaultMediaSourceFactory(http).createMediaSource(item));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
    @Override public void pause() { if (player != null) player.pause(); }
    @Override public void seekTo(long ms) { if (player != null) player.seekTo(ms); }
    @Override public void setSpeed(float s) { if (player != null) player.setPlaybackSpeed(s); }
    @Override public void setVolume(float v) { if (player != null) player.setVolume(v); }

    @Override
    public void selectAudioTrack(int index) {
        if (player == null) return;
        androidx.media3.common.TrackSelectionParameters.Builder b =
                player.getTrackSelectionParameters().buildUpon();
        if (index < 0) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false);
        } else {
            int n = 0;
            for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
                for (int i = 0; i < g.length; i++) {
                    if (n++ != index) continue;
                    b.setOverrideForType(new androidx.media3.common.TrackSelectionOverride(g.getMediaTrackGroup(), i));
                    player.setTrackSelectionParameters(b.build());
                    return;
                }
            }
        }
        player.setTrackSelectionParameters(b.build());
    }

    @Override
    public void selectSubtitle(int index) {
        if (player == null) return;
        androidx.media3.common.TrackSelectionParameters.Builder b =
                player.getTrackSelectionParameters().buildUpon();
        if (index < 0) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);
        } else {
            int n = 0;
            for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
                if (g.getType() != C.TRACK_TYPE_TEXT) continue;
                for (int i = 0; i < g.length; i++) {
                    if (n++ != index) continue;
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false);
                    b.setOverrideForType(new androidx.media3.common.TrackSelectionOverride(g.getMediaTrackGroup(), i));
                    player.setTrackSelectionParameters(b.build());
                    return;
                }
            }
        }
        player.setTrackSelectionParameters(b.build());
    }

    @Override
    public void setSubtitleEnabled(boolean enabled) {
        this.subtitleEnabled = enabled;
        if (player == null) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled).build());
        if (!enabled) ui.post(() -> listener.onSubtitleText(""));
    }

    @Override public boolean isPlaying() { return player != null && player.isPlaying(); }
    @Override public long positionMs() { return player == null ? 0 : player.getCurrentPosition(); }
    @Override public boolean isBuffering() { return buffering; }
    @Override public long networkBytesPerSecond() { return byteRate.rate(SystemClock.elapsedRealtime()); }
    @Override public long bufferedPositionMs() {
        if (player == null) return 0;
        long buffered = player.getBufferedPosition();
        return buffered == C.TIME_UNSET ? 0 : Math.max(0, buffered);
    }

    /**
     * Queues the next episode in this very player, so its first seconds are already read while
     * the current one is still playing. This is the same shape the reference client uses.
     */
    public boolean appendNext(String url, String title) {
        if (player == null || mediaSourceFactory == null || url == null || url.isEmpty()) return false;
        try {
            MediaItem item = new MediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setCustomCacheKey(com.yamada.embypocket.PreloadNext.cacheKey(url))
                    .setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder()
                            .setTitle(title == null ? "" : title).build())
                    .build();
            androidx.media3.exoplayer.source.MediaSource source =
                    mediaSourceFactory.createMediaSource(item);
            for (int i = 0; i < player.getMediaItemCount(); i++) {
                MediaItem existing = player.getMediaItemAt(i);
                if (existing != null && item.mediaId.equals(existing.mediaId)) return true;
            }
            player.addMediaSource(source);
            appendedNext = true;
            return true;
        } catch (Throwable error) {
            ui.post(() -> listener.onInfo("appendNext: " + error.getMessage()));
            return false;
        }
    }

    /** True once a next episode is queued inside the player and can be reached instantly. */
    public boolean hasAppendedNext() { return appendedNext && player != null && player.hasNextMediaItem(); }

    /** Moves playback onto the queued episode without tearing the player down. */
    public boolean seekToAppendedNext() {
        if (!hasAppendedNext()) return false;
        try {
            player.seekToNextMediaItem();
            player.play();
            appendedNext = false;
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private com.yamada.embypocket.PlaybackDownloads offlineDownloads;
    private void stopPlayer() {
        buffering = false;
        byteRate.close();
        if (player != null) {
            try { player.removeListener(this); player.release(); } catch (Throwable ignored) {}
            player = null;
        }
        if(offlineDownloads!=null){offlineDownloads.releaseOfflinePlayback();offlineDownloads=null;}
    }

    @Override
    public void release() {
        super.release();
        stopPlayer();
        sourceAspect = 0;
        unappliedRotation = 0;
        videoFrame.removeOnLayoutChangeListener(layoutListener);
        try { container.removeView(videoFrame); } catch (Throwable ignored) {}
    }

    @Override
    public String technicalInfo() {
        if (player == null) return "";
        StringBuilder b = new StringBuilder();
        for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (!g.isSelected()) continue;
            for (int i = 0; i < g.length; i++) {
                androidx.media3.common.Format f = g.getTrackFormat(i);
                b.append(f.sampleMimeType == null ? "?" : f.sampleMimeType);
                if (f.width > 0) b.append(' ').append(f.width).append('x').append(f.height);
                if (f.bitrate > 0) b.append(' ').append(f.bitrate / 1000).append("kbps");
                b.append('\n');
            }
        }
        if (player.getVideoFormat() != null && player.getVideoFormat().codecs != null) {
            b.append("codec: ").append(player.getVideoFormat().codecs).append('\n');
        }
        return b.toString().trim();
    }

    /* -------- Player.Listener -------- */

    @Override
    public void onPlaybackStateChanged(int state) {
        buffering = player != null && state == Player.STATE_BUFFERING;
        if (player == null) return;
        if (state == Player.STATE_READY) {
            long d = player.getDuration();
            durationMs = d == C.TIME_UNSET ? 0 : d;
            if (!prepared) {
                prepared = true;
                ui.post(() -> listener.onPrepared(durationMs));
            }
        } else if (state == Player.STATE_ENDED) {
            ui.post(listener::onEnded);
        }
    }

    @Override
    public void onPlayerError(androidx.media3.common.PlaybackException e) {
        buffering = false;
        ui.post(() -> listener.onError(e.getErrorCodeName() + ": " + e.getMessage()));
    }

    @Override
    public void onTracksChanged(androidx.media3.common.Tracks tracks) {
        int v = 0, a = 0, s = 0;
        boolean dv = false;
        for (androidx.media3.common.Tracks.Group g : tracks.getGroups()) {
            int n = g.length;
            if (g.getType() == C.TRACK_TYPE_VIDEO) {
                v += n;
            }
            else if (g.getType() == C.TRACK_TYPE_AUDIO) a += n;
            else if (g.getType() == C.TRACK_TYPE_TEXT) s += n;
        }
        // Dolby Vision needs reshaping (RPU) that MediaCodec here does not do: the picture
        // comes out green/purple. Flag it so the caller can move to mpv, which has libplacebo.
        dv = isDolbyVision();
        final int fv = v, fa = a, fs = s;
        final boolean fdv = dv;
        ui.post(() -> listener.onTracks(fv, fa, fs));
        if (fdv) ui.post(() -> listener.onInfo("dolby-vision"));
    }

    /** True when the selected video track advertises a Dolby Vision codec profile. */
    private boolean isDolbyVision() {
        try {
            if (player == null) return false;
            androidx.media3.common.Format f = player.getVideoFormat();
            if (f == null || f.codecs == null) return false;
            String codecs = f.codecs.toLowerCase(java.util.Locale.ROOT);
            return codecs.startsWith("dvhe") || codecs.startsWith("dvh1")
                    || codecs.startsWith("dav1") || codecs.contains("dolby")
                    || (f.sampleMimeType != null && f.sampleMimeType.contains("dolby-vision"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void onVideoSizeChanged(androidx.media3.common.VideoSize size) {
        sourceAspect = VideoAspect.sourceRatio(size.width, size.height,
                size.pixelWidthHeightRatio, size.unappliedRotationDegrees);
        unappliedRotation = ((size.unappliedRotationDegrees % 360) + 360) % 360;
        updateVideoLayout();
        if (size.width > 0 && size.height > 0) {
            // Keep the existing listener's raw width/height contract unchanged.
            ui.post(() -> listener.onVideoSize(size.width, size.height));
        }
    }

    @Override
    public void onCues(CueGroup cueGroup) {
        if (!subtitleEnabled) return;
        List<Cue> cues = cueGroup.cues;
        sb.setLength(0);
        for (Cue c : cues) {
            if (c.text != null) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(c.text);
            }
        }
        final String t = sb.toString();
        ui.post(() -> listener.onSubtitleText(t));
    }

    /** Real network bytes on the SAME HTTP factory used for all media requests. */
    static final class ByteRate implements TransferListener {
        final ByteWindow window = new ByteWindow();
        private volatile boolean closed;
        @Override public void onTransferInitializing(DataSource source, DataSpec spec, boolean network) {}
        @Override public void onTransferStart(DataSource source, DataSpec spec, boolean network) {}
        @Override public void onTransferEnd(DataSource source, DataSpec spec, boolean network) {}
        @Override public void onBytesTransferred(DataSource source, DataSpec spec,
                                                 boolean network, int bytes) {
            if (network && !closed && bytes > 0) window.add(SystemClock.elapsedRealtime(), bytes);
        }
        long rate(long now) { return closed ? 0 : window.rate(now); }
        void close() { closed = true; window.clear(); }
    }

    /** One-second sliding sample (20 x 50ms), no timers, shared safely by loader/UI threads. */
    static final class ByteWindow {
        private final long[] stamps = new long[20];
        private final AtomicLong[] bytes = new AtomicLong[20];
        ByteWindow() {
            for (int i = 0; i < bytes.length; i++) bytes[i] = new AtomicLong();
            clear();
        }
        synchronized void add(long now, long count) {
            if (now < 0 || count <= 0) return;
            long stamp = now / 50;
            int slot = (int) (stamp % bytes.length);
            if (stamps[slot] != stamp) {
                stamps[slot] = stamp;
                bytes[slot].set(0);
            }
            bytes[slot].addAndGet(count);
        }
        synchronized long rate(long now) {
            long current = now / 50, total = 0;
            for (int i = 0; i < bytes.length; i++) {
                long age = current - stamps[i];
                if (stamps[i] >= 0 && age >= 0 && age < bytes.length) {
                    long count = bytes[i].get();
                    total = count > Long.MAX_VALUE - total ? Long.MAX_VALUE : total + count;
                }
            }
            return total; // Window is one second, so bytes == bytes/second.
        }
        synchronized void clear() {
            for (int i = 0; i < bytes.length; i++) {
                stamps[i] = -1;
                bytes[i].set(0);
            }
        }
    }

    /** Small helper so we do not need media3-ui just for a version string. */
    static final class Util3 {
        static String version() {
            try {
                return androidx.media3.common.MediaLibraryInfo.VERSION;
            } catch (Throwable t) {
                return "";
            }
        }
    }
}


/**
 * RenderersFactory that appends the FFmpeg extension audio renderer.
 *
 * MediaCodec has no AC-3 / E-AC-3 / TrueHD decoder on most phones, so switching to one of
 * those tracks used to throw and force a kernel swap to mpv. With the extension renderer
 * in the chain ExoPlayer can software-decode them in place, keeping the session, the
 * position and the surface.
 *
 * Renderer order matters: the extension is appended AFTER the default MediaCodec renderer,
 * so hardware still wins whenever it can actually decode. ExtensionRendererMode.ON means
 * "use it when MediaCodec has no decoder", never as a first choice.
 *
 * Construction is guarded: if the native library is missing the factory silently keeps
 * working with MediaCodec only, instead of taking the whole player down.
 */
class FfmpegRenderersFactory extends DefaultRenderersFactory {

    FfmpegRenderersFactory(Context context) {
        super(context);
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON);
    }

    @Override
    protected void buildAudioRenderers(Context context, int extensionRendererMode,
                                       MediaCodecSelector mediaCodecSelector,
                                       boolean enableDecoderFallback,
                                       AudioSink audioSink,
                                       Handler eventHandler,
                                       AudioRendererEventListener eventListener,
                                       java.util.ArrayList<Renderer> out) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector,
                enableDecoderFallback, audioSink, eventHandler, eventListener, out);
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return;
        int index = out.size();
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) index--;
        try {
            out.add(index, new androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer(
                    eventHandler, eventListener, audioSink));
            android.util.Log.i("ExoRenderers", "FfmpegAudioRenderer attached");
        } catch (Throwable t) {
            // Missing/incompatible libffmpegJNI: stay on MediaCodec rather than crash.
            android.util.Log.w("ExoRenderers", "FfmpegAudioRenderer unavailable: " + t);
        }
    }
}
