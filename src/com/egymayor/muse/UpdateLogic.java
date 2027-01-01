package com.egymayor.muse;

/**
 * Pure update-decision logic (no Android), unit-tested by LogicTest.
 *
 * Reliability rules learned from the v0.9.10 -> v0.9.11 miss: the app
 * was already running when the new version was published, the check
 * only ran on cold launch, and a manual check could silently agree
 * with a stale CDN copy. So: re-check on resume when the last check
 * is old, cache-bust every fetch, and never let a stale (older)
 * version file erase a newer version that is already known.
 */
final class UpdateLogic {
    private UpdateLogic() { }

    /** Resume re-check threshold: 15 minutes. */
    static final long RESUME_RECHECK_MS = 15L * 60 * 1000;

    /**
     * Is the remote build newer than the installed one?
     * versionCode is authoritative; versionName is only a fallback
     * when the version file carries no usable code. A remote code
     * lower than installed is never an update (no downgrades), even
     * if its name looks bigger. A higher code carrying an OLDER
     * name is inconsistent/mixed metadata (e.g. a dev code paired
     * with the stable name, Ahmed v0.9.174 offered Required
     * v0.9.162) and is never an update either: code and name must
     * agree the offer is ahead. Same name with a higher code (a
     * re-release) still counts.
     */
    static boolean isNewer(int remoteCode, String remoteName,
                           int currentCode, String currentName) {
        if (remoteCode > 0) {
            if (remoteCode <= currentCode) return false;
            return remoteName == null || remoteName.isEmpty()
                    || currentName == null || currentName.isEmpty()
                    || compareNames(remoteName, currentName) >= 0;
        }
        return compareNames(remoteName, currentName) > 0;
    }

    /** Numeric dotted-name compare: 0.9.11 > 0.9.9, 0.9.10 > 0.9.9. */
    static int compareNames(String a, String b) {
        int[] x = parts(a), y = parts(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xv = i < x.length ? x[i] : 0;
            int yv = i < y.length ? y[i] : 0;
            if (xv != yv) return xv < yv ? -1 : 1;
        }
        return 0;
    }

    private static int[] parts(String name) {
        if (name == null) return new int[0];
        String s = name.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        if (s.isEmpty()) return new int[0];
        String[] tok = s.split("\\.");
        int[] out = new int[tok.length];
        for (int i = 0; i < tok.length; i++) {
            String t = tok[i].replaceAll("[^0-9].*$", "");
            try { out[i] = t.isEmpty() ? 0 : Integer.parseInt(t); }
            catch (NumberFormatException e) { out[i] = 0; }
        }
        return out;
    }

    /** Unique cache-busting URL for one fetch attempt. */
    static String cacheBusted(String base, long nowMs, int attempt) {
        String sep = base.contains("?") ? "&" : "?";
        return base + sep + "t=" + nowMs + "&r=" + attempt;
    }

    /**
     * Should onResume start a fresh check? Yes when no check has run
     * yet in this install/session record, or the last one is older
     * than the threshold. A clock that jumped backwards also counts
     * as stale (the recorded time cannot be trusted).
     */
    static boolean shouldRecheckOnResume(long lastCheckMs, long nowMs) {
        if (lastCheckMs <= 0) return true;
        long age = nowMs - lastCheckMs;
        return age < 0 || age >= RESUME_RECHECK_MS;
    }

    /** Backoff before retry attempt n (1-based retry index). */
    static long retryDelayMs(int retryIndex) {
        if (retryIndex <= 1) return 2000;
        if (retryIndex == 2) return 5000;
        return 12000;
    }

    /** Total fetch attempts: launch/manual both retry transient errors. */
    static int maxAttempts(boolean manual) {
        return manual ? 3 : 3;
    }

    /** Total APK download attempts. A TLS reset / dropped
     *  connection mid-download (GitHub -> release-assets
     *  redirect chain) resumes the .part on the next
     *  attempt instead of failing the whole update on
     *  the first reset (Ahmed v0.9.169 -> v0.9.170:
     *  "Secure connection failed", Retry same). */
    static int downloadAttempts() { return 5; }

