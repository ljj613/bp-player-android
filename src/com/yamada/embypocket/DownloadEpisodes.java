package com.yamada.embypocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The full, paged episode catalogue for the detail page's download picker. */
final class DownloadEpisodes {
    private static final int PAGE_SIZE=100;
    final Server server;
    final JSONObject series;
    final List<JSONObject> episodes;
    final String selectedItem,selectedSource;

    private DownloadEpisodes(Server server,JSONObject series,List<JSONObject> episodes,String selectedItem,String selectedSource){
        this.server=server;this.series=series;this.episodes=episodes;
        this.selectedItem=selectedItem;this.selectedSource=selectedSource==null?"":selectedSource;
    }

    static DownloadEpisodes load(Server server,JSONObject seed,JSONObject knownSeries,String selectedItem,String selectedSource)throws IOException{
        if(server==null||seed==null)throw new IOException("请先选择剧集和片源");
        String seedId=seed.optString("Id"),seriesId="Series".equals(seed.optString("Type"))?seedId:seed.optString("SeriesId");
        if(seriesId.isEmpty()&&!seedId.isEmpty()){
            seed=body(EmbyApi.itemDetail(server,seedId));
            if(!seedId.equals(seed.optString("Id")))throw new IOException("无法确认当前片源的剧集");
            seriesId="Series".equals(seed.optString("Type"))?seedId:seed.optString("SeriesId");
        }
        if(seriesId.isEmpty())throw new IOException("当前片源没有提供所属剧集信息");
        JSONObject series=knownSeries;
        if(series==null||!seriesId.equals(series.optString("Id"))){
            series=body(EmbyApi.itemDetail(server,seriesId));
            if(!seriesId.equals(series.optString("Id")))throw new IOException("无法获取所选片源的剧集详情");
        }
        Map<String,JSONObject> rows=new LinkedHashMap<>();
        Set<String> seen=new HashSet<>();
        int start=0;
        for(;;){
            if(Thread.currentThread().isInterrupted())throw new IOException("已取消加载");
            String query="UserId="+EmbyApi.enc(server.userId)+"&StartIndex="+start+"&Limit="+PAGE_SIZE
                    +"&EnableTotalRecordCount=true&EnableImages=true&SortBy=ParentIndexNumber,IndexNumber&SortOrder=Ascending"
                    +"&Fields=SeriesId,SeriesName,SeasonName,IndexNumber,ParentIndexNumber,RunTimeTicks,ProductionYear,ImageTags,SeriesPrimaryImageTag,IsMissing,IsVirtualItem,LocationType";
            JSONObject page=body(EmbyApi.raw(server,"GET","Shows/"+EmbyApi.enc(seriesId)+"/Episodes",query,null,25));
            JSONArray items=page.optJSONArray("Items");
            if(items==null)throw new IOException("剧集列表加载失败，请重试");
            int added=0;
            for(int i=0;i<items.length();i++){
                JSONObject episode=items.optJSONObject(i);
                if(episode==null||episode.optString("Id").isEmpty())throw new IOException("剧集列表不完整，请重试");
                String id=episode.optString("Id");
                if(!seen.add(id))continue;
                added++;
                String parent=episode.optString("SeriesId");
                if(!parent.isEmpty()&&!seriesId.equals(parent))continue;
                if(!"Episode".equals(episode.optString("Type","Episode"))||episode.optBoolean("IsMissing")
                        ||episode.optBoolean("IsVirtualItem")||"Virtual".equalsIgnoreCase(episode.optString("LocationType")))continue;
                try{
                    episode.put("Type","Episode").put("SeriesId",seriesId);
                    if(episode.optString("SeriesName").isEmpty())episode.put("SeriesName",DetailData.name(series,""));
                }catch(Exception error){throw new IOException("剧集信息读取失败",error);}
                rows.put(id,episode);
            }
            int total=page.optInt("TotalRecordCount",-1);
            if(items.length()==0){
                if(total>start)throw new IOException("剧集列表不完整，请重试");
                break;
            }
            if(added==0)throw new IOException("服务器未正确返回后续剧集，请重试");
            start+=items.length();
            if(total>=0&&start>=total)break;
        }
        List<JSONObject> episodes=new ArrayList<>(rows.values());
        episodes.sort(Comparator.comparingInt((JSONObject row)->number(row,"ParentIndexNumber"))
                .thenComparingInt(row->number(row,"IndexNumber")));
        if(episodes.isEmpty())throw new IOException("没有找到可下载的剧集");
        return new DownloadEpisodes(server,series,episodes,selectedItem==null?"":selectedItem,selectedSource);
    }

    private static JSONObject body(JSONObject response)throws IOException{
        JSONObject json=response!=null&&response.optBoolean("ok")?response.optJSONObject("json"):null;
        if(json==null)throw new IOException("剧集加载失败，请检查网络后重试");
        return json;
    }
    private static int number(JSONObject row,String key){int value=row.optInt(key,-1);return value<0?Integer.MAX_VALUE:value;}
    String title(){return DetailData.name(series,"剧集");}
    String[] labels(){
        String[] labels=new String[episodes.size()];
        for(int i=0;i<labels.length;i++){
            JSONObject episode=episodes.get(i);int season=episode.optInt("ParentIndexNumber",-1),index=episode.optInt("IndexNumber",-1);
            String seasonName=season==0?"特别篇":season>0?"第 "+season+" 季":episode.optString("SeasonName","剧集");
            labels[i]=seasonName+" · "+(index>=0?"第 "+index+" 集":"未编号")+"\n"+DetailData.name(episode,"未命名");
        }
        return labels;
    }
    boolean[] initialSelection(){
        boolean[] checked=new boolean[episodes.size()];
        for(int i=0;i<checked.length;i++)checked[i]=selectedItem.equals(episodes.get(i).optString("Id"));
        return checked;
    }
    List<PlaybackDownloads.Request> requests(boolean[] checked){
        List<PlaybackDownloads.Request> result=new ArrayList<>();
        for(int i=0;i<episodes.size();i++)if(i<checked.length&&checked[i]){
            JSONObject episode=episodes.get(i);String id=episode.optString("Id");
            JSONObject display=DownloadLibrary.describe(server,episode,series);
            try{display.put("hydrated",true);}catch(Exception ignored){}
            result.add(new PlaybackDownloads.Request(id,selectedItem.equals(id)?selectedSource:"",DetailData.name(episode,id),display));
        }
        return result;
    }
}
