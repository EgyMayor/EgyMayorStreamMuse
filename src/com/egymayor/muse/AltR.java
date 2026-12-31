package com.egymayor.muse;

/** Alt-engine R$string IDs: alt res/ is dropped (duplicate
 *  exo_* strings fail aapt2 link beside current Media3),
 *  so ExoPlayer2 R class copies the IDs
 *  aapt assigned to current Media3's identical strings. */
public final class AltR {
    private AltR() { }
    public static int id(String name) {
        try {
            return Class.forName(
                    "androidx.media3.exoplayer.R$string")
                    .getField(name).getInt(null);
        } catch (Throwable t) {
            return 0;
        }
    }
}