    /** Which address attempt n (1-based) uses: primary,
     *  alternate, primary... so a host whose TLS path is
     *  reset/blocked on this network is left for the
     *  alternate on the very next attempt, and vice
     *  versa. No alternate = always primary. */
    static String downloadUrlForAttempt(String primary,
                                        String alt, int attempt) {
        if (alt == null || alt.isEmpty() || alt.equals(primary))
            return primary;
        return attempt % 2 == 0 ? alt : primary;
    }

    /** Is this download failure worth an automatic
     *  resume-retry? Transient network/TLS resets yes;
     *  certificate validation (wrong date, untrusted
     *  anchor), HTTP 4xx, oversize and storage no --
     *  those cannot heal in seconds and must surface. */
    static boolean downloadRetryable(String className,
                                     String message) {
        String cls = className == null ? "" : className;
        String m = message == null ? "" : message;
        String lm = m.toLowerCase(java.util.Locale.US);
        if (lm.contains("certpath") || lm.contains("trust anchor")
                || lm.contains("certificate expired")
                || lm.contains("certificate not yet valid")
                || lm.contains("not yet valid")
                || lm.contains("unable to find valid certification"))
            return false;
        if (m.startsWith("Server answered HTTP ")) {
            try {
                int code = Integer.parseInt(
                        m.substring("Server answered HTTP ".length())
                                .trim());
                return code >= 500;
            } catch (Exception e) { return false; }
        }
        if (lm.startsWith("download incomplete")
                || lm.startsWith("download was corrupt")
                || lm.contains("wrong resume range"))
            return true;
        // Network/TLS transport failures, by class.
        return cls.contains("SSL") || cls.contains("Socket")
                || cls.contains("UnknownHost")
                || cls.contains("ConnectException")
                || cls.contains("EOFException")
                || cls.contains("InterruptedIOException")
                || cls.contains("ProtocolException")
                || lm.contains("connection reset")
                || lm.contains("broken pipe")
                || lm.contains("timed out");
    }

