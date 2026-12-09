package com.yamada.embypocket;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** A data-transfer foreground service; it neither creates a player nor takes audio focus. */
public final class PlaybackDownloadService extends Service {
    private static final String CHANNEL="playback_downloads",ADD="add",ADD_BATCH="add_batch",RESUME="resume",PAUSE_ALL="pause_all",LOCATION="location";
    private static final int NOTIFICATION=4720;
    private final Handler main=new Handler(Looper.getMainLooper());
    private PlaybackDownloads downloads;
    private PowerManager.WakeLock wake;
    private boolean idleStop;
    private int latestStartId;
    private final Runnable update=this::refresh;
    private final Runnable observer=()->{main.removeCallbacks(update);main.postDelayed(update,300);};

    public static boolean enqueue(Context c,Server s,String item,String source,String name){
        return enqueue(c,s,item,source,name,null);
    }
    public static boolean enqueue(Context c,Server s,String item,String source,String name,org.json.JSONObject display){
        if(s==null||item==null||item.isEmpty())return false;
        return launch(c,new Intent(c,PlaybackDownloadService.class).setAction(ADD)
                .putExtra("server",s.id).putExtra("user",s.userId).putExtra("root",s.root())
                .putExtra("item",item).putExtra("source",source).putExtra("name",name)
                .putExtra("display",display==null?"":display.toString()));
    }
    static boolean enqueueBatch(Context c,Server server,java.util.List<PlaybackDownloads.Request> requests){
        if(server==null||requests==null||requests.isEmpty())return false;
        // Send a small reference through Binder even when a show contains thousands of episodes.
        java.io.File file=null;
        try{
            java.io.File directory=new java.io.File(c.getNoBackupFilesDir(),"playback-download-batches");
            if(!directory.isDirectory()&&!directory.mkdirs())return false;
            String id=java.util.UUID.randomUUID().toString();file=new java.io.File(directory,id+".json");
            org.json.JSONArray items=new org.json.JSONArray();for(PlaybackDownloads.Request request:requests)items.put(request.json());
            org.json.JSONObject batch=new org.json.JSONObject().put("server",server.id).put("user",server.userId).put("root",server.root()).put("items",items);
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(batch.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            if(launch(c,new Intent(c,PlaybackDownloadService.class).setAction(ADD_BATCH).putExtra("batch",id)))return true;
        }catch(Exception ignored){}
        if(file!=null)file.delete();return false;
    }
    public static boolean resume(Context c,String id){
        return launch(c,new Intent(c,PlaybackDownloadService.class).setAction(RESUME).putExtra("id",id));
    }
    static boolean changeLocation(Context c,String path,boolean move){
        return launch(c,new Intent(c,PlaybackDownloadService.class).setAction(LOCATION).putExtra("path",path).putExtra("move",move));
    }
    private static boolean launch(Context c,Intent i){
        try{if(Build.VERSION.SDK_INT>=26)c.startForegroundService(i);else c.startService(i);return true;}
        catch(RuntimeException failure){return false;}
    }
    @Override public void onCreate(){
        super.onCreate();downloads=PlaybackDownloads.get(this);downloads.observe(observer);
        NotificationManager manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(Build.VERSION.SDK_INT>=26){
            NotificationChannel channel=new NotificationChannel(CHANNEL,"影片下载",NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);manager.createNotificationChannel(channel);
        }
        Notification notification=notification("正在准备下载",true,null);
        if(Build.VERSION.SDK_INT>=29)startForeground(NOTIFICATION,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIFICATION,notification);
        PowerManager power=(PowerManager)getSystemService(POWER_SERVICE);
        if(power!=null){wake=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,getPackageName()+":downloads");wake.acquire();}
    }
    @Override public int onStartCommand(Intent i,int flags,int startId){
        latestStartId=startId;idleStop=false;
        if(i!=null&&ADD.equals(i.getAction())){
            Server live=PocketApp.store().server(i.getStringExtra("server"));
            if(live!=null&&live.userId.equals(i.getStringExtra("user"))){
                Server route=EmbyApi.playbackServer(live);route.url=i.getStringExtra("root");
                org.json.JSONObject display=null;
                try{display=new org.json.JSONObject(i.getStringExtra("display"));}catch(Exception ignored){}
                downloads.enqueue(route,i.getStringExtra("item"),i.getStringExtra("source"),i.getStringExtra("name"),display);
            }
        }else if(i!=null&&ADD_BATCH.equals(i.getAction())){
            String id=i.getStringExtra("batch");
            if(id!=null&&id.matches("[a-f0-9-]{36}")){
                java.io.File file=new java.io.File(new java.io.File(getNoBackupFilesDir(),"playback-download-batches"),id+".json");
                try{
                    org.json.JSONObject batch=new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8));
                    Server live=PocketApp.store().server(batch.optString("server"));
                    if(live!=null&&live.userId.equals(batch.optString("user"))){
                        Server route=EmbyApi.playbackServer(live);route.url=batch.optString("root");
                        java.util.List<PlaybackDownloads.Request> requests=new java.util.ArrayList<>();
                        org.json.JSONArray items=batch.getJSONArray("items");
                        for(int n=0;n<items.length();n++)requests.add(PlaybackDownloads.Request.parse(items.getJSONObject(n)));
                        downloads.enqueueBatch(route,requests);
                    }
                }catch(Exception ignored){}finally{file.delete();}
            }
        }else if(i!=null&&LOCATION.equals(i.getAction())){
            String path=i.getStringExtra("path");if(path!=null)downloads.changeLocation(new java.io.File(path),i.getBooleanExtra("move",false));
        }else if(i!=null&&RESUME.equals(i.getAction()))downloads.resume(i.getStringExtra("id"));
        else if(i!=null&&PAUSE_ALL.equals(i.getAction()))downloads.pauseAll();
        main.removeCallbacks(update);main.post(update);return START_NOT_STICKY;
    }
    private Notification notification(String status,boolean ongoing,PlaybackDownloads.Task t){
        Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CHANNEL):new Notification.Builder(this);
        PendingIntent content=PendingIntent.getActivity(this,0,new Intent(this,DownloadsActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(downloads.changingLocation()?"下载位置":t==null?"播放流下载":t.name)
                .setContentText(status).setContentIntent(content).setOnlyAlertOnce(true).setOngoing(ongoing)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if(ongoing&&!downloads.changingLocation()){
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,PlaybackDownloadService.class).setAction(PAUSE_ALL),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            b.addAction(android.R.drawable.ic_media_pause,"全部暂停",stop);
            b.setProgress(100,t==null||t.percent<0?0:(int)t.percent,t==null||t.percent<0);
        }else if(ongoing){
            long total=downloads.moveTotal();b.setProgress(100,total>0?(int)(downloads.movedBytes()*100/total):0,total<=0);
        }else b.setAutoCancel(true);
        return b.build();
    }
    private void refresh(){
        NotificationManager manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(downloads.hasWork()){
            PlaybackDownloads.Task t=downloads.active();
            manager.notify(NOTIFICATION,notification(downloads.changingLocation()?downloads.locationMessage():t==null?"等待下载":DownloadsActivity.progress(t),true,t));
        }else{
            String text="下载队列已停止";
            java.util.List<PlaybackDownloads.Task> list=downloads.list();
            if(!list.isEmpty())text=DownloadsActivity.stateLabel(list.get(0))+" · "+list.get(0).name;
            idleStop=true;stopForeground(STOP_FOREGROUND_REMOVE);
            manager.notify(NOTIFICATION,notification(text,false,null));stopSelfResult(latestStartId);
        }
    }
    @Override public void onDestroy(){
        downloads.forget(observer);if(!idleStop)downloads.pauseAll();main.removeCallbacksAndMessages(null);
        if(wake!=null&&wake.isHeld())wake.release();super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
