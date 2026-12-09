package com.yamada.embypocket;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.media.ImageReader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import org.json.JSONObject;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Regular muted playback, with a real offscreen decoder and acknowledged reports.
 * Two decoder attempts: video-only first (cheap), then audio-only when the device's
 * video decoder rejects this stream (ERROR_CODE_DECODING_FAILED / unsupported). */
final class KeepAlivePlayback {
    interface Callback {
        void finished(boolean success,String status);
        /** Live real-played milliseconds, so the UI can show progress instead of a static line. */
        default void progress(long playedMs,long requiredMs){}
        /** Current position within this item, used to resume a series across keep-alive runs. */
        default void episodeProgress(long positionMs){}
        /** The player reached this item's natural end. */
        default void itemEnded(){}
        /** Human-readable reason when playback is not advancing. */
        default void status(String detail){}
    }
    private static final ExecutorService RESOLVE=Executors.newSingleThreadExecutor();
    private static final ExecutorService REPORT=Executors.newSingleThreadExecutor();

    static Runnable start(Context context,Server server,String item,long duration,Callback callback){
        return start(context,server,item,duration,0,callback);
    }
    /** @param resumeMs already-credited playback, so a job restart does not begin at zero. */
    static Runnable start(Context context,Server server,String item,long duration,long resumeMs,Callback callback){
        long resume=Math.max(0,Math.min(resumeMs,duration));
        return start(context,server,item,duration,resume,resume,false,callback);
    }
    /**
     * Starts one item in a series. Playback time is credited to the whole keep-alive run while
     * resumePositionMs remains local to this episode. Natural episode ends are successful segments
     * so the caller can advance to the next episode.
     */
    static Runnable start(Context context,Server server,String item,long duration,long resumePositionMs,
                          long alreadyPlayedMs,boolean naturalEndCompletes,Callback callback){
        Run r=new Run(context.getApplicationContext(),server,item,duration,resumePositionMs,
                alreadyPlayedMs,naturalEndCompletes,callback);
        r.load();
        return ()->r.finish(false,"后台任务已停止");
    }

    /** Human-readable meaning for the code the user sees in the status line. */
    static String explain(int code){
        switch(code){
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:return "解码器启动失败";
            case PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED:return "找不到可用解码器";
            case PlaybackException.ERROR_CODE_DECODING_FAILED:return "解码失败（画面无法解码）";
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:return "视频规格超出设备解码能力";
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:return "设备不支持该视频格式";
            case PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED:return "解码器被系统回收";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:return "连不上服务器";
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:return "网络超时";
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:return "服务器返回错误状态";
            case PlaybackException.ERROR_CODE_IO_NO_PERMISSION:return "没有访问权限（登录可能已失效）";
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:return "容器格式不支持";
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED:return "流清单不支持";
            default:return "播放错误";
        }
    }

    private static final class Run implements Player.Listener,Runnable {
        final Handler ui=new Handler(Looper.getMainLooper());
        final Context context;final Server server;final String item;final long duration;final Callback callback;
        final boolean naturalEndCompletes;
        final long startedAt=SystemClock.elapsedRealtime();
        Playback.Target target;ExoPlayer player;ImageReader sink;
        long lastProgress=startedAt,position,lastSample,played,lastSent;
        final long resumeAt,resumePlayed;
        boolean ended,started,frame,wasMoving,playEnded;
        int attempt;String lastError="";
        volatile boolean reportsOk=true;

