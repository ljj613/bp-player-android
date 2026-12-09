package com.yamada.embypocket;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Download HTTP transport with explicit Range response handling. */
final class DownloadHttpDataSource extends BaseDataSource implements HttpDataSource {
    static final class Factory implements DataSource.Factory {
        private final Map<String,String> headers;
        Factory(Map<String,String> headers){this.headers=Collections.unmodifiableMap(new LinkedHashMap<>(headers));}
        @Override public HttpDataSource createDataSource(){return new DownloadHttpDataSource(headers);}
    }
    private final Map<String,String> defaults,properties=new LinkedHashMap<>();
    private HttpURLConnection connection;
    private InputStream input;
    private DataSpec spec;
    private Uri resolved;
    private int code=-1;
    private long remaining=C.LENGTH_UNSET;
    private boolean started;
    private Map<String,List<String>> responseHeaders=Collections.emptyMap();

    private DownloadHttpDataSource(Map<String,String> headers){super(true);defaults=headers;}
    @Override public void setRequestProperty(String name,String value){properties.put(name,value);}
    @Override public void clearRequestProperty(String name){properties.remove(name);}
    @Override public void clearAllRequestProperties(){properties.clear();}
    @Override public Uri getUri(){return resolved;}
    @Override public int getResponseCode(){return code;}
    @Override public Map<String,List<String>> getResponseHeaders(){return responseHeaders;}

    @Override public long open(DataSpec requested)throws HttpDataSourceException {
        spec=requested;resolved=requested.uri;code=-1;responseHeaders=Collections.emptyMap();
        transferInitializing(requested);
        try{
            if(requested.httpMethod!=DataSpec.HTTP_METHOD_GET&&requested.httpMethod!=DataSpec.HTTP_METHOD_HEAD)
                throw new IOException("下载媒体只允许读取资源");
            Map<String,String> headers=new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            headers.putAll(defaults);headers.putAll(properties);headers.putAll(requested.httpRequestHeaders);
            headers.put("Accept-Encoding","identity");
            boolean explicitRange=headers.containsKey("Range");
            if(!explicitRange&&(requested.position>0||requested.length!=C.LENGTH_UNSET))
                headers.put("Range","bytes="+requested.position+"-"+(requested.length==C.LENGTH_UNSET?"":Long.toString(requested.position+requested.length-1)));
            URL url=new URL(requested.uri.toString());
            for(int redirects=0;;redirects++){
                if(!url.getProtocol().equalsIgnoreCase("http")&&!url.getProtocol().equalsIgnoreCase("https"))
                    throw new IOException("播放流地址无效");
                connection=(HttpURLConnection)url.openConnection();
                connection.setConnectTimeout(15000);connection.setReadTimeout(30000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod(requested.getHttpMethodString());
                for(Map.Entry<String,String> h:headers.entrySet())connection.setRequestProperty(h.getKey(),h.getValue());
                code=connection.getResponseCode();resolved=Uri.parse(url.toString());
                responseHeaders=connection.getHeaderFields();
                if(code==301||code==302||code==303||code==307||code==308){
                    String location=connection.getHeaderField("Location");
                    if(location==null||location.trim().isEmpty()||redirects>=5)
                        throw new IOException("播放流重定向无效或次数过多");
                    URL next=new URL(url,location);
                    disconnect();url=next;continue;
                }
                if(code!=200&&code!=206)
                    throw new InvalidResponseCodeException(code,connection.getResponseMessage(),null,
                            responseHeaders,requested,new byte[0]);
                String encoding=connection.getHeaderField("Content-Encoding");
                if(encoding!=null&&!encoding.isEmpty()&&!encoding.equalsIgnoreCase("identity"))
                    throw new IOException("服务器压缩了原始媒体，无法安全按 Range 保存");
                if(requested.position>0&&code==200)
                    throw new IOException("分片服务器忽略了 Range，已停止以避免重复读取文件前缀");
                if(code==206&&!explicitRange){
                    String range=connection.getHeaderField("Content-Range");
                    java.util.regex.Matcher match=java.util.regex.Pattern.compile("bytes (\\d+)-(\\d+)/(?:\\d+|\\*)",java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(range==null?"":range.trim());
                    boolean valid=false;
                    if(match.matches())try{valid=Long.parseLong(match.group(1))==requested.position;}catch(NumberFormatException ignored){}
                    if(!valid)throw new IOException("服务器返回的 Range 偏移不符，任务已停止");
                }
                long contentLength=-1;
                try{contentLength=Long.parseLong(connection.getHeaderField("Content-Length"));}catch(Exception ignored){}
                remaining=requested.httpMethod==DataSpec.HTTP_METHOD_HEAD?0
                        :requested.length!=C.LENGTH_UNSET?requested.length:contentLength;
                input=connection.getInputStream();started=true;transferStarted(requested);
                return remaining;
            }
        }catch(IOException error){
            disconnect();
            if(error instanceof HttpDataSourceException)throw(HttpDataSourceException)error;
            throw new HttpDataSourceException(error.getMessage(),error,requested,HttpDataSourceException.TYPE_OPEN);
        }
    }

    @Override public int read(byte[] buffer,int offset,int length)throws HttpDataSourceException {
        if(length==0)return 0;
        if(remaining==0)return C.RESULT_END_OF_INPUT;
        try{
            int count=input.read(buffer,offset,remaining<0?length:(int)Math.min(length,remaining));
            if(count<0){if(remaining>0)throw new EOFException("播放流提前中断，已保留进度");return C.RESULT_END_OF_INPUT;}
            if(remaining>0)remaining-=count;
            bytesTransferred(count);return count;
        }catch(IOException error){throw new HttpDataSourceException(error.getMessage(),error,spec,HttpDataSourceException.TYPE_READ);}
    }

    @Override public void close()throws HttpDataSourceException {
        IOException failure=null;
        try{if(input!=null)input.close();}catch(IOException error){failure=error;}
        finally{input=null;disconnect();if(started){started=false;transferEnded();}}
        if(failure!=null)throw new HttpDataSourceException(failure,spec,HttpDataSourceException.TYPE_CLOSE);
    }
    private void disconnect(){if(connection!=null){connection.disconnect();connection=null;}}
}
