package com.yamada.embypocket;

import android.app.Activity;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import java.util.Calendar;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One persisted Android job per opted-in account, one background decoder per process.
 * Settings take effect immediately: an overdue schedule starts in-process instead of
 * waiting for JobScheduler, and "run now" always plays once more. */
public final class KeepAliveJobs extends JobService {
    static final long DAY=86_400_000L, RETRY=3_600_000L, YIELD=900_000L,
            MONTHLY_INTERVAL=3_600_000L, MONTH_END_BUFFER=900_000L;
    private static final String PREFS="server_watch_schedule";
    private static final int FIRST_JOB=19000;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService SERIES_WORK=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"keep-alive-series");t.setDaemon(true);return t;
    });
    private static final Set<Activity> PLAYERS=Collections.newSetFromMap(new IdentityHashMap<>());
    private static Run active;
    private Run mine;

    static final class Config {
        boolean enabled,wifiOnly=true,seriesMode,monthlyMode;
        int days=30,leadDays=2,minutes=10;
        int monthlyGoalMinutes=360;
        boolean customCycle=false;
        String itemId="",itemName="",status="";
        long lastSuccess,nextDue,monthlyCreditedMs;
        int jobId,revision;
    }
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(PREFS,MODE_PRIVATE);}
    private static String prefix(Server s){
        String realm=clean(s.serverId);if(realm.isEmpty())realm=clean(s.url)+"|"+clean(s.path);
        return "cfg."+Util.md5(clean(s.id)+"|"+realm+"|"+clean(s.userId))+".";
    }
    private static String clean(String value){return value==null?"":value;}
    private static int range(int value,int min,int max){return Math.max(min,Math.min(max,value));}
    static Config config(Context c,Server s){
        SharedPreferences p=prefs(c);String k=prefix(s);Config a=new Config();
        a.enabled=p.getBoolean(k+"enabled",false);a.wifiOnly=p.getBoolean(k+"unmetered",true);
        a.days=p.getInt(k+"days",30);a.leadDays=p.getInt(k+"lead",2);a.minutes=p.getInt(k+"minutes",10);
        a.customCycle=p.getBoolean(k+"custom",false);
        a.seriesMode=p.getBoolean(k+"series",false);
        a.monthlyMode=p.getBoolean(k+"monthly",false);
        a.monthlyGoalMinutes=range(p.getInt(k+"monthlyGoal",360),1,44640);
        a.itemId=p.getString(k+"item","");a.itemName=p.getString(k+"title","");a.status=p.getString(k+"status","");
        a.lastSuccess=p.getLong(k+"last",0);a.nextDue=p.getLong(k+"due",0);
        a.monthlyCreditedMs=monthlyCredit(c,s);
        a.jobId=p.getInt(k+"job",0);a.revision=p.getInt(k+"rev",0);
        long stamped=ServerStamp.lastConfirmed(s);
        if(!a.monthlyMode&&stamped>a.lastSuccess){
            // A confirmed report from any path (foreground or background) restarts the cycle.
            a.lastSuccess=stamped;
            a.nextDue=next(stamped,a.days,a.leadDays);
        }
        if(a.monthlyMode){
            long goal=a.monthlyGoalMinutes*60_000L;
            if(a.monthlyCreditedMs>=goal)a.nextDue=nextMonthStart(System.currentTimeMillis());
            else if(a.nextDue<=0)a.nextDue=System.currentTimeMillis();
        }
        if(active!=null&&active.key.equals(k))
            a.status="正在后台播放并回传 · 已 "+elapsed(SystemClock.elapsedRealtime()-active.startedAt);
        return a;
    }
    private static String elapsed(long ms){
        long s=Math.max(0,ms)/1000;
        return s<60? s+" 秒" : s<3600? (s/60)+" 分 "+(s%60)+" 秒" : (s/3600)+" 小时 "+((s%3600)/60)+" 分";
    }
    private static JobScheduler scheduler(Context c){return c.getSystemService(JobScheduler.class);}
    static long next(long since,int days,int lead){return since+Math.max(1,days-lead)*DAY;}
    static int currentMonthKey(long millis){
        Calendar calendar=Calendar.getInstance();calendar.setTimeInMillis(millis);
        return calendar.get(Calendar.YEAR)*100+calendar.get(Calendar.MONTH)+1;
    }
    private static long nextMonthStart(long millis){
        Calendar calendar=Calendar.getInstance();calendar.setTimeInMillis(millis);
        calendar.set(Calendar.DAY_OF_MONTH,1);calendar.set(Calendar.HOUR_OF_DAY,0);
        calendar.set(Calendar.MINUTE,0);calendar.set(Calendar.SECOND,0);calendar.set(Calendar.MILLISECOND,0);
        calendar.add(Calendar.MONTH,1);return calendar.getTimeInMillis();
    }
    private static long monthlyWindow(long now){return Math.max(0,nextMonthStart(now)-now-MONTH_END_BUFFER);}
    private static String monthlyBucketKey(Server s){return prefix(s)+"month";}
    private static String monthlyCreditKey(Server s){return prefix(s)+"monthMs";}
    private static synchronized long monthlyCredit(Context c,Server s){
        if(c==null||s==null)return 0;
        SharedPreferences p=prefs(c);String bucketKey=monthlyBucketKey(s);
        int month=currentMonthKey(System.currentTimeMillis());
        if(p.getInt(bucketKey,0)!=month){
            p.edit().putInt(bucketKey,month).putLong(monthlyCreditKey(s),0).apply();
            return 0;
        }
        return Math.max(0,p.getLong(monthlyCreditKey(s),0));
    }
    private static synchronized void addMonthlyCredit(Context c,Server s,long elapsedMs){
        if(c==null||s==null||elapsedMs<=0)return;
        long old=monthlyCredit(c,s);
        long total=old>Long.MAX_VALUE-elapsedMs?Long.MAX_VALUE:old+elapsedMs;
        prefs(c).edit().putLong(monthlyCreditKey(s),total).apply();
    }
    private static synchronized void creditMonthlyRun(Context c,Server s,long elapsedMs){
        if(c==null||s==null)return;
        long old=monthlyCredit(c,s);
        long total=elapsedMs<=0?old:old>Long.MAX_VALUE-elapsedMs?Long.MAX_VALUE:old+elapsedMs;
        prefs(c).edit().putLong(monthlyCreditKey(s),total).remove(playedKey(s))
                .remove(playedKey(s)+"at").apply();
    }
    static long[] monthlyProgress(Context c,Server s){
        Config a=config(c,s);long goal=Math.max(1,a.monthlyGoalMinutes)*60_000L;
        long current=a.monthlyCreditedMs;Run r=active;
        if(r!=null&&r.key.equals(prefix(s))&&r.config.monthlyMode)current+=Math.max(0,r.playedMs);
        else if(a.monthlyMode)current+=resumeCredit(s,true);
        return new long[]{Math.min(current,goal),goal,1};
    }

    /** Persist, reschedule, and start right away when the new plan is already due. */
    static void save(Context c,Server s,Config a){ save(c,s,a,true); }
    /** @param startIfDue when false the caller is about to trigger a run itself. */
    static void save(Context c,Server s,Config a,boolean startIfDue){
        Config old=config(c,s);String k=prefix(s);SharedPreferences p=prefs(c);
        a.days=range(a.days,1,365);a.leadDays=range(a.leadDays,0,a.days-1);a.minutes=range(a.minutes,1,120);
        a.monthlyGoalMinutes=range(a.monthlyGoalMinutes,1,44640);
        a.itemId=clean(a.itemId).trim();a.itemName=clean(a.itemName);
        a.enabled=a.enabled&&!a.itemId.isEmpty()&&s.signedIn();
        boolean targetChanged=old.seriesMode!=a.seriesMode||!old.itemId.equals(a.itemId);
        boolean ruleChanged=old.monthlyMode!=a.monthlyMode||old.monthlyGoalMinutes!=a.monthlyGoalMinutes;
        a.jobId=old.jobId;a.revision=old.revision+1;a.lastSuccess=old.lastSuccess;
        a.monthlyCreditedMs=monthlyCredit(c,s);
        if(a.monthlyMode){
            a.nextDue=a.enabled?(a.monthlyCreditedMs>=a.monthlyGoalMinutes*60_000L
                    ?nextMonthStart(System.currentTimeMillis()):System.currentTimeMillis()):0;
        }else a.nextDue=a.enabled?(old.lastSuccess>0?next(old.lastSuccess,a.days,a.leadDays):System.currentTimeMillis()):0;
        boolean due=a.enabled&&a.nextDue<=System.currentTimeMillis();
        a.status=!a.enabled?"已关闭":a.monthlyMode&&a.monthlyCreditedMs>=a.monthlyGoalMinutes*60_000L
                ?"本月目标已完成":due?"即将开始":"等待系统调度";
        SharedPreferences.Editor e=p.edit();
        if(a.enabled&&a.jobId<FIRST_JOB){a.jobId=p.getInt("nextJob",FIRST_JOB);e.putInt("nextJob",a.jobId+1);}
        e.putBoolean(k+"enabled",a.enabled).putBoolean(k+"unmetered",a.wifiOnly)
         .putInt(k+"days",a.days).putInt(k+"lead",a.leadDays).putInt(k+"minutes",a.minutes)
         .putBoolean(k+"custom",a.customCycle)
         .putBoolean(k+"series",a.seriesMode)
         .putBoolean(k+"monthly",a.monthlyMode).putInt(k+"monthlyGoal",a.monthlyGoalMinutes)
         .putInt(k+"job",a.jobId).putInt(k+"rev",a.revision)
         .putString(k+"item",a.itemId).putString(k+"title",a.itemName)
         .putString(k+"status",a.status).putLong(k+"due",a.nextDue).apply();
        if((targetChanged||ruleChanged)&&active!=null&&prefix(s).equals(active.key))
            stopRun(active,active.key,false,0);
        if(targetChanged){
            clearCredit(s);clearSeriesCursor(c,s);
        }else if(old.monthlyMode!=a.monthlyMode)clearCredit(s);
        cancelScheduled(c,a.jobId);
        if(!a.enabled)return;
        if(due&&startIfDue&&(active==null||!prefix(s).equals(active.key)))start(c,s,false);
        else schedule(c,s,a,a.nextDue);
    }

    /** Runs one playback immediately, ignoring cycle position and previous success. */
    static boolean runNow(Context c,Server s){
        Config a=config(c,s);
        if(!s.signedIn()||a.itemId.isEmpty())return false;
        if(a.monthlyMode&&a.monthlyCreditedMs>=a.monthlyGoalMinutes*60_000L){
            a.nextDue=nextMonthStart(System.currentTimeMillis());
            a.status="本月目标已完成";
            schedule(c,s,a,a.nextDue);
            return false;
        }
        if(a.monthlyMode&&monthlyWindow(System.currentTimeMillis())<60_000L){
            a.nextDue=nextMonthStart(System.currentTimeMillis());
            schedule(c,s,a,a.nextDue);
            return false;
        }
        if(!a.monthlyMode)clearCredit(s);
        a.revision++;a.status="即将开始";
        prefs(c).edit().putInt(prefix(s)+"rev",a.revision)
                .putString(prefix(s)+"status",a.status).apply();
        cancelScheduled(c,a.jobId);
        return start(c,s,true);
    }

    /** Manual abort: stop the running playback without touching the schedule. */
    static boolean stop(Context c,Server s){
        String k=prefix(s);
        Run r=active;
        boolean running=r!=null&&k.equals(r.key);
        if(running)stopRun(r,k,false,0);
        Config a=config(c,s);
        prefs(c).edit().putString(k+"status",running?"已手动中断":"当前没有在运行")
                .putInt(k+"rev",a.revision+1).apply();
        if(running&&a.enabled){
            // Re-read so the queued job carries the incremented revision, not the stale one.
            Config fresh=config(c,s);
            long due=fresh.monthlyMode?System.currentTimeMillis()+RETRY
                    :fresh.nextDue>0?fresh.nextDue:System.currentTimeMillis()+RETRY;
            schedule(c,s,fresh,due);
        }
        return running;
    }
    static boolean running(Server s){return active!=null&&prefix(s).equals(active.key);}

    static void removed(Context c,Server s){
        String k=prefix(s);Config a=config(c,s);
        prefs(c).edit().putBoolean(k+"enabled",false).putInt(k+"rev",a.revision+1)
                .putLong(k+"due",0).putString(k+"status","已关闭").apply();
        stopRun(active,k,false,0);
        if(active!=null&&k.equals(active.key))active=null;
        cancelScheduled(c,a.jobId);
    }
    private static void cancelScheduled(Context c,int id){
        JobScheduler j=scheduler(c);if(j!=null&&id>=FIRST_JOB)j.cancel(id);
    }
    private static boolean schedule(Context c,Server s,Config a,long due){
        String k=prefix(s);JobScheduler j=scheduler(c);
        try {
            PersistableBundle x=new PersistableBundle();
            x.putString("server",s.id);x.putString("key",k);x.putInt("revision",a.revision);
            JobInfo info=new JobInfo.Builder(a.jobId,new ComponentName(c,KeepAliveJobs.class))
                .setPersisted(true).setExtras(x).setMinimumLatency(Math.max(0,due-System.currentTimeMillis()))
                .setRequiredNetworkType(a.wifiOnly?JobInfo.NETWORK_TYPE_UNMETERED:JobInfo.NETWORK_TYPE_ANY)
                .setRequiresBatteryNotLow(true).setBackoffCriteria(YIELD,JobInfo.BACKOFF_POLICY_LINEAR).build();
            if(j!=null&&j.schedule(info)==JobScheduler.RESULT_SUCCESS){
                prefs(c).edit().putLong(k+"due",due).apply();return true;
            }
        }catch(RuntimeException ignored){}
        prefs(c).edit().putString(k+"status","系统暂未接受调度，打开应用可重排").apply();
        return false;
    }

    private static long restoredAt;
    static void restore(Context c){
        long now=System.currentTimeMillis();
        if(now-restoredAt<60_000L)return;
        restoredAt=now;
        JobScheduler j=scheduler(c);Store store=PocketApp.store();if(j==null||store==null)return;
        for(JobInfo info:j.getAllPendingJobs()){
            if(!KeepAliveJobs.class.getName().equals(info.getService().getClassName()))continue;
            String id=info.getExtras().getString("server","");Server s=store.server(id);
            if(s==null||!prefix(s).equals(info.getExtras().getString("key","")))j.cancel(info.getId());
        }
        for(Server s:store.servers()){
            // Vault servers still need keeping alive; only search/aggregation must skip them.
            Config a=config(c,s);
            if(!a.enabled||!s.signedIn()||a.jobId<FIRST_JOB)continue;
            if(active!=null&&prefix(s).equals(active.key))continue;
            if(a.nextDue>0&&a.nextDue<=now){start(c,s,false);continue;}
            if(j.getPendingJob(a.jobId)==null)schedule(c,s,a,a.nextDue>0?a.nextDue:now);
        }
    }

    private static String playedKey(Server s){return prefix(s)+"played";}
    private static String seriesItemKey(Server s){return prefix(s)+"series.item";}
    private static String seriesPositionKey(Server s){return prefix(s)+"series.position";}
    private static void clearSeriesCursor(Context c,Server s){
        if(c!=null)prefs(c).edit().remove(seriesItemKey(s)).remove(seriesPositionKey(s)).apply();
    }
    static List<JSONObject> seriesEpisodes(Server s,String seriesId){
        if(s==null||clean(seriesId).isEmpty())return null;
        final int pageSize=200;
        List<JSONObject> episodes=new ArrayList<>();
        for(int start=0;start<10000;start+=pageSize){
            JSONObject response;
            try{
                response=EmbyApi.items(s,seriesId,"Episode",pageSize,start,
                        "ParentIndexNumber,IndexNumber",null,
                        "Type,Name,IndexNumber,ParentIndexNumber,RunTimeTicks,IsMissing,SeriesId",
                        true,"Ascending");
            }catch(RuntimeException error){return null;}
            JSONObject data=response==null?null:response.optJSONObject("json");
            JSONArray rows=data==null?null:data.optJSONArray("Items");
            if(! (response!=null&&response.optBoolean("ok")) || rows==null)return null;
            for(int i=0;i<rows.length();i++){
                JSONObject item=rows.optJSONObject(i);
                if(item==null||item.optBoolean("IsMissing",false)
                        ||item.optInt("ParentIndexNumber",0)<=0||item.optInt("IndexNumber",0)<=0
                        ||clean(item.optString("Id","")).isEmpty())continue;
                episodes.add(item);
            }
            if(rows.length()<pageSize)break;
        }
        Collections.sort(episodes,Comparator
                .comparingInt((JSONObject item)->item.optInt("ParentIndexNumber",0))
                .thenComparingInt(item->item.optInt("IndexNumber",0))
                .thenComparing(item->clean(item.optString("Name","")),String.CASE_INSENSITIVE_ORDER)
                .thenComparing(item->clean(item.optString("Id",""))));
        return episodes;
    }
    /** Playback already credited this cycle; survives a job restart or a switch to another server. */
    private static long resumeCredit(Server s,boolean monthlyMode){
        Context c=PocketApp.ctx();
        if(c==null)return 0;
        SharedPreferences p=prefs(c);
        long saved=p.getLong(playedKey(s),0);
        if(saved<=0)return 0;
        if(monthlyMode&&p.getInt(playedKey(s)+"month",0)!=currentMonthKey(System.currentTimeMillis())){
            clearCredit(s);return 0;
        }
        long at=p.getLong(playedKey(s)+"at",0);
        // Cycle-based playback credit expires after 12 hours; monthly credit stays valid for its month.
        return !monthlyMode&&System.currentTimeMillis()-at>12*3_600_000L?0:saved;
    }
    private static void creditPlayed(Run r){
        Context c=PocketApp.ctx();
        if(c==null)return;
        SharedPreferences.Editor editor=prefs(c).edit().putLong(playedKey(r.server),r.playedMs)
                .putLong(playedKey(r.server)+"at",System.currentTimeMillis());
        if(r.config.monthlyMode)editor.putInt(playedKey(r.server)+"month",r.monthBucket);
        if(r.config.seriesMode&&!r.currentItemId.isEmpty())editor
                .putString(seriesItemKey(r.server),r.currentItemId)
                .putLong(seriesPositionKey(r.server),Math.max(0,r.episodePositionMs));
        editor.apply();
    }
    private static void clearCredit(Server s){
        Context c=PocketApp.ctx();
        if(c!=null)prefs(c).edit().remove(playedKey(s)).remove(playedKey(s)+"at")
                .remove(playedKey(s)+"month").apply();
    }
    /** {playedMs, requiredMs, approved} for the live progress UI. */
    static long[] progress(Context c,Server s){
        Run r=active;
        if(r!=null&&prefix(s).equals(r.key))return new long[]{r.playedMs,r.requiredMs,1};
        Config a=config(c,s);
        return new long[]{0,a.minutes*60_000L,0};
    }
    static String liveStatus(Server s){
        Run r=active;
        if(r==null||!prefix(s).equals(r.key))return "";
        if(!r.stall.isEmpty()&&r.playedMs<r.requiredMs)
            return "后台播放未推进 · "+r.stall+" · 已 "+fmt(r.playedMs);
        return "正在后台播放 · 已真实播放 "+fmt(r.playedMs)+" / "+fmt(r.requiredMs);
    }
    private static String fmt(long ms){
        long s=Math.max(0,ms)/1000;
        return s<60? s+" 秒" : (s/60)+" 分 "+(s%60)+" 秒";
    }

    static boolean inForegroundPlayback(){return !PLAYERS.isEmpty();}
    /** Real foreground viewing counts for the same cycle; a paused or backgrounded player does not. */
    static void foregroundViewing(Server s,long activeMs){
        if(s==null||activeMs<=0)return;
        Config a=config(PocketApp.ctx(),s);
        if(a.monthlyMode)return;
        if(!a.enabled||activeMs<a.minutes*60_000L)return;
        long now=System.currentTimeMillis();
        Server liveServer=PocketApp.store()==null?null:PocketApp.store().server(s.id);
        // Only count viewing whose reports were actually accepted by the server.
        if(liveServer==null||now-ServerStamp.lastConfirmed(liveServer)>5*60_000L)return;
        if(now-(a.lastSuccess>0?a.lastSuccess:a.nextDue-a.days*DAY)<DAY)return;
        String k=prefix(s);
        long when=next(now,a.days,a.leadDays);
        prefs(PocketApp.ctx()).edit().putLong(k+"last",now)
                .putString(k+"status","本周期已正常观看，跳过自动保号")
                .putLong(k+"due",when).putInt(k+"rev",a.revision+1).apply();
        Server live=PocketApp.store().server(s.id);
        if(live!=null)schedule(PocketApp.ctx(),live,a,when);
    }
    static boolean foregroundMonthlyViewing(Server s,long activeDeltaMs){
        Context c=PocketApp.ctx();
        if(c==null||s==null||activeDeltaMs<=0)return false;
        Config a=config(c,s);
        if(!a.enabled||!a.monthlyMode)return false;
        if(a.monthlyCreditedMs>=a.monthlyGoalMinutes*60_000L)return true;
        Run current=active;
        if(current!=null&&current.key.equals(prefix(s)))return false;
        Server liveServer=PocketApp.store()==null?null:PocketApp.store().server(s.id);
        long now=System.currentTimeMillis();
        if(liveServer==null||now-ServerStamp.lastConfirmed(liveServer)>5*60_000L)return false;
        long remaining=a.monthlyGoalMinutes*60_000L-a.monthlyCreditedMs;
        addMonthlyCredit(c,s,Math.min(activeDeltaMs,remaining));
        Config updated=config(c,s);
        long goal=updated.monthlyGoalMinutes*60_000L;
        boolean complete=updated.monthlyCreditedMs>=goal;
        long due=complete?nextMonthStart(now):now+MONTHLY_INTERVAL;
        updated.nextDue=due;updated.revision++;
        updated.status=complete?"本月观看目标已完成":"前台观看已计入本月累计";
        prefs(c).edit().putLong(prefix(s)+"due",due).putInt(prefix(s)+"rev",updated.revision)
                .putString(prefix(s)+"status",updated.status).apply();
        cancelScheduled(c,updated.jobId);
        if(updated.enabled)schedule(c,s,updated,due);
        return true;
    }
    private static int started;
    static boolean inForeground(){return started>0;}
    static void appStarted(){started++;}
    static void appStopped(){started=Math.max(0,started-1);}
    /** Foreground viewing runs alongside the muted background run; nothing yields. */
    static void playerStarted(Activity a){
        PLAYERS.add(a);
        Run r=active;
        if(r!=null&&r.config.monthlyMode)stopRun(r,r.key,true,YIELD);
    }
    static void playerStopped(Activity a){PLAYERS.remove(a);}

    // ------------------------------------------------------------------ run engine

    private static final class Run {
        final KeepAliveJobs service;final JobParameters params;
        final Server server;final Config config;final String key;final long startedAt=SystemClock.elapsedRealtime();
        Runnable cancel;
        volatile long playedMs,requiredMs,writtenAt;volatile String stall="";
        volatile long episodePositionMs;
        int monthBucket;
        String currentItemId="";
        List<String> episodeIds=Collections.emptyList();
        int episodeIndex;
        boolean itemEnded;
        Run(KeepAliveJobs service,JobParameters params,Server server,Config config){
            this.service=service;this.params=params;this.server=server;this.config=config;key=prefix(server);
            requiredMs=config.minutes*60_000L;
            long now=System.currentTimeMillis();
            if(config.monthlyMode){
                monthBucket=currentMonthKey(now);
                long monthlyRemaining=Math.max(0,config.monthlyGoalMinutes*60_000L-config.monthlyCreditedMs);
                long saved=resumeCredit(server,true);
                requiredMs=Math.max(Math.min(requiredMs,Math.min(monthlyRemaining,monthlyWindow(now))),
                        Math.min(saved,monthlyRemaining));
            }
            playedMs=Math.min(requiredMs,resumeCredit(server,config.monthlyMode));
            if(config.seriesMode){
                Context app=PocketApp.ctx();
                if(app!=null){
                    SharedPreferences p=prefs(app);
                    currentItemId=p.getString(seriesItemKey(server),"");
                    episodePositionMs=Math.max(0,p.getLong(seriesPositionKey(server),0));
                }
            }else currentItemId=config.itemId;
        }
    }

    /** Starts one playback for this server, replacing (and requeueing) any other run. */
    private static boolean start(Context c,Server s,boolean manual){
        Server live=PocketApp.store()==null?s:PocketApp.store().server(s.id);
        if(live==null)live=s;
        Config a=config(c,live);
        if(!live.signedIn()||a.itemId.isEmpty())return false;
        if(a.monthlyMode&&a.monthlyCreditedMs>=a.monthlyGoalMinutes*60_000L){
            schedule(c,live,a,nextMonthStart(System.currentTimeMillis()));
            return false;
        }
        if(a.monthlyMode&&monthlyWindow(System.currentTimeMillis())<60_000L){
            schedule(c,live,a,nextMonthStart(System.currentTimeMillis()));
            return false;
        }
        if(a.monthlyMode&&inForegroundPlayback()){
            schedule(c,live,a,System.currentTimeMillis()+YIELD);
            return false;
        }
        if(active!=null){
            if(active.key.equals(prefix(live))&&!manual)return true; // already running: keep its progress
            if(active.key.equals(prefix(live)))stopRun(active,active.key,false,0);
            else stopRun(active,active.key,true,RETRY);
        }
        Run r=new Run(null,null,live,a);
        active=r;
        prefs(c).edit().putString(r.key+"status","正在后台播放并回传").apply();
        begin(r,c);
        return true;
    }
    private static void begin(Run r,Context context){
        if(!r.config.seriesMode){
            r.currentItemId=r.config.itemId;
            startEpisode(r,context,r.currentItemId,0,false);
            return;
        }
        SERIES_WORK.execute(()->{
            List<JSONObject> rows=seriesEpisodes(r.server,r.config.itemId);
            if(rows==null||rows.isEmpty()){
                MAIN.post(()->finish(r,false,rows==null?"读取整部剧的剧集列表失败":"这部剧没有可播放的正片"));
                return;
            }
            List<String> ids=new ArrayList<>();
            for(JSONObject item:rows)ids.add(item.optString("Id",""));
            MAIN.post(()->{
                if(active!=r)return;
                r.episodeIds=ids;
                int index=ids.indexOf(r.currentItemId);
                if(index<0){index=0;r.episodePositionMs=0;}
                r.episodeIndex=index;
                r.currentItemId=ids.get(index);
                persistSeriesCursor(r);
                startEpisode(r,context,r.currentItemId,r.episodePositionMs,true);
            });
        });
    }
    private static void startEpisode(Run r,Context context,String itemId,long positionMs,boolean series){
        if(active!=r)return;
        r.currentItemId=itemId;
        r.episodePositionMs=series?Math.max(0,positionMs):r.playedMs;
        r.itemEnded=false;
        if(series)persistSeriesCursor(r);
        try{
            r.cancel=KeepAlivePlayback.start(context,r.server,itemId,r.requiredMs,
                    series?r.episodePositionMs:r.playedMs,r.playedMs,series,new KeepAlivePlayback.Callback(){
                        @Override public void finished(boolean ok,String detail){MAIN.post(()->{
                            if(active!=r)return;
                            if(series&&r.itemEnded)advanceSeriesCursor(r);
                            if(series&&ok&&r.playedMs<r.requiredMs){
                                startEpisode(r,context,r.currentItemId,0,true);
                            }else finish(r,ok,detail);
                        });}
                        @Override public void progress(long playedMs,long requiredMs){r.playedMs=playedMs;noteProgress(r);}
                        @Override public void episodeProgress(long positionMs){r.episodePositionMs=positionMs;}
                        @Override public void itemEnded(){r.itemEnded=true;}
                        @Override public void status(String detail){r.stall=detail;}
                    });
        }catch(RuntimeException error){MAIN.post(()->finish(r,false,"后台播放器启动失败"));}
    }
    private static void advanceSeriesCursor(Run r){
        if(r.episodeIds.isEmpty())return;
        r.episodeIndex=(r.episodeIndex+1)%r.episodeIds.size();
        r.currentItemId=r.episodeIds.get(r.episodeIndex);
        r.episodePositionMs=0;
        persistSeriesCursor(r);
    }
    private static void persistSeriesCursor(Run r){
        if(!r.config.seriesMode||r.currentItemId.isEmpty())return;
        Context c=PocketApp.ctx();if(c==null)return;
        prefs(c).edit().putString(seriesItemKey(r.server),r.currentItemId)
                .putLong(seriesPositionKey(r.server),Math.max(0,r.episodePositionMs)).apply();
    }
    /** Writes the live line into prefs so any screen can read progress without a callback. */
    private static void noteProgress(Run r){
        long now=SystemClock.elapsedRealtime();
        if(now-r.writtenAt<10_000L)return;
        r.writtenAt=now;
        creditPlayed(r);
        Context c=PocketApp.ctx();
        if(c==null)return;
        prefs(c).edit().putString(r.key+"status",
                "正在后台播放 · 已真实播放 "+fmt(r.playedMs)+" / "+fmt(r.requiredMs)).apply();
    }
    private static void stopRun(Run r,String key,boolean retry,long delay){
        if(r==null||key==null||!key.equals(r.key))return;
        if(active==r)active=null;
        if(r.cancel!=null)r.cancel.run();
        if(r.service!=null){r.service.mine=null;r.service.jobFinished(r.params,false);}
        // The cancel path runs finish(false,...) which is ignored once active != r; keep the credit
        // so the next attempt continues instead of restarting from zero.
        creditPlayed(r);
        if(retry)reschedule(r.server,r.config,delay,"另一台服务器正在保号，稍后重试");
    }
    private static void finish(Run r,boolean ok,String detail){
        if(active!=r)return;
        active=null;
        if(r.service!=null){r.service.mine=null;r.service.jobFinished(r.params,false);}
        Context c=PocketApp.ctx();
        if(c==null)return;
        Server live=PocketApp.store()==null?null:PocketApp.store().server(r.server.id);
        if(live==null||!r.key.equals(prefix(live)))return;
        Config a=config(c,live);
        if(!ok){
            // Keep the credit: the next attempt resumes instead of restarting at zero.
            creditPlayed(r);
            reschedule(live,a,RETRY,clean(detail).isEmpty()?"播放或回传未完成，稍后重试":detail);
            return;
        }
        persistSeriesCursor(r);
        if(a.monthlyMode){
            boolean crossedMonth=r.monthBucket!=currentMonthKey(System.currentTimeMillis());
            creditMonthlyRun(c,live,crossedMonth?0:r.playedMs);
            Config updated=config(c,live);
            long goal=updated.monthlyGoalMinutes*60_000L;
            boolean complete=updated.monthlyCreditedMs>=goal;
            long when=complete?nextMonthStart(System.currentTimeMillis()):System.currentTimeMillis()+MONTHLY_INTERVAL;
            updated.lastSuccess=System.currentTimeMillis();updated.nextDue=when;updated.revision++;
            updated.status=complete?"本月观看目标已完成":crossedMonth
                    ?"跨月播放已重新计时，等待本月补足":"本月累计已更新，等待下一次补足";
            prefs(c).edit().putLong(r.key+"last",updated.lastSuccess).putLong(r.key+"due",when)
                    .putInt(r.key+"rev",updated.revision).putString(r.key+"status",updated.status).apply();
            if(updated.enabled)schedule(c,live,updated,when);
            return;
        }
        clearCredit(live);
        a.lastSuccess=System.currentTimeMillis();
        long when=next(a.lastSuccess,a.days,a.leadDays);
        prefs(c).edit().putLong(r.key+"last",a.lastSuccess)
                .putString(r.key+"status","已真实播放并回传（续期以服务器为准）")
                .putLong(r.key+"due",when).apply();
        if(a.enabled){
            a.revision++;
            prefs(c).edit().putInt(r.key+"rev",a.revision).apply();
            schedule(c,live,a,when);
        }
    }
    private static void reschedule(Server s,Config a,long delay,String label){
        Context c=PocketApp.ctx();
        if(c==null||s==null)return;
        Server live=PocketApp.store()==null?null:PocketApp.store().server(s.id);
        if(live==null||!prefix(live).equals(prefix(s)))return;
        Config now=config(c,live);
        if(!now.enabled)return;
        prefs(c).edit().putString(prefix(s)+"status",label).apply();
        schedule(c,live,now,System.currentTimeMillis()+delay);
    }

    // ------------------------------------------------------------------ JobService

    @Override public boolean onStartJob(JobParameters params){
        Store store=PocketApp.store();
        Server s=store==null?null:store.server(params.getExtras().getString("server",""));
        if(s==null||!prefix(s).equals(params.getExtras().getString("key","")))return false;
        Config a=config(this,s);
        if(!a.enabled||a.jobId!=params.getJobId()||a.itemId.isEmpty())return false;
        if(a.monthlyMode&&a.monthlyCreditedMs>=a.monthlyGoalMinutes*60_000L){
            schedule(this,s,a,nextMonthStart(System.currentTimeMillis()));
            return false;
        }
        if(a.monthlyMode&&monthlyWindow(System.currentTimeMillis())<60_000L){
            schedule(this,s,a,nextMonthStart(System.currentTimeMillis()));
            return false;
        }
        if(a.monthlyMode&&inForegroundPlayback()){
            schedule(this,s,a,System.currentTimeMillis()+YIELD);
            return false;
        }
        if(a.revision!=params.getExtras().getInt("revision")){
            // Settings changed after this job was queued: run the current plan instead.
            schedule(this,s,a,a.nextDue>0?a.nextDue:System.currentTimeMillis());
            return false;
        }
        if(active!=null){
            schedule(this,s,a,System.currentTimeMillis()+YIELD);
            return false;
        }
        Run r=new Run(this,params,s,a);mine=r;active=r;
        prefs(this).edit().putString(r.key+"status","正在后台播放并回传").apply();
        begin(r,this);
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){
        Run r=mine;if(r==null||r.params!=params)return false;
        mine=null;if(active==r)active=null;if(r.cancel!=null)r.cancel.run();creditPlayed(r);
        prefs(this).edit().putString(r.key+"status","系统暂停了任务，等待重试").apply();return true;
    }
    @Override public void onDestroy(){
        Run r=mine;if(r!=null){mine=null;if(active==r)active=null;if(r.cancel!=null)r.cancel.run();creditPlayed(r);}
        super.onDestroy();
    }
}
