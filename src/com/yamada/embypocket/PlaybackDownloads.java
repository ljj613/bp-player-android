package com.yamada.embypocket;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.StreamKey;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSink;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceInputStream;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.cache.CacheDataSink;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheSpan;
import androidx.media3.datasource.cache.ContentMetadata;
import androidx.media3.datasource.cache.ContentMetadataMutations;
import androidx.media3.datasource.cache.NoOpCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.dash.manifest.AdaptationSet;
import androidx.media3.exoplayer.dash.manifest.DashManifest;
import androidx.media3.exoplayer.dash.manifest.DashManifestParser;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser;
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory;
import androidx.media3.exoplayer.offline.DownloadRequest;
import androidx.media3.exoplayer.offline.Downloader;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Complete offline transfers from PlaybackInfo resources. No player or decoder is constructed. */
public final class PlaybackDownloads {
    public static final String QUEUED="queued",RUNNING="running",PAUSED="paused",DONE="done",ERROR="error";
    private static final long FREE_RESERVE=64L*1024*1024;
    private static final long RANGE_BYTES=8L*1024*1024;
    private static PlaybackDownloads instance;
    private final Context context;
    private final DownloadStorage storage;
    private final AtomicFile index;
    private final List<Task> tasks=new ArrayList<>();
    private final CopyOnWriteArrayList<Runnable> observers=new CopyOnWriteArrayList<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"playback-download-queue"));
    private final ExecutorService transfers=Executors.newSingleThreadExecutor(r->new Thread(r,"playback-download-io"));
    private final ExecutorService metadata=Executors.newSingleThreadExecutor(r->new Thread(r,"download-library-metadata"));
    private final ExecutorService locations=Executors.newSingleThreadExecutor(r->new Thread(r,"download-location"));
    private final Set<String> metadataPending=new HashSet<>();
    private final Map<String,SimpleCache> caches=new LinkedHashMap<>();
    private final Set<String> resumeAfterMove=new HashSet<>();
    private volatile boolean changingLocation,movingContent;
    private volatile String locationMessage="";
    private volatile long movedBytes,moveTotal;
    private volatile int locationRevision;
    private int offlineReaders,offlinePlayers;
    private volatile Task active;
    private volatile Downloader downloader;
    private boolean scheduled;

    static final class Request {
        final String item,source,name;
        final JSONObject display;
        Request(String item,String source,String name,JSONObject display){
            this.item=item;this.source=source==null?"":source;this.name=name;this.display=display;
        }
        JSONObject json()throws Exception{
            return new JSONObject().put("item",item).put("source",source).put("name",name).put("display",display);
        }
        static Request parse(JSONObject json){
            return new Request(json.optString("item"),json.optString("source"),json.optString("name"),json.optJSONObject("display"));
        }
    }

    public static final class Task {
        public String id,serverId,userId,root,itemId,sourceId,name,resolvedSource="",uri="",mime="",etag="",modified="",error="";
        public String storageId=DownloadStorage.LEGACY;
        public volatile String state=QUEUED;
        public volatile long bytes,total=-1;
        public volatile float percent=-1;
        public long created=System.currentTimeMillis(),runtimeTicks;
        public List<StreamKey> keys=new ArrayList<>();
        public volatile JSONObject display=new JSONObject();
        private volatile int generation;
        public boolean adaptive(){return MimeTypes.APPLICATION_M3U8.equals(mime)||MimeTypes.APPLICATION_MPD.equals(mime);}
        JSONObject json()throws Exception{
            JSONObject o=new JSONObject().put("id",id).put("server",serverId).put("user",userId).put("root",root)
                    .put("item",itemId).put("source",sourceId).put("resolved_source",resolvedSource).put("name",name).put("uri",uri).put("mime",mime)
                    .put("etag",etag).put("modified",modified).put("error",error).put("state",state)
                    .put("bytes",bytes).put("total",total).put("percent",percent).put("created",created).put("runtime",runtimeTicks);
            JSONArray a=new JSONArray();for(StreamKey k:keys)a.put(new JSONArray().put(k.periodIndex).put(k.groupIndex).put(k.streamIndex));
            return o.put("keys",a).put("display",display).put("storage",storageId);
        }
        static Task parse(JSONObject o){
            Task t=new Task();t.id=o.optString("id");t.serverId=o.optString("server");t.userId=o.optString("user");
            t.root=o.optString("root");t.itemId=o.optString("item");t.sourceId=o.optString("source");t.name=o.optString("name");
            t.resolvedSource=o.optString("resolved_source");t.uri=o.optString("uri");t.mime=o.optString("mime");t.etag=o.optString("etag");t.modified=o.optString("modified");
            t.error=o.optString("error");t.state=o.optString("state",PAUSED);t.bytes=o.optLong("bytes");t.total=o.optLong("total",-1);
            t.percent=(float)o.optDouble("percent",-1);t.created=o.optLong("created");t.runtimeTicks=o.optLong("runtime");
            t.storageId=o.optString("storage",DownloadStorage.LEGACY);
            if(t.storageId.isEmpty())t.storageId=DownloadStorage.LEGACY;
            JSONObject display=o.optJSONObject("display");if(display!=null)t.display=display;
            if(RUNNING.equals(t.state)||QUEUED.equals(t.state))t.state=PAUSED;
            JSONArray a=o.optJSONArray("keys");if(a!=null)for(int i=0;i<a.length();i++){
                JSONArray k=a.optJSONArray(i);if(k!=null&&k.length()==3)t.keys.add(new StreamKey(k.optInt(0),k.optInt(1),k.optInt(2)));
            }return t;
        }
    }

    public static synchronized PlaybackDownloads get(Context c){
        if(instance==null)instance=new PlaybackDownloads(c.getApplicationContext());return instance;
    }
    private PlaybackDownloads(Context c){
        context=c;
        storage=new DownloadStorage(c);
        locations.execute(storage::recover);
        index=new AtomicFile(new File(c.getNoBackupFilesDir(),"playback-downloads.json"));
        try{
            JSONArray a=new JSONArray(new String(index.readFully(),StandardCharsets.UTF_8));
            for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null)tasks.add(Task.parse(o));}
        }catch(Exception ignored){}
    }
    public File directory(){try{return storage.directory(storage.current());}catch(IOException error){return new File(storage.root(),"playback-downloads");}}
    public File location(){return storage.root();}
    public File defaultLocation(){return storage.defaultRoot();}
    boolean locationPermissionNeeded(File target,boolean move)throws IOException{
        if(DownloadStorage.needsStoragePermission(context,target))return true;
        if(move)for(File directory:storage.directories().values())if(DownloadStorage.needsStoragePermission(context,directory))return true;
        return false;
    }
    File directory(Task task)throws IOException{return storage.directory(task.storageId);}
    public boolean changingLocation(){return changingLocation;}
    public boolean movingContent(){return movingContent;}
    public String locationMessage(){return locationMessage;}
    public long movedBytes(){return movedBytes;}
    public long moveTotal(){return moveTotal;}
    public int locationRevision(){return locationRevision;}
    public synchronized void acquireOfflinePlayback()throws IOException{
        if(movingContent)throw new IOException("正在移动下载内容，请稍后再播放");offlinePlayers++;
    }
    public synchronized void releaseOfflinePlayback(){if(offlinePlayers>0)offlinePlayers--;}
    synchronized boolean changeLocation(File target,boolean move){
        if(changingLocation)return false;
        if(move&&(offlineReaders>0||offlinePlayers>0)){
            locationMessage="请先停止离线播放或等待另存完成，再移动已有下载";locationRevision++;changed();return false;
        }
        changingLocation=true;movingContent=move;locationMessage=move?"正在准备移动已有下载…":"正在更新下载位置…";
        movedBytes=0;moveTotal=0;
        if(move){
            for(Task task:tasks)if(QUEUED.equals(task.state)||RUNNING.equals(task.state)){
                resumeAfterMove.add(task.id);task.generation++;task.state=PAUSED;
            }
            if(downloader!=null)downloader.cancel();save();
        }
        changed();(move?worker:locations).execute(()->applyLocation(target,move));return true;
    }
    private void applyLocation(File target,boolean move){
        DownloadStorage.Plan plan=null;Map<String,SimpleCache> opened=new LinkedHashMap<>();boolean success=false;
        try{
            storage.recover();
            if(!move)storage.select(target);
            else{
                Map<String,CacheSnapshot> snapshots=new LinkedHashMap<>();
                synchronized(this){
                    for(Map.Entry<String,File> entry:storage.directories().entrySet())if(entry.getValue().isDirectory())
                        snapshots.put(entry.getKey(),new CacheSnapshot(cache(entry.getKey())));
                    for(SimpleCache cache:caches.values())cache.release();caches.clear();
                }
                plan=storage.plan(target);moveTotal=plan.bytes*2;
                final long[] last={0};plan.copy((done,total)->{
                    movedBytes=done;moveTotal=total;long now=android.os.SystemClock.elapsedRealtime();
                    if(now-last[0]>250){last[0]=now;changed();}
                });
                locationMessage="正在核对下载内容…";changed();
                for(Map.Entry<String,CacheSnapshot> entry:snapshots.entrySet()){
                    File directory=plan.next.get(entry.getKey());
                    SimpleCache cache=new SimpleCache(directory,new NoOpCacheEvictor(),new StandaloneDatabaseProvider(context));
                    opened.put(entry.getKey(),cache);cache.checkInitialization();entry.getValue().verify(cache);
                }
                plan.commit();synchronized(this){caches.putAll(opened);}opened.clear();plan.cleanSources();
            }
            success=true;
        }catch(Exception error){
            for(SimpleCache cache:opened.values())cache.release();
            if(plan!=null)plan.rollback();
            String message=error.getMessage();locationMessage=message!=null&&message.matches(".*[\u4e00-\u9fff].*")?message:"无法更新下载位置，已有内容和进度已保留";
        }finally{
            synchronized(this){
                if(success)locationMessage=move?"下载位置已更新，已有下载已移动":"下载位置已更新，已有下载保留在原处";
                changingLocation=false;movingContent=false;
                for(String id:resumeAfterMove){Task task=task(id);if(task!=null&&PAUSED.equals(task.state))task.state=QUEUED;}
                resumeAfterMove.clear();locationRevision++;save();
                for(Task task:tasks)if(QUEUED.equals(task.state)){kick();break;}
            }
            changed();
        }
    }
    private static final class CacheSnapshot{
        final long bytes;final Map<String,long[]> spans=new LinkedHashMap<>(),lengths=new LinkedHashMap<>();
        CacheSnapshot(SimpleCache cache){
            bytes=cache.getCacheSpace();
            for(String key:cache.getKeys()){
                List<CacheSpan> rows=new ArrayList<>(cache.getCachedSpans(key));long[] ranges=new long[rows.size()*2];
                for(int i=0;i<rows.size();i++){ranges[i*2]=rows.get(i).position;ranges[i*2+1]=rows.get(i).length;}
                spans.put(key,ranges);lengths.put(key,new long[]{ContentMetadata.getContentLength(cache.getContentMetadata(key))});
            }
        }
        void verify(SimpleCache cache)throws IOException{
            if(cache.getCacheSpace()!=bytes)throw new IOException("下载内容核对失败，原位置已保留");
            for(Map.Entry<String,long[]> entry:spans.entrySet()){
                long[] ranges=entry.getValue();
                for(int i=0;i<ranges.length;i+=2)if(!cache.isCached(entry.getKey(),ranges[i],ranges[i+1]))throw new IOException("下载进度核对失败，原位置已保留");
                if(ContentMetadata.getContentLength(cache.getContentMetadata(entry.getKey()))!=lengths.get(entry.getKey())[0])
                    throw new IOException("下载索引核对失败，原位置已保留");
            }
        }
    }
    private final class OfflineSource implements DataSource{
        final Task task;final List<androidx.media3.datasource.TransferListener> listeners=new ArrayList<>();
        DataSource delegate;boolean acquired;
        OfflineSource(Task task){this.task=task;}
        @Override public void addTransferListener(androidx.media3.datasource.TransferListener listener){listeners.add(listener);if(delegate!=null)delegate.addTransferListener(listener);}
        @Override public long open(DataSpec spec)throws IOException{
            synchronized(PlaybackDownloads.this){
                if(movingContent)throw new IOException("正在移动下载内容，请稍后再播放");
                if(delegate!=null)throw new IOException("下载内容已经打开");
                offlineReaders++;acquired=true;
                try{delegate=dataFactory(task,null).createDataSource();for(androidx.media3.datasource.TransferListener listener:listeners)delegate.addTransferListener(listener);}
                catch(IOException|RuntimeException error){offlineReaders--;acquired=false;throw error;}
            }
            try{return delegate.open(spec);}catch(IOException|RuntimeException error){close();throw error;}
        }
        @Override public int read(byte[] buffer,int offset,int length)throws IOException{return delegate.read(buffer,offset,length);}
        @Override public Uri getUri(){return delegate==null?null:delegate.getUri();}
        @Override public Map<String,List<String>> getResponseHeaders(){return delegate==null?Collections.emptyMap():delegate.getResponseHeaders();}
        @Override public void close()throws IOException{
            try{if(delegate!=null)delegate.close();}finally{
                delegate=null;synchronized(PlaybackDownloads.this){if(acquired){offlineReaders--;acquired=false;}}
            }
        }
    }
    public synchronized List<Task> list(){List<Task> copy=new ArrayList<>(tasks);Collections.reverse(copy);return copy;}
    public synchronized Task task(String id){for(Task t:tasks)if(t.id.equals(id))return t;return null;}
    public void observe(Runnable r){observers.addIfAbsent(r);}
    public void forget(Runnable r){observers.remove(r);}
    private void changed(){for(Runnable r:observers)try{r.run();}catch(RuntimeException ignored){}}
    private synchronized void save(){
        FileOutputStream out=null;
        try{
            JSONArray a=new JSONArray();for(Task t:tasks)a.put(t.json());
            out=index.startWrite();out.write(a.toString().getBytes(StandardCharsets.UTF_8));index.finishWrite(out);
        }catch(Exception error){if(out!=null)index.failWrite(out);}
    }
    synchronized Task enqueue(Server s,String item,String source,String name){
        return enqueue(s,item,source,name,null);
    }
    synchronized Task enqueue(Server s,String item,String source,String name,JSONObject display){
        return enqueueRequests(s,Collections.singletonList(new Request(item,source,name,display)),false).get(0);
    }
    synchronized void enqueueBatch(Server s,List<Request> requests){enqueueRequests(s,requests,true);}
    private List<Task> enqueueRequests(Server s,List<Request> requests,boolean reuseEpisode){
        List<Task> result=new ArrayList<>();
        for(Request request:requests){
            if(request==null||request.item==null||request.item.isEmpty())continue;
            Task found=null;
            for(Task candidate:tasks)if(candidate.serverId.equals(s.id)&&candidate.userId.equals(s.userId)&&candidate.root.equals(s.root())
                    &&candidate.itemId.equals(request.item)&&(candidate.sourceId.equals(request.source)||(reuseEpisode&&request.source.isEmpty()))){found=candidate;break;}
            if(found==null){
                found=new Task();found.id=java.util.UUID.randomUUID().toString();found.serverId=s.id;found.userId=s.userId;found.root=s.root();
                found.itemId=request.item;found.sourceId=request.source;found.name=request.name==null||request.name.isEmpty()?request.item:request.name;
                found.storageId=storage.current();
                tasks.add(found);
            }
            if(request.display!=null&&!found.display.optBoolean("hydrated"))found.display=request.display;
            if(!DONE.equals(found.state)&&!RUNNING.equals(found.state)){found.state=QUEUED;found.error="";}
            result.add(found);
        }
        if(!result.isEmpty()){save();changed();kick();}
        return result;
    }
    public void refreshMetadata(){
        List<Task> pending=new ArrayList<>();
        synchronized(this){
            for(Task task:tasks)if(!task.display.optBoolean("hydrated")&&metadataPending.add(task.id))pending.add(task);
        }
        if(pending.isEmpty())return;
        metadata.execute(()->{
            Map<String,JSONObject> seriesCache=new LinkedHashMap<>();
            for(Task task:pending){
                JSONObject initial=task.display;
                try{
                    JSONObject display=DownloadLibrary.hydrate(task,seriesCache);
                    synchronized(this){
                        if(task(task.id)==task&&task.display==initial&&display!=null){task.display=display;save();changed();}
                    }
                }catch(RuntimeException ignored){}finally{synchronized(this){metadataPending.remove(task.id);}}
            }
        });
    }
    public synchronized void resume(String id){
        Task t=task(id);if(t==null||DONE.equals(t.state)||RUNNING.equals(t.state))return;
        t.state=QUEUED;t.error="";save();changed();kick();
    }
    public synchronized void pause(String id){
        Task t=task(id);if(t==null||DONE.equals(t.state))return;
        resumeAfterMove.remove(id);
        t.generation++;t.state=PAUSED;
        if(active==t&&downloader!=null)downloader.cancel();
        save();changed();
    }
    public synchronized void pauseAll(){resumeAfterMove.clear();for(Task t:tasks)if(QUEUED.equals(t.state)||RUNNING.equals(t.state))pause(t.id);}
    public synchronized boolean hasWork(){
        if(active!=null||changingLocation)return true;for(Task t:tasks)if(QUEUED.equals(t.state))return true;return false;
    }
    public Task active(){return active;}
    public synchronized void remove(String id){
        Task t=task(id);if(t==null)return;pause(id);tasks.remove(t);save();changed();
        DownloadLibrary.removeArtwork(context,t);
        worker.execute(()->{try{removeBytes(t);}catch(Exception ignored){}changed();});
    }
    private synchronized void kick(){
        if(scheduled)return;scheduled=true;worker.execute(this::drain);
    }
    private void drain(){
        for(;;){
            Task next=null;int version;
            synchronized(this){
                if(movingContent){scheduled=false;active=null;return;}
                for(Task t:tasks)if(QUEUED.equals(t.state)){next=t;break;}
                if(next==null){scheduled=false;active=null;changed();return;}
                active=next;next.state=RUNNING;version=++next.generation;save();
            }
            changed();transfer(next,version);
            synchronized(this){downloader=null;active=null;save();}changed();
        }
    }
    private boolean current(Task t,int version){return t.generation==version&&RUNNING.equals(t.state);}
    private void transfer(Task t,int version){
        try{
            Server live=PocketApp.store().server(t.serverId);
            if(live==null||!t.userId.equals(live.userId))throw new IOException("下载账号已移除或已更换，请重新添加任务");
            Server account=EmbyApi.playbackServer(live);account.url=t.root;
            Playback.Target target=Playback.resolve(account,t.itemId,t.resolvedSource.isEmpty()?t.sourceId:t.resolvedSource);
            if(!current(t,version))return;
            if(target.url==null||target.url.isEmpty())throw new IOException("所选片源没有可用的播放流");
            Map<String,String> headers=new LinkedHashMap<>(EmbyApi.headers(account,false));
            headers.put("Accept","*/*");headers.put("Accept-Encoding","identity");
            headers.put("User-Agent",PlaybackUa.current());
            DownloadHttpDataSource.Factory http=new DownloadHttpDataSource.Factory(headers);
            Probe probe=probe(http,target.url,target.container);
            if(!current(t,version))return;
            boolean adaptive=MimeTypes.APPLICATION_M3U8.equals(probe.mime)||MimeTypes.APPLICATION_MPD.equals(probe.mime);
            boolean versionChanged=(!t.etag.isEmpty()&&!t.etag.equals(probe.etag))
                    ||(!t.modified.isEmpty()&&!t.modified.equals(probe.modified));
            boolean replace=!t.uri.isEmpty()&&(versionChanged||(adaptive?!t.uri.equals(target.url)
                    :!canonical(t.uri).equals(canonical(target.url))||(t.total>0&&probe.length>0&&t.total!=probe.length)));
            if(replace)removeBytes(t);
            t.resolvedSource=target.mediaSourceId;t.uri=target.url;t.mime=probe.mime;t.etag=probe.etag;t.modified=probe.modified;t.runtimeTicks=target.runtimeTicks;
            if(!adaptive)t.total=probe.length;
            cache(t);File directory=directory(t);
            if(directory.getUsableSpace()<=FREE_RESERVE)throw new IOException("存储空间不足，任务已保留，可腾出空间后继续");
            CacheDataSource.Factory data=dataFactory(t,http);
            // Validation and the downloader share cached manifests instead of fetching each twice.
            t.keys=streamKeys(data,t);
            if(!current(t,version))return;
            DownloadRequest request=new DownloadRequest.Builder(t.id,Uri.parse(t.uri)).setMimeType(t.mime).setStreamKeys(t.keys).build();
            Downloader next=adaptive?new DefaultDownloaderFactory(data,transfers).createDownloader(request)
                    :new RangeDownload(t,http,probe);
            synchronized(this){if(!current(t,version))return;downloader=next;save();}
            final long[] lastSaved={0};
            next.download((length,received,percent)->{
                if(!current(t,version))return;
                t.bytes=received;if(length>=0)t.total=length;t.percent=percent;
                long now=android.os.SystemClock.elapsedRealtime();
                if(now-lastSaved[0]>=1000){lastSaved[0]=now;save();changed();}
            });
            synchronized(this){
                if(!current(t,version))return;
                if(!t.adaptive()){
                    String key=key(t,Uri.parse(t.uri));long length=ContentMetadata.getContentLength(cache(t).getContentMetadata(key));
                    if(length<=0||!cache(t).isCached(key,0,length))throw new IOException("完整性检查未通过，请继续下载");
                    t.total=length;t.bytes=length;
                }
                t.percent=100;t.state=DONE;t.error="";save();
            }
        }catch(Exception error){
            synchronized(this){if(current(t,version)){t.state=ERROR;t.error=explain(error);save();}}
        }
    }
    private static String explain(Exception error){
        for(Throwable e=error;e!=null;e=e.getCause())if(e instanceof HttpDataSource.InvalidResponseCodeException)
            return "播放流返回 HTTP "+((HttpDataSource.InvalidResponseCodeException)e).responseCode+"，可点继续重新解析地址";
        String message=error.getMessage();
        if(message!=null&&!message.contains("://")&&!message.contains("api_key")&&message.matches(".*[\u4e00-\u9fff].*"))return message;
        return "下载中断，已保存进度；可点继续重试";
    }
    private SimpleCache cache(Task task)throws IOException{return cache(task.storageId);}
    private synchronized SimpleCache cache(String storageId)throws IOException{
        SimpleCache cache=caches.get(storageId);
        if(cache==null){
            File directory=storage.directory(storageId);
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("无法创建下载目录");
            cache=new SimpleCache(directory,new NoOpCacheEvictor(),new StandaloneDatabaseProvider(context));
            try{cache.checkInitialization();}catch(IOException error){cache.release();throw error;}
            caches.put(storageId,cache);
        }return cache;
    }
    private CacheDataSource.Factory dataFactory(Task t,DataSource.Factory upstream)throws IOException{
        SimpleCache cache=cache(t);File directory=directory(t);
        return new CacheDataSource.Factory().setCache(cache).setCacheKeyFactory(spec->key(t,spec.uri))
                .setUpstreamDataSourceFactory(upstream).setCacheWriteDataSinkFactory(upstream==null?null:()->new SpaceSink(cache,directory));
    }
    public DataSource.Factory offlineSource(String id)throws IOException{
        Task t=task(id);if(t==null||!DONE.equals(t.state))throw new IOException("这项下载尚未完成");
        return ()->new OfflineSource(t);
    }
    public MediaItem mediaItem(String id)throws IOException{
        Task t=task(id);if(t==null||!DONE.equals(t.state))throw new IOException("这项下载尚未完成");
        return new MediaItem.Builder().setUri(t.uri).setMimeType(t.mime).setStreamKeys(t.keys).build();
    }
    public void export(String id,OutputStream output)throws IOException{
        Task t=task(id);if(t==null||!DONE.equals(t.state)||t.adaptive())throw new IOException("分片流请在下载管理中离线播放");
        DataSource source=offlineSource(id).createDataSource();
        try{source.open(new DataSpec.Builder().setUri(t.uri).build());byte[] buffer=new byte[128*1024];int n;
            while((n=source.read(buffer,0,buffer.length))!=-1)output.write(buffer,0,n);
        }finally{source.close();}
    }
    private void removeBytes(Task t)throws IOException{
        SimpleCache disk=cache(t);for(String k:new ArrayList<>(disk.getKeys()))if(k.startsWith(t.id+":"))disk.removeResource(k);
        t.bytes=0;t.total=-1;t.percent=-1;
    }
    private static String key(Task t,Uri uri){return t.id+":"+(t.adaptive()?digest(uri.toString()):"file");}
    private static String digest(String value){
        try{byte[] hash=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder b=new StringBuilder();for(byte v:hash)b.append(String.format(Locale.US,"%02x",v&255));return b.toString();
        }catch(Exception impossible){throw new IllegalStateException(impossible);}
    }
    private static String canonical(String value){
        Uri uri=Uri.parse(value);List<String> query=new ArrayList<>();String raw=uri.getEncodedQuery();
        if(raw!=null)for(String part:raw.split("&")){
            String name=Uri.decode(part.split("=",2)[0]).toLowerCase(Locale.ROOT);
            if(!name.equals("api_key")&&!name.equals("token")&&!name.equals("playsessionid"))query.add(part);
        }
        Collections.sort(query);return uri.buildUpon().clearQuery().fragment(null).build().toString()+"?"+android.text.TextUtils.join("&",query);
    }
    /** One open response at a time. Cached holes are filled in ascending, bounded byte ranges. */
    private final class RangeDownload implements Downloader{
        final Task task;final DownloadHttpDataSource.Factory http;final Probe probe;
        volatile boolean cancelled;
        ProgressListener listener;long received;
        RangeDownload(Task task,DownloadHttpDataSource.Factory http,Probe probe){this.task=task;this.http=http;this.probe=probe;}
        public void cancel(){cancelled=true;}
        public void remove(){try{removeBytes(task);}catch(IOException ignored){}}
        private void check()throws InterruptedException{if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedException();}
        public void download(ProgressListener listener)throws IOException,InterruptedException{
            this.listener=listener;check();SimpleCache disk=cache(task);String cacheKey=key(task,Uri.parse(task.uri));
            received=disk.getCachedBytes(cacheKey,0,probe.length>0?probe.length:Long.MAX_VALUE);progress();
            if(!probe.ranges||probe.length<=0){full(disk,cacheKey);return;}
            length(disk,cacheKey,probe.length);
            long at=0;
            while(at<probe.length){
                check();long cached=disk.getCachedLength(cacheKey,at,probe.length-at);
                if(cached>0){at+=cached;continue;}
                long count=Math.min(RANGE_BYTES,-cached),end=at+count-1;
                Map<String,String> request=new LinkedHashMap<>();request.put("Range","bytes="+at+"-"+end);
                String validator=!probe.etag.isEmpty()&&!probe.etag.startsWith("W/")?probe.etag:probe.modified;
                if(!validator.isEmpty())request.put("If-Range",validator);
                HttpDataSource source=http.createDataSource();
                try{
                    // Position/length stay unset: a 200 response must be treated as a full body,
                    // rather than having the HTTP source silently discard a repeated prefix.
                    source.open(new DataSpec.Builder().setUri(task.uri).setHttpRequestHeaders(request).build());
                    check();sameVersion(source);
                    if(source.getResponseCode()==200){restartFull(disk,cacheKey,source);return;}
                    ByteRange range=ByteRange.parse(header(source.getResponseHeaders(),"Content-Range"));
                    if(source.getResponseCode()!=206||range==null||range.start!=at||range.end>end
                            ||range.total!=probe.length)throw new IOException("服务器返回的 Range 偏移或长度不符，已保留进度");
                    long responseLength=contentLength(source.getResponseHeaders());
                    if(responseLength>=0&&responseLength!=range.size())throw new IOException("服务器返回的 Range 长度不符，已保留进度");
                    store(disk,cacheKey,source,at,range.size());at=range.end+1;
                }finally{source.close();}
            }
            check();progress();
        }
        private void full(SimpleCache disk,String cacheKey)throws IOException,InterruptedException{
            HttpDataSource source=http.createDataSource();
            try{
                source.open(new DataSpec.Builder().setUri(task.uri).build());check();sameVersion(source);
                if(source.getResponseCode()!=200)throw new IOException("服务器没有返回完整文件，已保留进度");
                restartFull(disk,cacheKey,source);
            }finally{source.close();}
        }
        private void restartFull(SimpleCache disk,String cacheKey,HttpDataSource source)throws IOException,InterruptedException{
            long expected=contentLength(source.getResponseHeaders());
            if(probe.length>0&&expected>=0&&probe.length!=expected)throw new IOException("片源长度已变化，请继续重新解析地址");
            // No Range support: consume one complete response, never reread its prefix per block.
            check();disk.removeResource(cacheKey);received=0;
            expected=probe.length>0?probe.length:expected;
            if(expected>0)length(disk,cacheKey,expected);
            long saved=store(disk,cacheKey,source,0,expected);
            if(saved<=0)throw new IOException("播放流没有返回视频内容");
            probe.length=saved;length(disk,cacheKey,saved);progress();
        }
        private void sameVersion(HttpDataSource source)throws IOException{
            Map<String,List<String>> headers=source.getResponseHeaders();String type=header(headers,"Content-Type").toLowerCase(Locale.ROOT);
            if(type.contains("text/html")||type.contains("application/json"))throw new IOException("播放地址返回了错误页面，未下载为视频");
            String etag=header(headers,"ETag"),modified=header(headers,"Last-Modified");
            if((!probe.etag.isEmpty()&&!etag.isEmpty()&&!probe.etag.equals(etag))
                    ||(!probe.modified.isEmpty()&&!modified.isEmpty()&&!probe.modified.equals(modified)))
                throw new IOException("片源版本已变化，请继续重新解析地址");
        }
        private long store(SimpleCache disk,String cacheKey,DataSource source,long at,long count)throws IOException,InterruptedException{
            check();CacheSpan hole=disk.startReadWrite(cacheKey,at,count>0?count:C.LENGTH_UNSET);
            if(hole.isCached)throw new IOException("下载数据正在使用，请稍后继续");
            DataSink sink=new SpaceSink(disk,directory(task));long saved=0;
            try{
                sink.open(new DataSpec.Builder().setUri(task.uri).setKey(cacheKey).setPosition(at)
                        .setLength(count>0?count:C.LENGTH_UNSET).setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build());
                byte[] buffer=new byte[128*1024];
                while(count<0||saved<count){
                    check();int n=source.read(buffer,0,count<0?buffer.length:(int)Math.min(buffer.length,count-saved));
                    if(n<0){if(count>0)throw new IOException("播放流提前中断，已保留进度");break;}
                    sink.write(buffer,0,n);saved+=n;received+=n;progress();
                }
                check();return saved;
            }finally{try{sink.close();}finally{disk.releaseHoleSpan(hole);}}
        }
        private void length(SimpleCache disk,String cacheKey,long bytes)throws IOException{
            ContentMetadataMutations metadata=new ContentMetadataMutations();ContentMetadataMutations.setContentLength(metadata,bytes);
            disk.applyContentMetadataMutations(cacheKey,metadata);
        }
        private void progress(){if(listener!=null)listener.onProgress(probe.length,received,probe.length>0?Math.min(100,received*100f/probe.length):-1);}
    }
    private static final class ByteRange{
        long start,end,total;
        long size(){return end-start+1;}
        static ByteRange parse(String value){
            java.util.regex.Matcher match=java.util.regex.Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(value.trim());
            if(!match.matches())return null;
            try{ByteRange range=new ByteRange();range.start=Long.parseLong(match.group(1));range.end=Long.parseLong(match.group(2));range.total=Long.parseLong(match.group(3));
                return range.start<=range.end&&range.end<range.total?range:null;
            }catch(NumberFormatException invalid){return null;}
        }
    }
    private static long contentLength(Map<String,List<String>> headers){
        try{return Long.parseLong(header(headers,"Content-Length"));}catch(NumberFormatException ignored){return -1;}
    }
    private static final class Probe{String mime="",etag="",modified="";long length=-1;boolean ranges;}
    private static Probe probe(DownloadHttpDataSource.Factory factory,String url,String container)throws IOException{
        DataSource source=factory.createDataSource();Probe p=new Probe();
        try{
            source.open(new DataSpec.Builder().setUri(url).setLength(1).build());
            Map<String,List<String>> h=source.getResponseHeaders();String type=header(h,"Content-Type").toLowerCase(Locale.ROOT);
            if(type.contains("text/html")||type.contains("application/json"))throw new IOException("播放地址返回了错误页面，未下载为视频");
            String lower=Uri.parse(url).getPath();lower=lower==null?"":lower.toLowerCase(Locale.ROOT);
            if(type.contains("mpegurl")||lower.endsWith(".m3u8"))p.mime=MimeTypes.APPLICATION_M3U8;
            else if(type.contains("dash+xml")||lower.endsWith(".mpd"))p.mime=MimeTypes.APPLICATION_MPD;
            else p.mime="mkv".equals(container)?MimeTypes.VIDEO_MATROSKA:"webm".equals(container)?MimeTypes.VIDEO_WEBM:MimeTypes.VIDEO_MP4;
            if(((HttpDataSource)source).getResponseCode()==206){
                ByteRange range=ByteRange.parse(header(h,"Content-Range"));
                if(range==null||range.start!=0||range.end!=0)throw new IOException("服务器返回的 Range 探测结果无效");
                p.length=range.total;p.ranges=true;
            }else p.length=contentLength(h);
            p.etag=header(h,"ETag");p.modified=header(h,"Last-Modified");return p;
        }finally{source.close();}
    }
    private static String header(Map<String,List<String>> headers,String name){
        for(Map.Entry<String,List<String>> e:headers.entrySet())if(name.equalsIgnoreCase(e.getKey())&&!e.getValue().isEmpty())return e.getValue().get(0);return "";
    }
    private List<StreamKey> streamKeys(DataSource.Factory http,Task t)throws IOException{
        List<StreamKey> keys=new ArrayList<>();
        if(MimeTypes.APPLICATION_M3U8.equals(t.mime)){
            HlsPlaylist playlist=hls(http,t,Uri.parse(t.uri),new HlsPlaylistParser());
            if(playlist instanceof HlsMediaPlaylist)finite((HlsMediaPlaylist)playlist);
            else if(playlist instanceof HlsMultivariantPlaylist){
                HlsMultivariantPlaylist master=(HlsMultivariantPlaylist)playlist;
                if(master.variants.isEmpty())throw new IOException("播放清单没有视频片源");
                int best=0;for(int i=1;i<master.variants.size();i++)if(master.variants.get(i).format.bitrate>master.variants.get(best).format.bitrate)best=i;
                keys.add(new StreamKey(0,best));
                for(int i=0;i<master.audios.size();i++)keys.add(new StreamKey(1,i));
                for(int i=0;i<master.subtitles.size();i++)keys.add(new StreamKey(2,i));
                for(Uri uri:master.copy(keys).mediaPlaylistUrls){
                    HlsPlaylist child=hls(http,t,uri,new HlsPlaylistParser(master,null));
                    if(!(child instanceof HlsMediaPlaylist))throw new IOException("播放分片清单无效");finite((HlsMediaPlaylist)child);
                }
            }
        }else if(MimeTypes.APPLICATION_MPD.equals(t.mime)){
            Uri uri=Uri.parse(t.uri);DashManifest manifest;
            cache(t).removeResource(key(t,uri));
            DataSource source=http.createDataSource();
            try(DataSourceInputStream in=new DataSourceInputStream(source,new DataSpec.Builder().setUri(uri).build())){
                in.open();manifest=new DashManifestParser().parse(source.getUri()==null?uri:source.getUri(),in);
            }
            if(manifest.dynamic)throw new IOException("这是动态直播流，无法确认整集内容；请选择点播片源");
            for(int p=0;p<manifest.getPeriodCount();p++){
                List<AdaptationSet> groups=manifest.getPeriod(p).adaptationSets;
                for(int g=0;g<groups.size();g++){
                    AdaptationSet group=groups.get(g);if(group.representations.isEmpty())continue;int best=0;
                    for(int r=0;r<group.representations.size();r++){
                        if(group.representations.get(r).format.drmInitData!=null)throw new IOException("此片源需要离线 DRM 授权，无法保存为普通离线视频");
                        if(group.representations.get(r).format.bitrate>group.representations.get(best).format.bitrate)best=r;
                    }
                    keys.add(new StreamKey(p,g,best));
                }
            }
        }return keys;
    }
    private HlsPlaylist hls(DataSource.Factory http,Task t,Uri uri,HlsPlaylistParser parser)throws IOException{
        // Refresh once per attempt: an unfinished playlist may now have its end tag.
        // The subsequent downloader reads this newly validated copy from the same cache.
        cache(t).removeResource(key(t,uri));
        DataSource source=http.createDataSource();
        try(DataSourceInputStream in=new DataSourceInputStream(source,new DataSpec.Builder().setUri(uri).build())){
            in.open();return parser.parse(source.getUri()==null?uri:source.getUri(),in);
        }
    }
    private static void finite(HlsMediaPlaylist playlist)throws IOException{
        if(!playlist.hasEndTag)throw new IOException("点播清单尚未包含完整结尾，请稍后继续下载");
        if(playlist.protectionSchemes!=null)throw new IOException("此片源需要离线 DRM 授权，无法保存为普通离线视频");
        if(playlist.segments.isEmpty())throw new IOException("播放清单没有可下载的分片");
    }
    private static final class SpaceSink implements DataSink{
        private final CacheDataSink sink;private final File directory;
        SpaceSink(SimpleCache cache,File directory){sink=new CacheDataSink(cache,2L*1024*1024);this.directory=directory;}
        public void open(DataSpec spec)throws IOException{sink.open(spec);}
        public void write(byte[] data,int offset,int length)throws IOException{
            if(directory.getUsableSpace()<FREE_RESERVE+length)throw new IOException("存储空间不足，任务已保留，可腾出空间后继续");
            sink.write(data,offset,length);
        }
        public void close()throws IOException{sink.close();}
    }
}
