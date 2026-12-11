package com.egymayor.muse;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonWriter;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * On-disk catalogue cache per account, streamed (JsonReader/JsonWriter)
 * so a 50k-item catalogue never becomes a DOM tree in memory.
 * Compact array rows: [id,name,img,cat,ext,url,kind,archive,rating]
 */
final class Cache {
    private final File dir;

    Cache(Context ctx) {
        dir = new File(ctx.getFilesDir(), "catalogue");
        dir.mkdirs();
    }

    private File file(String acctId) {
        return new File(dir, acctId.replaceAll("[^A-Za-z0-9_-]", "_") + ".json");
    }

    void save(String acctId, Catalogue c) {
        File tmp = new File(dir, "tmp-" + acctId.hashCode() + ".json");
        try (JsonWriter w = new JsonWriter(new OutputStreamWriter(
                new BufferedOutputStream(new FileOutputStream(tmp)), StandardCharsets.UTF_8))) {
            w.beginObject();
            w.name("expiry").value(c.expiry);
            writeCats(w, "liveCats", c.liveCats);
            writeCats(w, "vodCats", c.vodCats);
            writeCats(w, "serCats", c.serCats);
            writeItems(w, "live", c.live);
            writeItems(w, "vod", c.vod);
            writeItems(w, "series", c.series);
            w.endObject();
            w.flush();
            if (!tmp.renameTo(file(acctId))) {
                java.nio.file.Files.copy(tmp.toPath(), file(acctId).toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                tmp.delete();
            }
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    Catalogue load(String acctId) {
        File f = file(acctId);
        if (!f.exists()) return null;
        Catalogue c = new Catalogue();
        try (JsonReader r = new JsonReader(new InputStreamReader(
                new BufferedInputStream(new FileInputStream(f)), StandardCharsets.UTF_8))) {
            r.beginObject();
            while (r.hasNext()) {
                switch (r.nextName()) {
                    case "expiry": c.expiry = str(r); break;
                    case "liveCats": readCats(r, c.liveCats); break;
                    case "vodCats": readCats(r, c.vodCats); break;
                    case "serCats": readCats(r, c.serCats); break;
                    case "live": readItems(r, c.live); break;
                    case "vod": readItems(r, c.vod); break;
                    case "series": readItems(r, c.series); break;
                    default: r.skipValue();
                }
            }
            r.endObject();
        } catch (Exception e) {
            return null;
        }
        return c.live.isEmpty() && c.vod.isEmpty() && c.series.isEmpty() ? null : c;
    }

    private static String str(JsonReader r) throws Exception {
        if (r.peek() == android.util.JsonToken.NULL) { r.nextNull(); return ""; }
        return r.nextString();
    }

    private static void writeCats(JsonWriter w, String name, List<Cat> list) throws Exception {
        w.name(name).beginArray();
        for (Cat c : list) {
            w.beginArray().value(c.id).value(c.name).value(c.count).endArray();
        }
        w.endArray();
    }

    private static void writeItems(JsonWriter w, String name, List<Item> list) throws Exception {
        w.name(name).beginArray();
        for (Item it : list) {
            w.beginArray()
                    .value(it.id).value(it.name).value(it.img).value(it.cat)
                    .value(it.ext).value(it.url).value(it.kind)
                    .value(it.archiveDays).value(it.rating)
                    .endArray();
        }
        w.endArray();
    }

    private static void readCats(JsonReader r, List<Cat> out) throws Exception {
        r.beginArray();
        while (r.hasNext()) {
            Cat c = new Cat();
            r.beginArray();
            c.id = str(r); c.name = str(r); c.count = r.nextInt();
            r.endArray();
            out.add(c);
        }
        r.endArray();
    }

    private static void readItems(JsonReader r, List<Item> out) throws Exception {
        r.beginArray();
        while (r.hasNext()) {
            Item it = new Item();
            r.beginArray();
            it.id = str(r); it.name = str(r); it.img = str(r); it.cat = str(r);
            it.ext = str(r); it.url = str(r); it.kind = r.nextInt();
            it.archiveDays = r.nextInt(); it.rating = r.nextDouble();
            r.endArray();
            out.add(it);
        }
        r.endArray();
    }
}