    /** TLS protocols to enable from a socket's supported
     *  list: 1.2 and 1.3 only. GitHub requires TLS 1.2+;
     *  old Android (API 21-25) may not enable 1.2 by
     *  default, which fails the handshake before any
     *  byte. Verification itself is untouched. */
    static String[] tlsProtocols(String[] supported) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (supported != null) for (String p : supported)
            if ("TLSv1.3".equals(p) || "TLSv1.2".equals(p))
                out.add(p);
        return out.toArray(new String[0]);
    }

    /**
     * A fetched version file may clear the persisted "known update"
     * only when it is at least as new as the known one. An older
     * file is a stale CDN copy and must not unblock the old version.
     */
    static boolean mayClearKnown(int fetchedCode, int knownCode) {
        return knownCode <= 0 || fetchedCode >= knownCode;
    }

    /** One-click flow (other app): Update now -> download % ->
     *  verify -> Android Install prompt, with no extra in-app click.
     *  A button is offered again only after an error/cancel. */
    static boolean autoInstallAfterVerify(boolean verifyOk, boolean hasError) {
        return verifyOk && !hasError;
    }

    static String versionLine(String have, String required) {
        return "You have v" + have + "  ·  Required v" + required;
    }

    // ---- dev / stable channels ----
    // Stable is forced and automatic. Dev is manual-only and
    // optional: it never blocks, and installing it only marks
    // the channel; the next stable build at or past it (or any
    // newer stable, which is forced) returns the box to Stable.

    static final String CHANNEL_STABLE = "stable";
    static final String CHANNEL_DEV = "dev";

    static String normalizeChannel(String channel) {
        return channel != null
                && CHANNEL_DEV.equalsIgnoreCase(channel.trim())
                ? CHANNEL_DEV : CHANNEL_STABLE;
    }

    /** A build is Dev only when the persisted dev code is
     *  exactly the installed code: a confirmed-but-cancelled
     *  dev install (code still ahead) and a later stable
     *  install (code moved past it) both read Stable. */
    static boolean isDevBuild(String channel, int devCode,
                              int currentCode) {
        return CHANNEL_DEV.equals(normalizeChannel(channel))
                && devCode > 0 && devCode == currentCode;
    }

    static String channelLabel(String channel, int devCode,
                               int currentCode) {
        return isDevBuild(channel, devCode, currentCode)
                ? "Dev" : "Stable";
    }

    /** Stable clears the dev marker when it is newer than the
     *  installed build (forced stable supersedes dev/pending
     *  dev), or when stable has caught up to the installed
     *  dev build (fetched >= current and dev == current).
     *  An older stable file never clears a dev build. */
    static boolean stableClearsDev(boolean stableNewerThanCurrent,
                                   int fetchedCode, String fetchedName,
                                   int devCode, int currentCode,
                                   String currentName) {
        if (devCode <= 0) return false;
        if (stableNewerThanCurrent) return true;
        boolean fetchedAtLeastCurrent = fetchedCode > 0
                ? fetchedCode >= currentCode
                : compareNames(fetchedName, currentName) >= 0;
        return fetchedAtLeastCurrent && devCode == currentCode;
    }

    static String versionLine(String have, String offered,
                              boolean dev) {
        return dev ? "You have v" + have + "  ·  Dev v" + offered
                : versionLine(have, offered);
    }

    /**
     * Fallback installer choice: pin ACTION_VIEW to ONE package so
     * Android never shows the "Open with / Just once / Always"
     * chooser. Prefer the platform/Google package installer; else
     * the first handler; null when there is none. The primary route
     * is the PackageInstaller session API, which has no chooser at
     * all — this is only for boxes with a broken session API.
     */
    static String preferredInstaller(java.util.List<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return null;
        String[] known = {"com.android.packageinstaller",
                "com.google.android.packageinstaller",
                "com.android.packageinstaller2"};
        for (String k : known) if (pkgs.contains(k)) return k;
        for (String p : pkgs) if (p != null && p.contains("packageinstaller")) return p;
        return pkgs.get(0);
    }


    // ---- shared pure helpers (audit fixes; no Android) ----
    // Api/Servers/Updater delegate here so LogicTest can
    // prove the security/privacy decisions on the JVM.

    private static java.net.URL parseUrl(String s) {
        if (s == null) return null;
        try { return new java.net.URL(s.trim()); }
        catch (Exception e) { return null; }
    }

    private static String normHost(String h) {
        if (h == null) return "";
        h = h.trim().toLowerCase(java.util.Locale.US);
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }

    /**
     * Redirect gate. Credential-bearing URLs (Xtream
     * player_api.php?username&password, M3U playlist URLs
     * that may embed credentials, auth probes) may only
     * redirect within the SAME host: a cross-host hop
     * would hand the credentials to whoever the panel (or
     * a hijacked panel) points at. Stream URLs carry no
     * reusable credential in the request we make and
     * panels really do 302 them cross-host to a token
     * host, so non-credential hops may cross hosts.
     * Either way: http/https only, never https -> http.
     */
    static boolean redirectAllowed(String from, String to,
                                   boolean credentialBearing) {
        java.net.URL f = parseUrl(from), t = parseUrl(to);
        if (f == null || t == null) return false;
        String fp = f.getProtocol(), tp = t.getProtocol();
        boolean protoOk = fp.equalsIgnoreCase(tp)
                || ("http".equalsIgnoreCase(fp)
                        && "https".equalsIgnoreCase(tp));
        if (!protoOk) return false;
        if (!"http".equalsIgnoreCase(tp)
                && !"https".equalsIgnoreCase(tp)) return false;
        String th = normHost(t.getHost());
        if (th.isEmpty()) return false;
        if (credentialBearing
                && !th.equals(normHost(f.getHost()))) return false;
        return true;
    }

    /** True when the URL itself carries credentials
     *  (userinfo, or username/password query keys). */
    static boolean urlCarriesCredentials(String url) {
        java.net.URL u = parseUrl(url);
        if (u == null) return false;
        if (u.getUserInfo() != null
                && !u.getUserInfo().isEmpty()) return true;
        String q = u.getQuery();
        if (q == null) return false;
        String lq = q.toLowerCase(java.util.Locale.US);
        return lq.contains("username=") || lq.contains("password=")
                || lq.contains("user=") || lq.contains("pass=");
    }

    /** Percent-encode one URL path segment (UTF-8).
     *  URLEncoder is form encoding: space -> '+', which
     *  in a path segment is a literal plus, so a password
     *  with a space authenticated as a different one. */
    static String encPathSegment(String s) {
        if (s == null) return "";
        boolean clean = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '.'
                    || c == '_' || c == '~')) { clean = false; break; }
        }
        if (clean) return s;
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (byte b : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            int v = b & 0xFF;
            char c = (char) v;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '.'
                    || c == '_' || c == '~') sb.append(c);
            else sb.append('%').append("0123456789ABCDEF".charAt(v >> 4))
                    .append("0123456789ABCDEF".charAt(v & 15));
        }
        return sb.toString();
    }

    /** Percent-decode as UTF-8 bytes: %D8%A7 is one Arabic
     *  letter, not two Latin-1 chars (byte-to-char broke
     *  non-ASCII local playlist filenames). '+' stays '+'
     *  (path, not form data); a stray '%' stays literal. */
    static String percentDecodeUtf8(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] b = String.valueOf(c).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8);
            out.write(b, 0, b.length);
        }
        return new String(out.toByteArray(),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Case-insensitive http/https/data scheme check:
     *  "HTTP://x/p.jpg" is already absolute; prepending a
     *  second scheme broke such poster URLs. */
    static boolean hasAbsoluteScheme(String s) {
        if (s == null) return false;
        String l = s.trim().toLowerCase(java.util.Locale.US);
        return l.startsWith("http://") || l.startsWith("https://")
                || l.startsWith("data:");
    }

    static boolean hasHttpScheme(String s) {
        if (s == null) return false;
        String l = s.trim().toLowerCase(java.util.Locale.US);
        return l.startsWith("http://") || l.startsWith("https://");
    }

    /**
     * Masked server display: middle masked, no scheme,
     * never path/query/userinfo (credentials live there).
     * Short first labels and IP literals reveal nothing;
     * a single-label host (localhost, a LAN name) reveals
     * nothing either. Default ports are hidden.
     */
    static String maskUrl(String url) {
        if (url == null) return "****";
        String s = url.trim();
        if (s.isEmpty()) return "****";
        java.net.URL u = parseUrl(hasHttpScheme(s) ? s : "http://" + s);
        if (u == null) return "****";
        String h = normHost(u.getHost());
        int port = u.getPort();
        boolean defaultPort = port < 0
                || ("http".equalsIgnoreCase(u.getProtocol()) && port == 80)
                || ("https".equalsIgnoreCase(u.getProtocol()) && port == 443);
        String portS = defaultPort ? "" : ":" + port;
        if (h.isEmpty()) return "****" + portS;
        if (h.matches("\\d{1,3}(\\.\\d{1,3}){3}") || h.contains(":"))
            return "****" + portS; // IPv4 / IPv6 literal
        int dot = h.lastIndexOf('.');
        if (dot <= 0) return "****" + portS; // single label
        String name = h.substring(0, dot);
        String tld = h.substring(dot);
        int firstDot = name.indexOf('.');
        String first = firstDot > 0 ? name.substring(0, firstDot) : name;
        String head = first.length() <= 3 ? ""
                : first.length() <= 6 ? first.substring(0, 1)
                : first.substring(0, 3);
        return head + "****" + tld + portS;
    }

    private static int effectivePort(java.net.URL u) {
        return u.getPort() >= 0 ? u.getPort() : u.getDefaultPort();
    }

    private static String normPath(String p) {
        if (p == null || p.isEmpty()) return "/";
        while (p.length() > 1 && p.endsWith("/"))
            p = p.substring(0, p.length() - 1);
        return p;
    }

    /**
     * Exact built-in server identity: same host, same
     * effective port, same path. Host-only matching could
     * claim a custom account (same host, other port/path,
     * possibly another panel) for a built-in group.
     * Scheme is ignored (http/https on the same endpoint
     * is the same server); query/fragment are not part
     * of a server base.
     */
    static boolean sameServerUrl(String a, String b) {
        java.net.URL x = parseUrl(hasHttpScheme(a) ? a : "http://" + a);
        java.net.URL y = parseUrl(hasHttpScheme(b) ? b : "http://" + b);
        if (x == null || y == null) return false;
        String xh = normHost(x.getHost()), yh = normHost(y.getHost());
        return !xh.isEmpty() && xh.equals(yh)
                && effectivePort(x) == effectivePort(y)
                && normPath(x.getPath()).equals(normPath(y.getPath()));
    }


    /** A servers.enc URL is usable only as http(s) with a
     *  real host; anything else is dropped at parse. */
    static boolean usableServerUrl(String u) {
        if (!hasHttpScheme(u)) return false;
        java.net.URL x = parseUrl(u);
        return x != null && !normHost(x.getHost()).isEmpty();
    }

    /** Probe HTTP classification: 0 = read body (200),
     *  -1 = transient (one retry), -3 = permanent. */
    static int probeHttpClass(int code) {
        if (code == 200) return 0;
        return code == 408 || code == 429 || code >= 500 ? -1 : -3;
    }

    /** Probe auth classification from a 200 body:
     *  0 = active, -1 = no user_info (transient),
     *  -2 = inactive account, -3 = auth refused. */
    static int probeAuthClass(boolean hasUserInfo, boolean authOk,
                              String status) {
        if (!hasUserInfo) return -1;
        if (!authOk) return -3;
        if (status != null && !status.isEmpty()
                && !"Active".equalsIgnoreCase(status)) return -2;
        return 0;
    }

    /** 206 Content-Range must start exactly at the resume
     *  offset and, when the total is known, agree with the
     *  expected size. Missing/malformed is a mismatch. */
    static boolean rangeMatches(String header, long have,
                                long expectedSize) {
        if (header == null || have < 0) return false;
        try {
            String h = header.trim().toLowerCase(java.util.Locale.US);
            if (!h.startsWith("bytes ")) return false;
            String[] rangeTotal = h.substring(6).trim().split("/", -1);
            if (rangeTotal.length > 2) return false;
            String[] startEnd = rangeTotal[0].split("-", -1);
            if (startEnd.length != 2) return false;
            long start = Long.parseLong(startEnd[0].trim());
            long end = Long.parseLong(startEnd[1].trim());
            if (start != have || end < start) return false;
            if (rangeTotal.length == 2
                    && !"*".equals(rangeTotal[1].trim())) {
                long total = Long.parseLong(rangeTotal[1].trim());
                if (total <= end) return false;
                if (expectedSize > 0 && total != expectedSize)
                    return false;
            }
            return expectedSize <= 0 || end < expectedSize;
        } catch (Exception e) { return false; }
    }

    /** Update host allow-list. start = the first hop (the
     *  version/release endpoint); later hops are the APK
     *  download chain. Exact hosts only: no subdomains,
     *  no trailing-dot or lookalike hosts. */
    static boolean allowedUpdateHost(String host, boolean start) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(java.util.Locale.US);
        if (start) return h.equals("api.github.com")
                || h.equals("raw.githubusercontent.com")
                || h.equals("egymayor.github.io")
                || h.equals("github.com");
        return h.equals("raw.githubusercontent.com")
                || h.equals("egymayor.github.io")
                || h.equals("github.com")
                || h.equals("objects.githubusercontent.com")
                || h.equals("release-assets.githubusercontent.com");
    }

    /** Strict release tag -> version name, else null.
     *  Only our distribution-v<version> tags count. */
    static String releaseVersion(String tag) {
        if (tag == null || !tag.startsWith("distribution-v"))
            return null;
        String name = tag.substring("distribution-v".length());
        return name.matches("[0-9]+(\\.[0-9]+)+") ? name : null;
    }

    /** SHA-256 (64 hex) declared in a release body, else "". */
    static String releaseSha(String body) {
        if (body == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("SHA-256:\\s*([0-9a-fA-F]{64})").matcher(body);
        return m.find() ? m.group(1) : "";
    }

    /** The one asset that may be offered for a release:
     *  exactly our APK for exactly that version. */
    static boolean isReleaseApkName(String name, String version) {
        return name != null && version != null
                && name.equals("EgyMayorStreamMuse-v" + version + ".apk");
    }

    static boolean isSha256(String s) {
        return s != null && s.matches("[0-9a-fA-F]{64}");
    }

    /**
     * Strip addresses from an error message before it is
     * shown: exception messages carry hosts, IPs and full
     * URLs (UnknownHost, connect failures, malformed
     * URLs), and a server address must never surface in
     * UI/logs. Our own plain messages pass through.
     */
    static String sanitizeError(String m) {
        if (m == null || m.trim().isEmpty()) return "Unknown error.";
        String s = m.replaceAll("[\\r\\n\\t]+", " ").trim();
        s = s.replaceAll("(?i)[a-z][a-z0-9+.-]*://\\S+", "[address]");
        s = s.replaceAll("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b",
                "[address]");
        s = s.replaceAll("\\[[0-9a-fA-F:]+\\](:\\d+)?", "[address]");
        s = s.replaceAll(
                "\\b[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(:\\d+)?\\b",
                "[address]");
        if (s.length() > 200) s = s.substring(0, 200).trim() + "…";
        return s.isEmpty() ? "Unknown error." : s;
    }

    /** Friendly, address-free error text. */
    static String friendlyError(String className, String message) {
        String m = message == null ? "" : message;
        String cls = className == null ? "" : className;
        // Our own signing-certificate rejection is not a
        // TLS failure: never mask it as one.
        if (m.startsWith("Signing certificate"))
            return sanitizeError(m);
        if (cls.contains("SSL") || cls.contains("Certificate")
                || m.contains("certificate") || m.contains("Certificate")
                || m.contains("Trust anchor")) {
            // Keep the sanitized cause (handshake vs reset
            // vs cert path) so a photo of the box says
            // which it was; addresses are stripped.
            String detail = sanitizeError(m)
                    .replaceAll("ssl=0x[0-9a-fA-F]+:?", "")
                    .trim();
            if (detail.length() > 90)
                detail = detail.substring(0, 90).trim() + "…";
            return "Secure connection failed"
                    + (detail.isEmpty()
                            || detail.equals("Unknown error.")
                            ? "" : " (" + detail + ")")
                    + ". If this box lost power, "
                    + "check its date & time are correct, then Retry.";
        }
        if (m.contains("Unable to resolve host")
                || m.contains("No address associated")
                || cls.contains("UnknownHost"))
            return "No internet connection.";
        if (m.contains("timed out") || m.contains("Timeout")
                || cls.contains("SocketTimeout"))
            return "The server took too long to answer.";
        if (m.contains("ENOSPC")) return "Not enough free storage.";
        if (m.trim().isEmpty())
            return sanitizeError(cls.substring(
                    cls.lastIndexOf('.') + 1));
        return sanitizeError(m);
    }

    /**
     * M3U kind from the URL PATH only: a ".mp4" or
     * "/movie/" inside the query/fragment (token, title)
     * must not reclassify a live channel. Segment match
     * for /movie/ /movies/ /series/; else the last
     * segment's extension decides movie vs live.
     */
    static int m3uKind(String url) {
        if (url == null) return 0;
        String p = url.trim();
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int f = p.indexOf('#');
        if (f >= 0) p = p.substring(0, f);
        String lp = p.toLowerCase(java.util.Locale.US);
        // Path portion only when a scheme is present, so a
        // host named movie.example.com cannot classify.
        int scheme = lp.indexOf("://");
        if (scheme >= 0) {
            int slash = lp.indexOf('/', scheme + 3);
            lp = slash < 0 ? "/" : lp.substring(slash);
        }
        if (lp.contains("/series/")) return 2;
        if (lp.contains("/movie/") || lp.contains("/movies/"))
            return 1;
        int slash = lp.lastIndexOf('/');
        String last = slash < 0 ? lp : lp.substring(slash + 1);
        if (last.endsWith(".mp4") || last.endsWith(".mkv")
                || last.endsWith(".avi") || last.endsWith(".mov"))
            return 1;
        return 0;
    }

    /** Resolve a possibly-relative M3U stream/logo line
     *  against the playlist URL. Absolute lines pass
     *  through; unresolvable lines pass through too
     *  (player error beats dropping the item). */
    static String resolveRelative(String baseUrl, String line) {
        if (line == null) return "";
        String s = line.trim();
        if (s.isEmpty() || hasAbsoluteScheme(s)) return s;
        if (baseUrl == null || !hasHttpScheme(baseUrl)) return s;
        try {
            return new java.net.URL(new java.net.URL(baseUrl.trim()), s)
                    .toString();
        } catch (Exception e) { return s; }
    }

    /** Container extension from a panel, reduced to a
     *  safe token: a hostile/junk ext ("ts?x", "../x")
     *  must not inject path or query into a stream URL. */
    static String safeExt(String ext) {
        if (ext == null) return "ts";
        String e = ext.trim().toLowerCase(java.util.Locale.US);
        if (e.startsWith(".")) e = e.substring(1);
        return e.matches("[a-z0-9]{1,8}") ? e : "ts";
    }

    /** Pick the newer of two fetched version codes (dual-path fetch). */
    static int newerCode(int a, int b) {
        return Math.max(a, b);
    }
}
