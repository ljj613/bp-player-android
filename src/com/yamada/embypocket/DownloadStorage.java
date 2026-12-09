package com.yamada.embypocket;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.util.AtomicFile;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Stable storage ids let old downloads keep their location when only new downloads move. */
final class DownloadStorage {
    static final String LEGACY="legacy";
    private static final String MEDIA=".bp-player-media";
    private final AtomicFile index;
    private final AtomicFile pending;
    private final File defaultRoot;
    private File root;
    private String current=LEGACY;
    private Map<String,File> buckets=new LinkedHashMap<>();

    DownloadStorage(Context context){
        File external=context.getExternalFilesDir(null);
        defaultRoot=canonical(external==null?context.getFilesDir():external);
        root=defaultRoot;buckets.put(LEGACY,new File(defaultRoot,"playback-downloads"));
        index=new AtomicFile(new File(context.getNoBackupFilesDir(),"download-storage.json"));
        pending=new AtomicFile(new File(context.getNoBackupFilesDir(),"download-storage-move.json"));
        try{
            JSONObject saved=new JSONObject(new String(index.readFully(),StandardCharsets.UTF_8));
            File selected=new File(saved.getString("root")).getCanonicalFile();
            String id=saved.getString("current");JSONObject paths=saved.getJSONObject("buckets");
            Map<String,File> restored=new LinkedHashMap<>();
            for(java.util.Iterator<String> keys=paths.keys();keys.hasNext();){String key=keys.next();restored.put(key,new File(paths.getString(key)).getCanonicalFile());}
            if(!restored.containsKey(id)||!restored.containsKey(LEGACY))throw new IOException();
            root=selected;current=id;buckets=restored;
        }catch(Exception ignored){}
    }

