package com.egymayor.muse;

/** Plain data holders. No framework, no allocation-heavy patterns. */
final class Item {
    String id = "", name = "", img = "", cat = "", ext = "", url = "", acctId = "", acctName = "";
    int kind; // 0 live, 1 movie, 2 series, 3 episode
    int archiveDays; double rating; String year = ""; long seq = -1; // catalogue order, keyset paging
    private String keyCache, keyAcct, keyId;
    private int keyKind = -1;
    /** Cached: key() is called several times per row bind
     *  (favs/watched/dead/resume) and concat allocated each time.
     *  Validated against the identity fields, so a mutated item
     *  can never return a stale key. */
    String key() {
        if (keyCache != null && keyKind == kind
                && keyAcct.equals(acctId) && keyId.equals(id))
            return keyCache;
        keyAcct = acctId; keyId = id; keyKind = kind;
        keyCache = (acctId.length() > 0 ? acctId + ":" : "")
                + kind + ":" + id;
        return keyCache;
    }
}

final class Cat {
    String id = "", name = "", parent = ""; // parent = raw parent category id (sub-categories)
    String norm; // SearchIndex.normalize(name), cached: category
                 // search re-normalised every name per keystroke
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

