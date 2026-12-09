package com.yamada.embypocket;

import org.json.JSONObject;

/** Read-only diagnosis for one keep-alive target: does this server hand us a playable stream? */
final class KeepAliveProbe {
    private KeepAliveProbe(){}
    static String inspect(Server server,String itemId){
        return inspect(server,itemId,false);
    }
    static String inspect(Server server,String itemId,boolean seriesMode){
        StringBuilder out=new StringBuilder();
        try{
            if(seriesMode){
                java.util.List<org.json.JSONObject> episodes=KeepAliveJobs.seriesEpisodes(server,itemId);
                if(episodes==null)return "无法读取整部剧的剧集列表";
                if(episodes.isEmpty())return "这部剧没有可播放的正片";
                itemId=episodes.get(0).optString("Id","");
                out.append("将从第一集开始 · ");
            }
            JSONObject pi=EmbyApi.playbackInfo(server,itemId,"",0);
            JSONObject json=pi==null?null:pi.optJSONObject("json");
            out.append("PlaybackInfo HTTP ").append(pi==null?-1:pi.optInt("status",-1));
            if(json==null)return out.append(" · 无响应内容").toString();
            org.json.JSONArray sources=json.optJSONArray("MediaSources");
            out.append(" · 媒体源 ").append(sources==null?0:sources.length());
            if(sources!=null&&sources.length()>0){
                JSONObject s=sources.optJSONObject(0);
                out.append(" · 容器 ").append(s.optString("Container","?"));
                out.append(" · 直连 ").append(s.optBoolean("SupportsDirectPlay",false)?"支持":"不支持");
                out.append(" · 转码 ").append(s.optBoolean("SupportsTranscoding",false)?"支持":"不支持");
                String url=s.optString("TranscodingUrl","");
                if(!url.isEmpty())out.append(" · 有转码地址");
            }
            String direct=json.optString("DirectPlayUrl","");
            if(!direct.isEmpty())out.append(" · 有直连地址");
        }catch(Exception e){
            out.append("检测失败：").append(e.getClass().getSimpleName());
        }
        return out.toString();
    }
}
