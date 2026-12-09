package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Saved catalog information for the offline library, independent of a stream's lifetime. */
final class DownloadLibrary {
    private static final ExecutorService ARTWORK=Executors.newSingleThreadExecutor();
    private DownloadLibrary() {}

    static JSONObject describe(Server server,JSONObject media,JSONObject series) {
        JSONObject result=new JSONObject();
        if(media==null)return result;
        try {
            boolean episode="Episode".equals(media.optString("Type"));
            String seriesId=media.optString("SeriesId","");
            if(series!=null&&!seriesId.equals(series.optString("Id")))series=null;
            String title=episode?media.optString("SeriesName",""):DetailData.name(media,"");
            if(episode&&series!=null)title=DetailData.name(series,title);
            result.put("type",media.optString("Type","")).put("title",title)
                    .put("series",seriesId).put("server",ServerLabels.displayName(server))
                    .put("year",series==null?media.optInt("ProductionYear",0):series.optInt("ProductionYear",0))
                    .put("season",media.isNull("ParentIndexNumber")?-1:media.optInt("ParentIndexNumber",-1))
                    .put("episode",media.isNull("IndexNumber")?-1:media.optInt("IndexNumber",-1))
                    .put("seasonName",media.optString("SeasonName","")).put("runtime",media.optLong("RunTimeTicks",0)).put("hydrated",false);
            JSONObject poster;
            if(episode&&!seriesId.isEmpty()) {
                poster=series==null?null:DetailData.hero(series);
                if(poster==null)poster=new JSONObject().put("ItemId",seriesId).put("Type","Primary")
                        .put("Tag",media.optString("SeriesPrimaryImageTag",""));
            } else {
                poster=DetailData.hero(media);
                if(poster==null&&!media.optString("Id").isEmpty())poster=new JSONObject()
                        .put("ItemId",media.optString("Id")).put("Type","Primary").put("Tag","");
            }
            if(poster!=null)result.put("poster",poster);
            JSONObject still=DetailPresentation.episodeArt(media);
            if(still!=null)result.put("still",still);
        } catch(Exception ignored) {}
        return result;
    }

    static Server account(PlaybackDownloads.Task task) {
        Server live=PocketApp.store().server(task.serverId);
        if(live==null||!task.userId.equals(live.userId))return null;
        Server server=EmbyApi.playbackServer(live);
        server.url=task.root;server.name=live.name;
        return server;
    }

    /** Only item metadata is requested here. A completed download is never resumed. */
    static JSONObject hydrate(PlaybackDownloads.Task task,Map<String,JSONObject> seriesCache) {
        Server server=account(task);
        if(server==null)return null;
        JSONObject response=EmbyApi.itemDetail(server,task.itemId);
        JSONObject item=response==null?null:response.optJSONObject("json");
        if(item==null||!task.itemId.equals(item.optString("Id"))||item.optString("Type").isEmpty())return null;
        JSONObject series=null;
        String seriesId=item.optString("SeriesId","");
        if("Episode".equals(item.optString("Type"))&&!seriesId.isEmpty()) {
            String key=accountKey(task)+seriesId;
            if(!seriesCache.containsKey(key)) {
                JSONObject parent=EmbyApi.itemDetail(server,seriesId);
                JSONObject body=parent==null?null:parent.optJSONObject("json");
                seriesCache.put(key,body!=null&&seriesId.equals(body.optString("Id"))?body:null);
            }
            series=seriesCache.get(key);
        }
        JSONObject result=describe(server,item,series);
        try {result.put("hydrated",!"Episode".equals(item.optString("Type"))||seriesId.isEmpty()||series!=null);}
        catch(Exception ignored) {}
        return result;
    }

    private static String accountKey(PlaybackDownloads.Task task) {
        return new JSONArray().put(task.serverId).put(task.userId).put(task.root).toString();
    }

    static boolean episode(PlaybackDownloads.Task task) {return "Episode".equals(task.display.optString("type"));}

    static String title(PlaybackDownloads.Task task) {
        String title=task.display.optString("title","");
        return title.isEmpty()?task.name:title;
    }

    static String source(PlaybackDownloads.Task task) {
        Server live=PocketApp.store().server(task.serverId);
        return live!=null&&task.userId.equals(live.userId)?ServerLabels.displayName(live)
                :task.display.optString("server","Emby 服务器");
    }

    static String metadata(PlaybackDownloads.Task task) {
        int year=task.display.optInt("year",0);
        String type=episode(task)?"剧集":"Movie".equals(task.display.optString("type"))?"电影":"视频";
        return (year>0?year+" · ":"")+type;
    }

    static String groupKey(PlaybackDownloads.Task task) {
        String series=task.display.optString("series","");
        String item=episode(task)?"series:"+(series.isEmpty()?title(task)+"|"+task.display.optInt("year"):series):"item:"+task.itemId;
        return accountKey(task)+item;
    }