    private static File canonical(File file){try{return file.getCanonicalFile();}catch(IOException error){return file.getAbsoluteFile();}}
    synchronized File root(){return root;}
    File defaultRoot(){return defaultRoot;}
    synchronized String current(){return current;}
    synchronized File directory(String id)throws IOException{
        File directory=buckets.get(id==null||id.isEmpty()?LEGACY:id);
        if(directory==null)throw new IOException("无法找到这项下载的保存位置");return directory;
    }
    synchronized Map<String,File> directories(){return new LinkedHashMap<>(buckets);}
    synchronized void recover(){
        try{
            JSONObject journal=new JSONObject(new String(pending.readFully(),StandardCharsets.UTF_8));
            File media=new File(new File(journal.getString("root")).getCanonicalFile(),MEDIA).getCanonicalFile();
            JSONArray rows=journal.getJSONArray("copies");SetView registered=new SetView(buckets.values());
            boolean committed=true;
            for(int i=0;i<rows.length();i++)committed&=registered.contains(new File(rows.getJSONObject(i).getString("target")));
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);File target=new File(row.getString("target")).getCanonicalFile(),source=new File(row.getString("source")).getCanonicalFile();
                if(!target.getParentFile().equals(media)||!owned(target))throw new IOException();
                if(committed){if(!registered.contains(source)&&owned(source))deleteTree(source,source);}
                else if(!registered.contains(target))deleteTree(target,target);
            }
            pending.delete();
        }catch(Exception ignored){}
    }
    private final class SetView{
        final java.util.Set<String> paths=new java.util.HashSet<>();
        SetView(java.util.Collection<File> files){for(File file:files)paths.add(canonical(file).getPath());}
        boolean contains(File file){return paths.contains(canonical(file).getPath());}
    }
    private boolean owned(File directory)throws IOException{
        directory=directory.getCanonicalFile();
        if(directory.equals(new File(defaultRoot,"playback-downloads").getCanonicalFile()))return true;
        File parent=directory.getParentFile();String name=directory.getName();
        return parent!=null&&MEDIA.equals(parent.getName())&&(name.equals(LEGACY)||name.matches("[a-f0-9-]{36}")||name.matches("(?:legacy|[a-f0-9-]{36})-[a-f0-9-]{36}"));
    }
    static boolean inside(File file,File parent)throws IOException{
        String child=file.getCanonicalPath(),base=parent.getCanonicalPath();return child.equals(base)||child.startsWith(base+File.separator);
    }
    static boolean privateLocation(Context context,File selected)throws IOException{
        if(inside(selected,context.getFilesDir())||inside(selected,context.getNoBackupFilesDir()))return true;
        for(File external:context.getExternalFilesDirs(null))if(external!=null&&inside(selected,external))return true;
        return false;
    }
    static boolean needsStoragePermission(Context context,File selected)throws IOException{
        if(privateLocation(context,selected))return false;
        if(Build.VERSION.SDK_INT>=30)return !Environment.isExternalStorageManager();
        return context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    static File localFolder(Uri uri)throws IOException{
        if(uri==null||!"com.android.externalstorage.documents".equals(uri.getAuthority()))throw new IOException("请选择本机或 SD 卡上的文件夹");
        String id=android.provider.DocumentsContract.getTreeDocumentId(uri);int colon=id.indexOf(':');
        if(colon<0)throw new IOException("无法读取所选文件夹，请输入路径");
        String volume=id.substring(0,colon),relative=id.substring(colon+1);
        File base="primary".equalsIgnoreCase(volume)?Environment.getExternalStorageDirectory():new File("/storage",volume);
        File folder=new File(base,relative).getCanonicalFile();
        if(!inside(folder,base))throw new IOException("所选文件夹路径无效");return folder;
    }

    private File validate(File selected)throws IOException{
        if(!selected.isAbsolute())throw new IOException("请输入完整的下载路径");
        selected=selected.getCanonicalFile();
        for(File cache:directories().values())if(inside(selected,cache))throw new IOException("请选择下载内容文件夹之外的位置");
        if(selected.exists()&&!selected.isDirectory())throw new IOException("所选位置不是文件夹");
        if(!selected.isDirectory()&&!selected.mkdirs())throw new IOException("无法创建文件夹，请检查访问权限");
        File media=new File(selected,MEDIA).getCanonicalFile();
        if(!inside(media,selected)||media.equals(selected))throw new IOException("下载位置无效");
        if(!media.isDirectory()&&!media.mkdirs())throw new IOException("无法写入所选文件夹，请检查访问权限");
        File probe=File.createTempFile(".write-check-",".tmp",media);
        try(FileOutputStream out=new FileOutputStream(probe)){out.write(1);out.getFD().sync();}
        finally{probe.delete();}
        return selected;
    }
    synchronized void select(File selected)throws IOException{
        selected=validate(selected);if(selected.equals(root))return;
        String id=UUID.randomUUID().toString();Map<String,File> next=new LinkedHashMap<>(buckets);
        next.put(id,new File(new File(selected,MEDIA),id));write(selected,id,next);
    }

    Plan plan(File selected)throws IOException{
        selected=validate(selected);Map<String,File> old=directories(),next=new LinkedHashMap<>();
        List<Copy> copies=new ArrayList<>();File media=new File(selected,MEDIA);long bytes=0;
        for(Map.Entry<String,File> entry:old.entrySet()){
            File source=entry.getValue();
            if(inside(source,media)){next.put(entry.getKey(),source);continue;}
            File target=new File(media,entry.getKey()+"-"+UUID.randomUUID());
            if(inside(target,source)||inside(source,target))throw new IOException("新位置不能位于正在使用的下载内容文件夹内");
            List<File> files=new ArrayList<>();collect(source,source,files);long size=0;
            for(File file:files)size+=file.length();bytes+=size;
            copies.add(new Copy(entry.getKey(),source,target,files,size));next.put(entry.getKey(),target);
        }
        if(bytes>0&&media.getUsableSpace()<bytes+64L*1024*1024)throw new IOException("新位置空间不足，已有下载会保留在原处");
        return new Plan(selected,current(),old,next,copies,bytes);
    }
    private static void collect(File root,File directory,List<File> files)throws IOException{
        if(!directory.exists())return;
        if(!inside(directory,root))throw new IOException("下载文件夹包含无效链接");
        File[] children=directory.listFiles();if(children==null)throw new IOException("无法读取原下载位置，请检查访问权限");
        for(File child:children){
            if(java.nio.file.Files.isSymbolicLink(child.toPath())||!inside(child,root))throw new IOException("下载文件夹包含无效链接");
            if(child.isDirectory())collect(root,child,files);else if(child.isFile())files.add(child);else throw new IOException("无法读取下载内容");
        }
    }

    interface Progress{void update(long done,long total);}
    static final class Copy{
        final String id;final File source,target;final List<File> files;final long bytes;
        Copy(String id,File source,File target,List<File> files,long bytes){this.id=id;this.source=source;this.target=target;this.files=files;this.bytes=bytes;}
    }
    final class Plan{
        final File root;final String current;final Map<String,File> old,next;final List<Copy> copies;final long bytes;
        private boolean committed;
        Plan(File root,String current,Map<String,File> old,Map<String,File> next,List<Copy> copies,long bytes){
            this.root=root;this.current=current;this.old=old;this.next=next;this.copies=copies;this.bytes=bytes;
        }
        void copy(Progress progress)throws IOException{
            record();
            long done=0;byte[] buffer=new byte[256*1024];
            for(Copy copy:copies){
                if(copy.target.exists())throw new IOException("目标下载文件夹已存在，请重试");
                if(!copy.target.mkdirs())throw new IOException("无法创建新的下载内容文件夹");
                for(File source:copy.files){
                    String relative=source.getAbsolutePath().substring(copy.source.getAbsolutePath().length()+1);
                    File target=new File(copy.target,relative);
                    if(!inside(target,copy.target))throw new IOException("下载内容路径无效");
                    File parent=target.getParentFile();if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("无法创建目标文件夹");
                    MessageDigest expected=sha256();long length=0;
                    try(FileInputStream in=new FileInputStream(source);FileOutputStream out=new FileOutputStream(target)){
                        int count;while((count=in.read(buffer))!=-1){out.write(buffer,0,count);expected.update(buffer,0,count);length+=count;done+=count;progress.update(done,bytes*2);}
                        out.getFD().sync();
                    }
                    if(length!=source.length()||length!=target.length())throw new IOException("下载内容复制不完整，原文件已保留");
                    MessageDigest actual=sha256();
                    try(FileInputStream in=new FileInputStream(target)){int count;while((count=in.read(buffer))!=-1){actual.update(buffer,0,count);done+=count;progress.update(done,bytes*2);}}
                    if(!MessageDigest.isEqual(expected.digest(),actual.digest()))throw new IOException("下载内容校验失败，原文件已保留");
                    target.setLastModified(source.lastModified());
                }
            }
        }
        void commit()throws IOException{synchronized(DownloadStorage.this){write(root,current,next);committed=true;}}
        void rollback(){
            if(committed)return;boolean clean=true;
            for(Copy copy:copies)try{deleteTree(copy.target,copy.target);}catch(IOException ignored){clean=false;}
            if(clean)pending.delete();
        }
        void cleanSources(){
            if(!committed)return;boolean clean=true;
            for(Copy copy:copies)try{deleteTree(copy.source,copy.source);}catch(IOException ignored){clean=false;}
            if(clean)pending.delete();
        }
        private void record()throws IOException{
            FileOutputStream out=null;
            try{
                JSONArray rows=new JSONArray();for(Copy copy:copies)rows.put(new JSONObject().put("source",copy.source.getAbsolutePath()).put("target",copy.target.getAbsolutePath()));
                JSONObject journal=new JSONObject().put("root",root.getAbsolutePath()).put("copies",rows);
                out=pending.startWrite();out.write(journal.toString().getBytes(StandardCharsets.UTF_8));pending.finishWrite(out);
            }catch(Exception error){if(out!=null)pending.failWrite(out);throw new IOException("无法准备移动任务，原位置已保留",error);}
        }
    }
    private static MessageDigest sha256(){try{return MessageDigest.getInstance("SHA-256");}catch(Exception impossible){throw new IllegalStateException(impossible);}}
    private static void deleteTree(File root,File file)throws IOException{
        if(!file.exists())return;if(!inside(file,root))throw new IOException("目录校验失败");
        if(file.isDirectory()){File[] children=file.listFiles();if(children==null)throw new IOException("无法读取目录");for(File child:children)deleteTree(root,child);}
        if(!file.delete())throw new IOException("无法清理旧下载位置");
    }
    private void write(File selected,String id,Map<String,File> paths)throws IOException{
        FileOutputStream out=null;
        try{
            JSONObject locations=new JSONObject();for(Map.Entry<String,File> entry:paths.entrySet())locations.put(entry.getKey(),entry.getValue().getAbsolutePath());
            JSONObject state=new JSONObject().put("root",selected.getAbsolutePath()).put("current",id).put("buckets",locations);
            out=index.startWrite();out.write(state.toString().getBytes(StandardCharsets.UTF_8));index.finishWrite(out);
            root=selected;current=id;buckets=new LinkedHashMap<>(paths);
        }catch(Exception error){if(out!=null)index.failWrite(out);throw new IOException("无法保存下载位置，原位置已保留",error);}
    }
}
