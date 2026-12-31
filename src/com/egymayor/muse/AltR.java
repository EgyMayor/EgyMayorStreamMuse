package com.egymayor.muse;

import java.util.concurrent.ConcurrentHashMap;

/** Alt-engine R$string IDs: alt res/ is dropped (duplicate
 *  exo_* strings fail aapt2 link beside current Media3),
 *  so ExoPlayer2 R class copies the IDs
 *  aapt assigned to current Media3's identical strings.
 *  Reflection by field name: proguard-rules.pro keeps this
 *  class and androidx.media3.exoplayer.R$string unshrunk
 *  and unrenamed, and build.sh gates both names in the dex.
 *  IDs are cached: R stub static init reads ~10 fields. */
public final class AltR {
    private static final ConcurrentHashMap<String, Integer> CACHE =
            new ConcurrentHashMap<>();

    private AltR() { }

    public static int id(String name) {
        Integer hit = CACHE.get(name);
        if (hit != null) return hit;
        int value = 0;
        try {
            value = Class.forName(
                    "androidx.media3.exoplayer.R$string")
                    .getField(name).getInt(null);
        } catch (Throwable t) {
            value = 0;
        }
        CACHE.put(name, value);
        return value;
    }
}
