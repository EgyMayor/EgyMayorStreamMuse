package com.egymayor.muse;

import java.util.ArrayList;
import java.util.List;

/** Plain data holders. No framework, no allocation-heavy patterns. */
final class Item {
    String id = "", name = "", img = "", cat = "", ext = "", url = "", acctId = "", acctName = "";
    int kind; // 0 live, 1 movie, 2 series, 3 episode
    int archiveDays; double rating; String year = "";
    String key() { return (acctId.length() > 0 ? acctId + ":" : "") + kind + ":" + id; }
}

final class Cat {
    String id = "", name = "";
    int count;
}

final class Account {
    String id = "", name = "My account", server = "", user = "", pass = "", m3u = "";
    boolean isM3u() { return m3u != null && m3u.length() > 0; }
    String base() {
        String s = server.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        return s;
    }
}

final class Catalogue {
    final List<Cat> liveCats = new ArrayList<>(), vodCats = new ArrayList<>(), serCats = new ArrayList<>();
    final List<Item> live = new ArrayList<>(), vod = new ArrayList<>(), series = new ArrayList<>();
    String status = "", expiry = "", connections = "";
}
