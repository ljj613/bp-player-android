package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Small image loader for the native UI. There is no Glide/Coil in this project
 * (the build only pulls in media3 + guava), so this does the four things that
 * actually matter for a poster grid: a memory cache keyed by url, a bounded
 * disk cache so a re-entered home page paints last night's posters instantly,
 * a bounded thread pool, and tag-based cancellation so a recycled view never
 * shows the image of the item that used to live in that slot.
 */
final class ImgLoader {

    private static final LruCache<String, Bitmap> CACHE;
    private static final ExecutorService POOL;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Each ImageView remembers which url it asked for; a stale reply is dropped. */
    private static final int TAG_KEY = "imgloader_req".hashCode();

    private static final String DISK_DIR = "img-cache";
    private static final long DISK_LIMIT = 256L * 1024 * 1024;
    private static final long DISK_TRIM = 192L * 1024 * 1024;
    private static final AtomicInteger WRITES = new AtomicInteger();
    /** Keys currently being fetched, so a grid of the same poster issues one request. */
    private static final java.util.Set<String> INFLIGHT =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    static {
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        CACHE = new LruCache<String, Bitmap>(maxKb / 8) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount() / 1024; }
        };
        AtomicInteger n = new AtomicInteger();
        POOL = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "img-" + n.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    private ImgLoader() {}

    interface Cb { void ok(Bitmap b); void fail(); }

    /**
     * Identity of a cached image. The server rotates the access token and appends it to every
     * image URL, so keying on the full URL made every revisit a cache miss and re-downloaded
     * the whole poster grid. Key on the path + tag + requested width instead.
     */
    static String cacheKey(String url, int maxW) {
        if (url == null) return "";
        String path = url, query = "";
        int q = url.indexOf('?');
        if (q >= 0) { path = url.substring(0, q); query = url.substring(q + 1); }
        StringBuilder keep = new StringBuilder();
        for (String part : query.split("&")) {
            if (part.isEmpty()) continue;
            String lower = part.toLowerCase(Locale.ROOT);
            if (lower.startsWith("api_key") || lower.startsWith("token")
                    || lower.startsWith("playsessionid") || lower.startsWith("x-emby-token")) continue;
            if (keep.length() > 0) keep.append('&');
            keep.append(part);
        }
        return path + (keep.length() > 0 ? "?" + keep : "") + "#" + maxW;
    }

    static void load(String url, Map<String, String> headers, int maxW, ImageView into, Cb cb) {
        if (url == null || url.isEmpty()) { if (cb != null) cb.fail(); return; }
        String key = cacheKey(url, maxW);
        Bitmap hit = CACHE.get(key);
        if (hit != null) {
            into.setImageBitmap(hit);
            into.setTag(TAG_KEY, key);
            if (cb != null) cb.ok(hit);
            return;
        }
        into.setTag(TAG_KEY, key);
        final Context ctx = into.getContext().getApplicationContext();
        final String dedupeKey = key;
        if (!INFLIGHT.add(dedupeKey)) {
            // Same image is already downloading: wait briefly and reuse it instead of a second GET.
            MAIN.postDelayed(() -> load(url, headers, maxW, into, cb), 120);
            return;
        }
        POOL.execute(() -> {
            Bitmap bmp = null;
            File cached = diskFile(ctx, key);
            byte[] bytes = null;
            if (cached.exists()) {
                try { bytes = readFile(cached); } catch (Exception ignored) {}
                if (bytes != null && bytes.length > 0) {
                    bmp = decode(bytes, maxW);
                    if (bmp == null) { cached.delete(); bytes = null; }
                }
            }
            if (bmp == null) {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(15000);
                    if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
                        c.setRequestProperty(e.getKey(), e.getValue());
                    }
                    c.setRequestProperty("User-Agent",PlaybackUa.current());
                    c.setInstanceFollowRedirects(true);
                    InputStream in = c.getInputStream();
                    bytes = readAll(in, c.getContentLength());
                    bmp = decode(bytes, maxW);
                    if (bmp != null && bytes.length > 0) writeDisk(ctx, key, bytes);
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            final Bitmap out = bmp;
            if (out != null) CACHE.put(key, out);
            INFLIGHT.remove(dedupeKey);
            MAIN.post(() -> {
                Object tag = into.getTag(TAG_KEY);
                if (!key.equals(tag)) return;      // view was reused meanwhile
                if (out != null) {
                    into.setImageBitmap(out);
                    if (cb != null) cb.ok(out);
                } else if (cb != null) cb.fail();
            });
        });
    }

    static void load(String url, Map<String, String> headers, int maxW, ImageView into) {
        load(url, headers, maxW, into, null);
    }

    /** Download artwork is retained with the library even when the server account is removed. */
    static void loadLocal(File file,int maxW,ImageView into) {
        String key="local:"+file.getAbsolutePath()+"#"+maxW;
        into.setTag(TAG_KEY,key);
        Bitmap hit=CACHE.get(key);
        if(hit!=null){into.setImageBitmap(hit);return;}
        POOL.execute(()->{
            Bitmap bitmap=null;
            try{bitmap=decode(readFile(file),maxW);}catch(Exception ignored){}
            final Bitmap result=bitmap;
            if(result!=null)CACHE.put(key,result);
            MAIN.post(()->{if(key.equals(into.getTag(TAG_KEY))&&result!=null)into.setImageBitmap(result);});
        });
    }

    /** Decode downsampled: a 4K backdrop decoded full-size will blow the heap long before the cache limit matters. */
    private static Bitmap decode(byte[] data, int maxW) {
        if (data == null || data.length == 0) return null;
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, probe);
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sampleFor(probe.outWidth, maxW);
        opt.inPreferredConfig = (probe.outMimeType!=null&&(probe.outMimeType.contains("png")||probe.outMimeType.contains("webp")))
                ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        try { return BitmapFactory.decodeByteArray(data, 0, data.length, opt); } catch (Throwable t) { return null; }
    }

    private static int sampleFor(int w, int want) {
        if (want <= 0 || w <= 0) return 1;
        int s = 1;
        while (w / (s * 2) >= want) s *= 2;
        return s;
    }

    // ------------------------------------------------------------ disk cache

    private static File dir(Context c) {
        // filesDir, not cacheDir: the system may clear cacheDir at will, which is exactly why
        // posters were fetched again after every launch.
        File d = new File(c.getFilesDir(), DISK_DIR);
        if (!d.exists()) {
            d.mkdirs();
            // Carry over anything the old cacheDir-based version already downloaded.
            File legacy = new File(c.getCacheDir(), DISK_DIR);
            File[] old = legacy.listFiles();
            if (old != null) for (File f : old) {
                try { if (!new File(d, f.getName()).exists()) f.renameTo(new File(d, f.getName())); }
                catch (Throwable ignored) {}
            }
        }
        return d;
    }

    private static File diskFile(Context c, String key) {
        return new File(dir(c), Util.md5(key) + ".img");
    }

    private static void writeDisk(Context c, String key, byte[] bytes) {
        File target = diskFile(c, key), tmp = new File(target.getPath() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(bytes);
            out.flush();
            out.close();
            out = null;
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target); }
        } catch (Throwable ignored) {
        } finally {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            if (tmp.exists()) tmp.delete();
        }
        if (WRITES.incrementAndGet() % 24 == 0) trim(c);
    }

    /** Oldest-first trim; runs rarely and only walks the cache directory. */
    private static void trim(Context c) {
        try {
            File[] files = dir(c).listFiles();
            if (files == null) return;
            long total = 0L;
            for (File f : files) total += f.length();
            if (total <= DISK_LIMIT) return;
            java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File f : files) {
                if (total <= DISK_TRIM) break;
                long len = f.length();
                if (f.delete()) total -= len;
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] readFile(File f) throws java.io.IOException {
        long len = f.length();
        if (len <= 0 || len > 24L * 1024 * 1024) return null;
        byte[] buf = new byte[(int) len];
        FileInputStream in = new FileInputStream(f);
        try {
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            if (off != buf.length) return null;
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
        return buf;
    }

    private static byte[] readAll(InputStream in, int hint) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(hint > 0 ? hint : 65536);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    /** Public entry for the periodic sweep: trims the disk cache to its keep line. */
    static void sweep(Context c) { trim(c); }

    static void clear(Context c) {
        CACHE.evictAll();
        try {
            File[] files = dir(c).listFiles();
            if (files != null) for (File f : files) f.delete();
        } catch (Throwable ignored) {}
    }
}