        Run(Context context,Server server,String item,long duration,long resumePositionMs,
            long alreadyPlayedMs,boolean naturalEndCompletes,Callback callback){
            this.context=context;this.server=server;this.item=item;this.duration=duration;this.callback=callback;
            this.naturalEndCompletes=naturalEndCompletes;
            this.resumeAt=Math.max(0,resumePositionMs);
            this.resumePlayed=Math.max(0,Math.min(alreadyPlayedMs,duration));
            this.played=this.resumePlayed;
            this.position=this.resumeAt;
        }
        void load(){
            ui.postDelayed(this,1000);
            RESOLVE.execute(()->{
                Playback.Target t=null;
                try{t=Playback.resolve(server,item,"");}catch(RuntimeException ignored){}
                final Playback.Target result=t;
                ui.post(()->prepare(result));
            });
        }
        void prepare(Playback.Target t){
            if(ended)return;
            if(t==null||t.url==null||t.url.isEmpty()){finish(false,"影片地址解析失败");return;}
            if(!naturalEndCompletes&&attempt==0&&t.runtimeTicks>0&&t.runtimeTicks/10_000L<duration){
                finish(false,"影片总时长小于设定的播放时长");return;
            }
            target=t;
            releasePlayer();
            boolean video=attempt==0;
            try{
                DefaultHttpDataSource.Factory data=new DefaultHttpDataSource.Factory()
                        .setDefaultRequestProperties(EmbyApi.headers(server,false))
                        .setConnectTimeoutMs(12000).setReadTimeoutMs(20000);
                // Same decode policy as the foreground player: allow the FFmpeg extension and
                // let ExoPlayer fall back to the next decoder instead of failing outright.
                DefaultRenderersFactory renderers=new DefaultRenderersFactory(context)
                        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                        .setEnableDecoderFallback(true);
                player=new ExoPlayer.Builder(context,renderers)
                        .setMediaSourceFactory(new DefaultMediaSourceFactory(data))
                        .build();
                player.setAudioAttributes(AudioAttributes.DEFAULT,false); // never takes audio focus
                player.setVolume(0);
                player.setWakeMode(C.WAKE_MODE_LOCAL);
                player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO,!video)
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO,video?false:true)
                        .setMaxVideoSize(1280,720)
                        .build());
                if(video){
                    sink=ImageReader.newInstance(1280,720,ImageFormat.PRIVATE,3,
                            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE|HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
                    sink.setOnImageAvailableListener(reader->{
                        try(android.media.Image image=reader.acquireLatestImage()){if(image!=null)frame=true;}
                        catch(IllegalStateException ignored){}
                    },ui);
                    player.setVideoSurface(sink.getSurface());
                }
                MediaItem.Builder media=new MediaItem.Builder().setUri(t.url);
                String lower=t.url.toLowerCase(Locale.ROOT);
                if(lower.contains(".m3u8"))media.setMimeType(MimeTypes.APPLICATION_M3U8);
                else if(lower.contains(".mpd"))media.setMimeType(MimeTypes.APPLICATION_MPD);
                player.addListener(this);
                player.setMediaItem(media.build());
                player.prepare();
                if(resumeAt>0)player.seekTo(resumeAt);
                player.play();
            }catch(RuntimeException error){
                if(video)retryAudioOnly("后台视频解码启动失败");
                else finish(false,"后台播放器启动失败");
            }
        }
        private String stallDetail="";
        private void stalled(int state,long position,long buffered){
            String text=state==Player.STATE_BUFFERING?"缓冲中":state==Player.STATE_IDLE?"播放器空闲"
                    :state==Player.STATE_READY?"已就绪但未推进":"状态 "+state;
            stallDetail=text+" · 位置 "+position/1000+" 秒 · 已缓冲 "+buffered/1000+" 秒";
            android.util.Log.i("EP_KEEP","stall state="+state+" pos="+position+" buf="+buffered
                    +" playing="+(player!=null&&player.isPlaying())+" frame="+frame);
        }
        private String stallReason(){
            return stallDetail.isEmpty()?"视频未持续推进，稍后重试":"未能推进（"+stallDetail+"）";
        }
        private void releasePlayer(){
            ExoPlayer old=player;player=null;
            if(old!=null){try{old.removeListener(this);old.release();}catch(RuntimeException ignored){}}
            if(sink!=null){sink.close();sink=null;}
        }
        /** Device decoders reject plenty of 4K/HEVC streams; audio still pulls and advances. */
        private void retryAudioOnly(String why){
            if(ended)return;
            lastError=why;
            ui.removeCallbacks(this);
            if(attempt>=1){finish(false,why+"（已尝试视频与音频解码）");return;}
            attempt=1;frame=false;started=false;wasMoving=false;playEnded=false;
            position=resumeAt;lastSample=0;played=resumePlayed;lastSent=0;lastProgress=SystemClock.elapsedRealtime();
            ui.post(()->prepare(target));
        }
        @Override public void onRenderedFirstFrame(){frame=true;}
        @Override public void onPlayerError(PlaybackException error){
            String detail=explain(error.errorCode)+"（"+error.errorCode+"）";
            if(attempt==0)retryAudioOnly(detail);
            else finish(false,detail);
        }
        @Override public void onPlaybackStateChanged(int state){if(state==Player.STATE_ENDED){playEnded=true;run();}}
        @Override public void run(){
            ui.removeCallbacks(this);if(ended)return;
            long now=SystemClock.elapsedRealtime();
            if(!reportsOk){finish(false,"服务器未接受播放回传");return;}
            if(player!=null){
                long next=Math.max(0,player.getCurrentPosition());
                // Progress must be measured from the position actually advancing. The first-frame
                // flag is only used to start reporting; a device that decodes without handing us a
                // frame (or an audio-only fallback) still advances the clock.
                boolean advanced=lastSample>0&&next>position;
                boolean moving=player.isPlaying()&&(advanced||frame||attempt>0);
                boolean countedProgress=false;
                if((moving||playEnded)&&lastSample>0&&advanced){
                    long delta=next-position,elapsed=now-lastSample;
                    if(elapsed>0&&delta<=elapsed+1500){played+=Math.min(delta,elapsed);lastProgress=now;countedProgress=true;}
                }
                position=next;lastSample=now;wasMoving=moving;
                if(moving||playEnded)try{callback.episodeProgress(position);}catch(RuntimeException ignored){}
                if(moving||playEnded)try{callback.progress(played,duration);}catch(RuntimeException ignored){}
                if(playEnded&&naturalEndCompletes)try{callback.itemEnded();}catch(RuntimeException ignored){}
                if(!moving&&!playEnded)stalled(player.getPlaybackState(),next,player.getBufferedPosition());
                if(!moving&&!playEnded)try{callback.status(stallDetail);}catch(RuntimeException ignored){}
                boolean playbackObserved=moving||(playEnded&&countedProgress);
                if(playbackObserved&&!started){
                    started=true;lastProgress=now;lastSent=now;
                    send("",position,false,false);
                }
                if(started&&played>=duration){finish(true,"");return;}
                if(playEnded){finish(naturalEndCompletes,"影片结束，实际播放时长不足");return;}
                if(started&&moving&&now-lastSent>=15_000){lastSent=now;send("/Progress",position,false,false);}
            }
            if(now-lastProgress>90_000||now-startedAt>duration+240_000){
                String why=lastError.isEmpty()?stallReason():lastError;
                finish(false,why);return;
            }
            ui.postDelayed(this,1000);
        }
        void send(String suffix,long at,boolean failed,boolean terminalSuccess){
            final Playback.Target t=target;
            REPORT.execute(()->{
                boolean ok=false;
                try {
                    JSONObject b=new JSONObject().put("ItemId",item).put("PositionTicks",PlaybackReport.ticks(at));
                    if(!t.mediaSourceId.isEmpty())b.put("MediaSourceId",t.mediaSourceId);
                    if(!t.playSessionId.isEmpty())b.put("PlaySessionId",t.playSessionId);
                    if(!t.liveStreamId.isEmpty())b.put("LiveStreamId",t.liveStreamId);
                    if(suffix.equals("/Stopped"))b.put("Failed",failed);
                    else{
                        b.put("IsPaused",false).put("IsMuted",true).put("CanSeek",true)
                                .put("PlayMethod",t.playMethod);
                        if(t.runtimeTicks>0)b.put("RunTimeTicks",t.runtimeTicks);
                        if(!suffix.isEmpty())b.put("EventName","TimeUpdate");
                    }
                    ok=EmbyApi.raw(server,"POST","Sessions/Playing"+suffix,null,b.toString(),8).optBoolean("ok");
                }catch(Exception ignored){}
                reportsOk&=ok;
                if(ok&&!suffix.equals("/Stopped"))ServerStamp.confirmPlayback(server.id);
                if(terminalSuccess){
                    boolean result=reportsOk;
                    ui.post(()->callback.finished(result,result?"":"服务器未接受完整的播放回传"));
                }
            });
        }
        void finish(boolean complete,String detail){
            if(ended)return;ended=true;ui.removeCallbacks(this);
            releasePlayer();
            if(started){
                if(complete)send("/Progress",position,false,false);
                send("/Stopped",position,!complete,complete);
            }
            if(!complete||!started)callback.finished(false,detail);
        }
    }
}