    static String seasonName(PlaybackDownloads.Task task) {
        int season=task.display.optInt("season",-1);
        if(season==0)return "特别篇";
        if(season>0)return "第 "+season+" 季";
        String name=task.display.optString("seasonName","");
        return name.isEmpty()?"剧集":name;
    }

    static String episodeName(PlaybackDownloads.Task task) {
        int number=task.display.optInt("episode",-1);
        return number>=0?"第 "+number+" 集":episode(task)?"剧集":"影片";
    }

    static String playbackTitle(PlaybackDownloads.Task task) {
        if(!episode(task))return title(task);
        return title(task)+" · "+seasonName(task)+" "+episodeName(task)+" · "+task.name;
    }

    static List<Group> groups(List<PlaybackDownloads.Task> tasks) {
        Map<String,Group> groups=new LinkedHashMap<>();
        for(PlaybackDownloads.Task task:tasks) {
            String key=groupKey(task);Group group=groups.get(key);
            if(group==null){group=new Group();groups.put(key,group);}
            group.tasks.add(task);
        }
        Comparator<PlaybackDownloads.Task> order=Comparator
                .comparingInt((PlaybackDownloads.Task task)->sortNumber(task,"season"))
                .thenComparingInt(task->sortNumber(task,"episode"))
                .thenComparingLong(task->task.created);
        for(Group group:groups.values())group.tasks.sort(order);
        return new ArrayList<>(groups.values());
    }

    private static int sortNumber(PlaybackDownloads.Task task,String name) {
        int number=task.display.optInt(name,-1);return number<0?Integer.MAX_VALUE:number;
    }

    static final class Group {
        final List<PlaybackDownloads.Task> tasks=new ArrayList<>();
        PlaybackDownloads.Task cover(){return tasks.get(0);}
        long bytes(){long bytes=0;for(PlaybackDownloads.Task task:tasks)bytes+=Math.max(0,task.bytes);return bytes;}
        int completed(){int count=0;for(PlaybackDownloads.Task task:tasks)if(PlaybackDownloads.DONE.equals(task.state))count++;return count;}
        String summary() {
            int done=completed(),running=0,waiting=0,errors=0;
            for(PlaybackDownloads.Task task:tasks) {
                if(PlaybackDownloads.RUNNING.equals(task.state)||PlaybackDownloads.QUEUED.equals(task.state))running++;
                else if(PlaybackDownloads.ERROR.equals(task.state))errors++;
                else if(!PlaybackDownloads.DONE.equals(task.state))waiting++;
            }
            String unit=episode(cover())?" 集":" 个视频";
            if(running>0)return running+unit+"下载中"+(done>0?" · "+done+unit+"已完成":"");
            if(errors>0)return errors+unit+"已中断"+(done>0?" · "+done+unit+"已完成":"");
            if(waiting>0)return waiting+unit+"已暂停"+(done>0?" · "+done+unit+"已完成":"");
            return (episode(cover())?done+" 集已下载":"已下载")+" · "+ExoPrefs.formatSize(bytes());
        }
    }

    static File artwork(Context context,PlaybackDownloads.Task task,JSONObject ref) {
        return new File(new File(context.getFilesDir(),"download-art"),Util.md5(accountKey(task)+ref.toString())+".jpg");
    }

    static void keepArtwork(Context context,PlaybackDownloads.Task task,JSONObject ref,Bitmap bitmap) {
        File file=artwork(context,task,ref);
        ARTWORK.execute(()->{
            if(PlaybackDownloads.get(context).task(task.id)!=task)return;
            if(file.isFile())return;
            File parent=file.getParentFile();
            if(!parent.isDirectory()&&!parent.mkdirs())return;
            AtomicFile atomic=new AtomicFile(file);FileOutputStream out=null;
            try {
                out=atomic.startWrite();
                if(!bitmap.compress(Bitmap.CompressFormat.JPEG,90,out))throw new java.io.IOException();
                atomic.finishWrite(out);
            } catch(Exception error) {if(out!=null)atomic.failWrite(out);}
        });
    }

    static void removeArtwork(Context context,PlaybackDownloads.Task removed) {
        for(String kind:new String[]{"poster","still"}) {
            JSONObject ref=removed.display.optJSONObject(kind);if(ref==null)continue;
            File file=artwork(context,removed,ref);
            ARTWORK.execute(()->{
                for(PlaybackDownloads.Task task:PlaybackDownloads.get(context).list()) {
                    for(String otherKind:new String[]{"poster","still"}) {
                        JSONObject other=task.display.optJSONObject(otherKind);
                        if(other!=null&&file.equals(artwork(context,task,other)))return;
                    }
                }
                file.delete();
            });
        }
    }
}
