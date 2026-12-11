package com.egymayor.muse;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** On-disk catalogue cache per account: instant startup, refresh in background. */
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
        try {
            JSONObject root = new JSONObject();
            root.put("expiry", c.expiry);
            root.put("liveCats", cats(c.liveCats));
            root.put("vodCats", cats(c.vodCats));
            root.put("serCats", cats(c.serCats));
            root.put("live", items(c.live));
            root.put("vod", items(c.vod));
            root.put("series", items(c.series));
            Files.write(file(acctId).toPath(),
                    root.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    Catalogue load(String acctId) {
        try {
            File f = file(acctId);
            if (!f.exists()) return null;
            JSONObject root = new JSONObject(new String(
                    Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            Catalogue c = new Catalogue();
            c.expiry = root.optString("expiry");
            readCats(root.optJSONArray("liveCats"), c.liveCats);
            readCats(root.optJSONArray("vodCats"), c.vodCats);
            readCats(root.optJSONArray("serCats"), c.serCats);
            readItems(root.optJSONArray("live"), c.live);
            readItems(root.optJSONArray("vod"), c.vod);
            readItems(root.optJSONArray("series"), c.series);
            return c.live.isEmpty() && c.vod.isEmpty() && c.series.isEmpty() ? null : c;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONArray cats(List<Cat> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Cat c : list) {
            JSONObject o = new JSONObject();
            o.put("id", c.id); o.put("name", c.name); o.put("count", c.count);
            a.put(o);
        }
        return a;
    }

    private static JSONArray items(List<Item> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Item it : list) {
            JSONObject o = new JSONObject();
            o.put("id", it.id); o.put("name", it.name); o.put("img", it.img);
            o.put("cat", it.cat); o.put("ext", it.ext); o.put("url", it.url);
            o.put("kind", it.kind); o.put("arc", it.archiveDays);
            o.put("rating", it.rating);
            a.put(o);
        }
        return a;
    }

    private static void readCats(JSONArray a, List<Cat> out) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Cat c = new Cat();
            c.id = o.optString("id"); c.name = o.optString("name");
            c.count = o.optInt("count");
            out.add(c);
        }
    }

    private static void readItems(JSONArray a, List<Item> out) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Item it = new Item();
            it.id = o.optString("id"); it.name = o.optString("name");
            it.img = o.optString("img"); it.cat = o.optString("cat");
            it.ext = o.optString("ext"); it.url = o.optString("url");
            it.kind = o.optInt("kind"); it.archiveDays = o.optInt("arc");
            it.rating = o.optDouble("rating");
            out.add(it);
        }
    }
}
