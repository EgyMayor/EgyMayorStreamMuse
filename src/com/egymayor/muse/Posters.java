package com.egymayor.muse;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Poster/logo loader: memory LRU, downsampled decode, 4-thread pool. */
final class Posters {
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(8 * 1024 * 1024) {
                @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    static volatile boolean paused;
    private static final java.util.Set<String> IN_FLIGHT =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static final java.util.Set<String> FAILED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    static void load(ImageView view, String url) {
        // Same poster already showing: keep it (clearing first was
        // the scroll flicker — every rebind blanked the thumb).
        if (url != null && url.equals(view.getTag())
                && view.getDrawable() != null) return;
        view.setTag(url);
        if (url == null || url.length() == 0) {
            view.setImageBitmap(null);
            return;
        }
        Bitmap hit = CACHE.get(url);
        if (hit != null) { view.setImageBitmap(hit); return; }
        view.setImageBitmap(null); // placeholder initial shows through
        if (paused || FAILED.contains(url)) return;
        if (!IN_FLIGHT.add(url)) return; // dedupe concurrent fetches
        POOL.submit(() -> {
            Bitmap bmp = fetch(url);
            IN_FLIGHT.remove(url);
            if (bmp == null) {
                if (FAILED.size() > 500) FAILED.clear();
                FAILED.add(url);
                return;
            }
            CACHE.put(url, bmp);
            UI.post(() -> { if (url.equals(view.getTag())) view.setImageBitmap(bmp); });
        });
    }

    private static Bitmap fetch(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "EgyMayorStreamMuse/0.1 (Android)");
            try (InputStream in = c.getInputStream()) {
                byte[] data = in.readAllBytes();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, o);
                int sample = 1;
                while (o.outWidth / (sample * 2) >= 160 && o.outHeight / (sample * 2) >= 160)
                    sample *= 2;
                o.inJustDecodeBounds = false;
                o.inSampleSize = sample;
                return BitmapFactory.decodeByteArray(data, 0, data.length, o);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
