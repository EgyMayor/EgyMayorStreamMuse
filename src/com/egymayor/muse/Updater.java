package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.StatFs;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Forced updates with a blocking progress box.
 *
 * Security (unchanged): HTTPS only, host allow-list for the version file
 * and every redirect hop, cache-buster on the version check, SHA-256 must
 * match version.json, package must match, version must be newer, signing
 * certificate must match (positive mismatch rejected; Android also
 * enforces signatures at install).
 *
 * Forced semantics: once a newer version is known — or the check cannot
 * complete — the old version cannot be used. A non-dismissible dialog
 * (Back / touch-outside do nothing) shows phase, progress bar, percent
 * and MB. One click on Update now downloads, verifies and opens the
 * Android Install prompt automatically (other-app flow); the only
 * other action is Exit, and Retry appears only after an error.
 *
 * State is static + persisted (known update in prefs, APK in cache), so
 * backgrounding, rotation, installer/permission detours and process
 * death all return to the same blocking box.
 */
final class Updater {
    static final String UPDATE_URL =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/main/version.json";
    // Same file via a different path = different CDN cache key. A
    // manual check reads both and takes the newer, so one stale edge
    // copy can never hide a published update.
    static final String UPDATE_URL_ALT =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/refs/heads/main/version.json";
    private static final long MAX_APK = 60L * 1024 * 1024;

    private enum Phase {
        IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING,
        READY, PERMISSION, INSTALLING, ERROR
    }

    // ---- static state: survives activity recreation within the process
    private static Phase phase = Phase.IDLE;
    private static String newName = "", apkUrl = "", sha = "", error = "";
    private static int newCode = 0;
    private static long expectedSize = 0, downloaded = 0, totalBytes = 0;
    // Volatile: a manual tap during the silent check upgrades
    // it from the UI thread; the fetch thread must see it.
    private static volatile boolean manualCheck = false;
    private static boolean errorFromCheck = false;
    private static long lastCheckMs = 0;
    private static boolean installerLaunched = false;
    private static boolean permissionLaunched = false;
    private static boolean sessionInstallFailed = false;
    static final String INSTALL_ACTION = "com.egymayor.muse.INSTALL_STATUS";
    private static long lastUiMs = 0;
    private static int lastPct = -1;

    /** SHA-256 of the release signing certificate. */
    private static final String PINNED_SIGNER_SHA256 =
            "12f44e6b121ab47a87e182372daead916f30452ab949cccb991382907deaae3d";
    private static Activity act;
    private static AlertDialog dialog;
    private static TextView statusTv, detailTv;
    private static ProgressBar bar;
    private static Button primaryBtn, closeBtn;

    private final SharedPreferences sp;

    Updater(Activity a) {
        act = a;
        sp = a.getSharedPreferences("muse", Activity.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- entry

    /** Cold launch: always check. Updates are forced (Ahmed), so
     *  there is no opt-out toggle that can silently strand a box on
     *  an old version — that failure mode is what this prevents. */
    void autoCheck() {
        check(false);
    }

    /** Resume: re-check when the last check is >15 min old. This is
     *  the v0.9.10 miss: the app was already running when v0.9.11 was
     *  published, and the old code only checked on cold launch, so
     *  no notification ever appeared. */
    void resumeCheck() {
        loadKnown();
        if (newCode > currentCode()) { check(false); return; }
        long last = Math.max(lastCheckMs, sp.getLong("upd_last_check", 0));
        synchronized (Updater.class) {
            if (phase != Phase.IDLE) return;
        }
        if (UpdateLogic.shouldRecheckOnResume(last, System.currentTimeMillis()))
            check(false);
    }

    /** One-line last-check status for Settings, e.g.
     *  "last 11:20 · up to date" / "never checked". */
    static String lastCheckSummary(Activity a) {
        try {
            SharedPreferences sp = a.getSharedPreferences("muse", Activity.MODE_PRIVATE);
            long t = sp.getLong("upd_last_check", 0);
            String r = sp.getString("upd_last_result", "");
            if (t <= 0) return "never checked";
            String when = new java.text.SimpleDateFormat("HH:mm", Locale.US)
                    .format(new java.util.Date(t));
            return "last " + when + (r.isEmpty() ? "" : " · " + r);
        } catch (Exception e) { return ""; }
    }

    private void recordCheck(String result) {
        lastCheckMs = System.currentTimeMillis();
        sp.edit().putLong("upd_last_check", lastCheckMs)
                .putString("upd_last_result", result).apply();
    }

    void check(boolean manual) {
        synchronized (Updater.class) {
            if (phase == Phase.CHECKING) {
                // A manual request during the silent check upgrades
                // it: its result/error must be reported, not silent.
                if (manual) {
                    manualCheck = true;
                    Toast.makeText(act, "Checking for updates…",
                            Toast.LENGTH_SHORT).show();
                }
                return;
            }
            if (manual && phase == Phase.ERROR && errorFromCheck) {
                // Manual check after a failed check retries the fetch
                // instead of just re-showing the old error.
                phase = Phase.IDLE;
            } else if (phase == Phase.DOWNLOADING || phase == Phase.VERIFYING
                    || phase == Phase.INSTALLING
                    || phase == Phase.AVAILABLE || phase == Phase.READY
                    || phase == Phase.PERMISSION || phase == Phase.ERROR) {
                // Already in the forced flow: re-show, never downgrade
                // e.g. READY back to AVAILABLE and lose the install.
                showDialog();
                return;
            }
        }
        manualCheck = manual;
        // A previously-known newer version blocks immediately, even offline.
        loadKnown();
        if (newCode > currentCode()) {
            setPhase(Phase.AVAILABLE, null);
            showDialog();
            // Still refresh metadata in the background (newer still / fixed URL).
            fetchInBackground(true);
            return;
        }
        setPhase(Phase.CHECKING, null);
        // Silent check: never show the box while checking. It appears
        // only when an update is actually found (or already known).
        if (manual) Toast.makeText(act, "Checking for updates…",
                Toast.LENGTH_SHORT).show();
        fetchInBackground(false);
    }

    /** MainActivity.onResume: restore the box after installer / settings
     *  detours, backgrounding or recreation. */
    static void onResume(Activity a) {
        act = a;
        synchronized (Updater.class) {
            if (phase == Phase.IDLE || phase == Phase.CHECKING) return;
            if (phase == Phase.INSTALLING && installerLaunched) {
                // Back in the old version: install was cancelled or failed.
                installerLaunched = false;
                phase = Phase.READY;
                error = "Install was not completed. Tap Install to try again.";
            } else if (phase == Phase.READY && error.isEmpty()) {
                // Verified before backgrounding: continue straight to
                // the Android Install prompt, no extra click.
                showDialog();
                installCached();
                return;
            } else if (phase == Phase.PERMISSION && permissionLaunched) {
                permissionLaunched = false;
                if (canInstall()) {
                    phase = Phase.READY;
                    error = "";
                    showDialog();
                    installCached();
                    return;
                }
                error = "Install permission is still off. Allow it, then come back.";
            }
        }
        showDialog();
        refreshUi(true);
    }

    static void onDestroy(Activity a) {
        synchronized (Updater.class) {
            if (act == a) {
                if (dialog != null) { try { dialog.dismiss(); } catch (Exception ignored) { } }
                dialog = null; statusTv = null; detailTv = null;
                bar = null; primaryBtn = null; closeBtn = null;
                act = null; // state itself persists for the next activity
            }
        }
    }

    // ---------------------------------------------------------------- check

    private void fetchInBackground(boolean knownAlready) {
        new Thread(() -> {
            // Silent check yields to a starting/fullscreen
            // stream (bandwidth is the picture's), capped
            // 20s so a forced-update check is never parked
            // behind a whole movie; a manual tap during the
            // wait ends it at once. Known-update metadata
            // refresh is silent too and yields the same.
            if (!manualCheck) {
                try {
                    Learn.awaitStreamYield(20_000,
                            () -> manualCheck);
                } catch (InterruptedException ignored) { }
            }
            Exception failure = null;
            int attempts = UpdateLogic.maxAttempts(manualCheck);
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    JSONObject info = fetchInfo(attempt, manualCheck);
                    // Read manualCheck NOW, not at thread start:
                    // a manual tap during the silent check
                    // upgrades it, and its result must report.
                    handleInfo(info, knownAlready, manualCheck);
                    return;
                } catch (Exception e) {
                    failure = e;
                    if (attempt < attempts) {
                        try {
                            Thread.sleep(UpdateLogic.retryDelayMs(attempt));
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
            // All attempts failed.
            recordCheck("check failed");
            if (knownAlready) {
                // Known update still blocks; metadata refresh just failed.
                refreshUi(true);
                return;
            }
            if (!manualCheck) {
                // Read at failure time (see above): an upgraded
                // manual check must show its error, not stay
                // silent because it started as an auto check.
                // Auto-check failure stays silent (no box), but it is
                // recorded for Settings and retried on next resume
                // once the 15-minute window passes / next launch.
                synchronized (Updater.class) { phase = Phase.IDLE; }
                return;
            }
            errorFromCheck = true;
            setPhase(Phase.ERROR, "Could not check for updates: "
                    + friendly(failure)
                    + "\nCheck your internet connection, then Retry.");
            postShow();
        }, "updater").start();
    }

    private void handleInfo(JSONObject info, boolean knownAlready,
                            boolean manual) throws Exception {
        int code = info.optInt("versionCode", 0);
        String name = info.optString("versionName", "");
        String url = info.optString("apkUrl", "");
        String s = info.optString("sha256", "");
        long size = info.optLong("size", 0);
        if (UpdateLogic.isNewer(code, name, currentCode(), currentName())) {
            if (url.isEmpty()) throw new Exception("Version file has no download address");
            if (code <= 0) code = currentCode() + 1; // name-only file
            recordCheck("update " + name + " found");
            synchronized (Updater.class) {
                if (phase == Phase.DOWNLOADING
                        || phase == Phase.VERIFYING
                        || phase == Phase.INSTALLING) {
                    refreshUi(true);
                    return;
                }
                if (!s.equalsIgnoreCase(sha)) {
                    // Metadata changed under a verified APK:
                    // the cached file no longer matches, so
                    // READY/PERMISSION must fall back to
                    // AVAILABLE now, not offer Install on a
                    // deleted file.
                    if (phase == Phase.READY
                            || phase == Phase.PERMISSION)
                        phase = Phase.AVAILABLE;
                    deleteCached();
                    deleteStaleParts(s);
                }
                newCode = code; newName = name; apkUrl = url; sha = s;
                expectedSize = size;
            }
            saveKnown();
            errorFromCheck = false;
            if (!knownAlready || phase == Phase.CHECKING
                    || phase == Phase.AVAILABLE) {
                setPhase(Phase.AVAILABLE, null);
                postShow();
            } else refreshUi(true);
        } else {
            // Not newer. Only clear a known update when this file is
            // at least as new as the known one — an older file is a
            // stale CDN copy and must not unblock the old version.
            int known;
            synchronized (Updater.class) { known = newCode; }
            if (known > currentCode()
                    && !UpdateLogic.mayClearKnown(code, known)) {
                recordCheck("update " + newName + " found");
                setPhase(Phase.AVAILABLE, null);
                postShow();
                return;
            }
            // Up to date: the cached update APK/.part (6.5 MB)
            // must not sit in cache forever (storage slimming).
            deleteCached();
            deleteStaleParts(null);
            recordCheck("up to date");
            clearKnown();
            synchronized (Updater.class) { phase = Phase.IDLE; }
            post(() -> {
                dismissDialog();
                if (manual) Toast.makeText(act,
                        "You're up to date (v" + currentName() + ")",
                        Toast.LENGTH_LONG).show();
            });
        }
    }

    /**
     * Fetch version.json cache-busted. A manual check also reads the
     * alternate path and takes the newer of the two, defeating a
     * stale CDN edge on either path.
     */
    private JSONObject fetchInfo(int attempt, boolean manual) throws Exception {
        // Primary: GitHub Releases latest (Ahmed: update from
        // releases, not main). Fallback: version.json on main.
        try { return fetchRelease(attempt); }
        catch (Exception e) { /* fall through to version.json */ }
        JSONObject info = fetchOne(UPDATE_URL, attempt);
        if (manual && !UpdateLogic.isNewer(info.optInt("versionCode", 0),
                info.optString("versionName", ""),
                currentCode(), currentName())) {
            try {
                JSONObject alt = fetchOne(UPDATE_URL_ALT, attempt);
                if (UpdateLogic.newerCode(alt.optInt("versionCode", 0),
                        info.optInt("versionCode", 0))
                        == alt.optInt("versionCode", 0)
                        && alt.optInt("versionCode", 0)
                                > info.optInt("versionCode", 0))
                    return alt;
            } catch (Exception ignored) {
                // Primary already answered; alternate is best-effort.
            }
        }
        return info;
    }

    private JSONObject fetchRelease(int attempt) throws Exception {
        String url = UpdateLogic.cacheBusted(
                "https://api.github.com/repos/EgyMayor/"
                        + "EgyMayorStreamMuse/releases/latest",
                System.currentTimeMillis(), attempt);
        HttpURLConnection conn = openAllowed(url, true, null, true);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(),
                        StandardCharsets.UTF_8))) {
            char[] buf = new char[4096]; int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 262144) throw new Exception("Release too big");
            }
        } finally { conn.disconnect(); }
        JSONObject rel = new JSONObject(sb.toString());
        String tag = rel.optString("tag_name", "");
        // Strict: only our distribution-v<version> tags.
        // Stripping every "v" could turn a foreign tag into
        // a plausible version name.
        if (!tag.startsWith("distribution-v"))
            throw new Exception("Unexpected release tag");
        String name = tag.substring("distribution-v".length());
        if (!name.matches("[0-9]+(\\.[0-9]+)+"))
            throw new Exception("Unexpected release version");
        String body = rel.optString("body", "");
        String sha = "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("SHA-256:\\s*([0-9a-fA-F]{64})").matcher(body);
        if (m.find()) sha = m.group(1);
        org.json.JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            // Only our own release APK, with a SHA-256 in the
            // release body. Anything else (wrong asset name,
            // no SHA, no URL/size) throws, and fetchInfo
            // falls back to version.json instead of offering
            // an unverifiable download.
            if (a != null
                    && a.optString("name", "").matches(
                            "EgyMayorStreamMuse-v[^/]+\\.apk")
                    && sha.length() == 64
                    && !a.optString("browser_download_url", "")
                            .isEmpty()
                    && a.optLong("size", 0) > 0) {
                JSONObject info = new JSONObject();
                info.put("versionName", name);
                info.put("apkUrl", a.optString("browser_download_url", ""));
                info.put("size", a.optLong("size", 0));
                info.put("sha256", sha);
                return info;
            }
        }
        throw new Exception("No matching APK+SHA in latest release");
    }

    private JSONObject fetchOne(String base, int attempt) throws Exception {
        String url = UpdateLogic.cacheBusted(
                base, System.currentTimeMillis(), attempt);
        HttpURLConnection conn = openAllowed(url, true, null, true);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 65536) throw new Exception("Version file too big");
            }
        } finally { conn.disconnect(); }
        return new JSONObject(sb.toString());
    }

    // ------------------------------------------------------------- download

    private void startDownloadOrInstall() {
        // Cached, already-verified APK? Skip straight to install.
        setPhase(Phase.VERIFYING, null);
        refreshUi(true);
        new Thread(() -> {
            File apk = cachedApk();
            if (apk.exists() && apk.length() > 0) {
                try {
                    verify(apk, sha);
                    downloaded = totalBytes = apk.length();
                    setPhase(Phase.READY, null);
                    postAutoInstall();
                    return;
                } catch (Exception bad) {
                    deleteCached(); // corrupt/stale cache: fetch fresh below
                } catch (Throwable bad) {
                    // Error (e.g. missing API class on an old
                    // box), not a bad file: re-downloading
                    // would hit the same wall. ERROR + Retry,
                    // never a thread dying in VERIFYING.
                    errorFromCheck = false;
                    setPhase(Phase.ERROR, "Verify failed: "
                            + friendly(bad)
                            + "\nThe old version stays blocked. Retry to continue.");
                    postShow();
                    return;
                }
            }
            download();
        }, "update-verify-cache").start();
    }

    private void download() {
        setPhase(Phase.DOWNLOADING, null);
        refreshUi(true);
        new Thread(() -> {
            // .part is keyed by SHA (partFile): a partial from
            // another version can never be resumed into this
            // one. Stale keyed/legacy partials are deleted.
            deleteStaleParts(sha);
            File part = partFile();
            try {
                long have = part.exists() ? part.length() : 0;
                if (expectedSize > 0 && have >= expectedSize) { part.delete(); have = 0; }
                checkStorage(expectedSize > 0 ? expectedSize - have : 8L * 1024 * 1024);

                // One clean restart if a 206 range does not
                // match the resume offset (below).
                for (int restart = 0; ; restart++) {
                    HttpURLConnection conn = openAllowed(apkUrl, false,
                            have > 0 ? "bytes=" + have + "-" : null);
                    boolean append = have > 0
                            && conn.getResponseCode() == 206;
                    if (append && !rangeMatches(
                            conn.getHeaderField("Content-Range"),
                            have, expectedSize)) {
                        // Server resumed at the wrong offset:
                        // appending would corrupt the file.
                        // Delete the partial, fetch from 0.
                        conn.disconnect();
                        try { part.delete(); }
                        catch (Exception ignored) { }
                        if (restart >= 1)
                            throw new Exception("Server sent a "
                                    + "wrong resume range. Retry.");
                        have = 0;
                        continue;
                    }
                    if (!append) have = 0;
                    // getContentLengthLong is API 24+.
                    long len = Build.VERSION.SDK_INT >= 24
                            ? conn.getContentLengthLong()
                            : conn.getContentLength();
                    totalBytes = len > 0 ? have + len : expectedSize;
                    downloaded = have;
                    refreshUi(true);

                    try (InputStream in = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(part, append)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                            downloaded += n;
                            if (downloaded > MAX_APK)
                                throw new Exception("Update file is too big, rejected");
                            refreshUi(false); // throttled
                        }
                        fos.flush();
                    } finally { conn.disconnect(); }
                    break;
                }

                if (expectedSize > 0 && downloaded > expectedSize) {
                    // Longer than the real file: the .part is corrupt
                    // (e.g. resumed across versions); start clean.
                    try { part.delete(); } catch (Exception ignored) { }
                    throw new Exception("Download was corrupt and has "
                            + "been cleared. Retry to fetch it again.");
                }
                if (expectedSize > 0 && downloaded != expectedSize)
                    throw new Exception("Download incomplete (" + mb(downloaded)
                            + " of " + mb(expectedSize) + "). Retry to resume.");
                File apk = cachedApk();
                deleteCached();
                if (!part.renameTo(apk)) throw new Exception("Could not save the update file");

                setPhase(Phase.VERIFYING, null);
                refreshUi(true);
                try {
                    verify(apk, sha);
                } catch (Throwable bad) {
                    deleteCached(); // never offer a bad file again
                    throw bad;
                }
                downloaded = totalBytes = apk.length();
                setPhase(Phase.READY, null);
                postAutoInstall();
            } catch (Throwable e) {
                // Throwable, not Exception: an Error (missing
                // API class on an old box) must land in ERROR
                // with Retry, not kill the thread in
                // DOWNLOADING/VERIFYING forever.
                // Partial .part is kept so Retry resumes where it stopped.
                errorFromCheck = false;
                setPhase(Phase.ERROR, "Download failed: " + friendly(e)
                        + "\nThe old version stays blocked. Retry to continue.");
                postShow();
            }
        }, "update-download").start();
    }

    /** 206 Content-Range must start exactly at the resume
     *  offset and, when the total is known, agree with the
     *  expected size: "bytes <have>-<end>/<total>". A missing
     *  or malformed header is a mismatch, not a pass. */
    private static boolean rangeMatches(String header, long have,
                                        long expectedSize) {
        if (header == null) return false;
        try {
            String h = header.trim().toLowerCase(Locale.US);
            if (!h.startsWith("bytes ")) return false;
            String[] rangeTotal = h.substring(6).split("/", 2);
            String[] startEnd = rangeTotal[0].split("-", 2);
            long start = Long.parseLong(startEnd[0].trim());
            long end = Long.parseLong(startEnd[1].trim());
            if (start != have || end < start) return false;
            if (rangeTotal.length == 2
                    && !" *".equals(rangeTotal[1])
                    && !"*".equals(rangeTotal[1].trim())) {
                long total = Long.parseLong(rangeTotal[1].trim());
                if (total <= end) return false;
                if (expectedSize > 0 && total != expectedSize)
                    return false;
            }
            return expectedSize <= 0 || end < expectedSize;
        } catch (Exception e) { return false; }
    }

    private void checkStorage(long need) throws Exception {
        try {
            StatFs fs = new StatFs(act.getCacheDir().getAbsolutePath());
            long free = fs.getAvailableBytes();
            if (free < need + 4L * 1024 * 1024)
                throw new Exception("Not enough free storage (" + mb(free)
                        + " free). Free some space, then Retry.");
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().startsWith("Not enough")) throw e;
            // StatFs itself failed: let the download try anyway.
        }
    }

    // --------------------------------------------------------------- verify

    private void verify(File apk, String expectedSha) throws Exception {
        if (expectedSha == null || expectedSha.length() != 64)
            throw new Exception("Version file has no SHA-256, rejected");
        if (!sha256(apk).equalsIgnoreCase(expectedSha))
            throw new Exception("Downloaded file does not match its SHA-256, rejected");
        PackageManager pm = act.getPackageManager();
        // GET_SIGNING_CERTIFICATES / signingInfo are API 28+;
        // API 21-27 must ask for GET_SIGNATURES instead or
        // signerSha dies with an Error on old boxes.
        int sigFlag = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        PackageInfo info = pm.getPackageArchiveInfo(
                apk.getAbsolutePath(), sigFlag);
        if (info == null) throw new Exception("Downloaded file is not a valid app");
        if (!act.getPackageName().equals(info.packageName))
            throw new Exception("Downloaded file is a different app, rejected");
        int code = (int) (Build.VERSION.SDK_INT >= 28
                ? info.getLongVersionCode() : info.versionCode);
        if (code <= currentCode())
            throw new Exception("Downloaded file is not newer than the installed version");
        String mine = signerSha(pm.getPackageInfo(
                act.getPackageName(), sigFlag));
        String theirs = signerSha(info);
        // Pin the release signer: a download signed by any
        // other key is rejected even if this box cannot read
        // the installed signer. Null archive signer still
        // passes: some boxes return none, and Android itself
        // enforces signature matching on install.
        if (theirs != null && !PINNED_SIGNER_SHA256.equals(theirs))
            throw new Exception("Signing certificate does not match, rejected");
        if (mine != null && theirs != null && !mine.equals(theirs))
            throw new Exception("Signing certificate does not match, rejected");
    }

    private static String signerSha(PackageInfo pi) throws Exception {
        Signature[] sigs;
        if (Build.VERSION.SDK_INT >= 28) {
            if (pi.signingInfo == null) return null;
            sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs == null || sigs.length == 0)
                sigs = pi.signingInfo.getSigningCertificateHistory();
        } else {
            sigs = pi.signatures; // API 21-27 (GET_SIGNATURES)
        }
        if (sigs == null || sigs.length == 0) return null;
        return hex(MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray()));
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    // -------------------------------------------------------------- install

    private static boolean canInstall() {
        return Build.VERSION.SDK_INT < 26
                || act.getPackageManager().canRequestPackageInstalls();
    }

    private static void installCached() {
        if (act == null) return;
        synchronized (Updater.class) {
            if (phase == Phase.INSTALLING) { showDialog(); refreshUi(true); return; }
        }
        File apk = new File(act.getCacheDir(), "update.apk");
        if (!apk.exists()) { // vanished (cache cleared): back to download
            phase = Phase.AVAILABLE;
            error = "The downloaded update is gone. Tap Update now to fetch it again.";
            showDialog(); refreshUi(true);
            return;
        }
        if (!canInstall()) {
            phase = Phase.PERMISSION;
            error = "Android needs your permission to install the update. "
                    + "Allow EgyMayorStreamMuse, then come back — "
                    + "install continues by itself.";
            showDialog(); refreshUi(true);
            openInstallSettings(); // no extra click; Retry only if still off
            return;
        }
        phase = Phase.INSTALLING;
        installerLaunched = false;
        error = "";
        showDialog(); refreshUi(true);
        if (sessionInstallFailed) { installExplicit(apk); return; }
        // PackageInstaller session: NO implicit ACTION_VIEW, so Android
        // never shows the "Open with Package installer / Just once /
        // Always" resolver chooser (Ahmed v0.9.24). The system goes
        // straight to its Install confirmation. Writing the APK into
        // the session is disk IO, so off the UI thread.
        final Activity a = act;
        new Thread(() -> {
            int sessionId = -1;
            try {
                PackageInstaller pi = a.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(
                                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(a.getPackageName());
                params.setSize(apk.length());
                sessionId = pi.createSession(params);
                try (PackageInstaller.Session session = pi.openSession(sessionId);
                     InputStream in = new FileInputStream(apk);
                     OutputStream out = session.openWrite("update.apk", 0, apk.length())) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    session.fsync(out);
                    Intent status = new Intent(a, InstallReceiver.class)
                            .setAction(INSTALL_ACTION);
                    PendingIntent pi2 = PendingIntent.getBroadcast(a, sessionId, status,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | (Build.VERSION.SDK_INT >= 31
                                            ? PendingIntent.FLAG_MUTABLE : 0));
                    session.commit(pi2.getIntentSender());
                }
            } catch (Exception e) {
                if (sessionId >= 0) {
                    try { a.getPackageManager().getPackageInstaller()
                            .abandonSession(sessionId); } catch (Exception ignored) { }
                }
                // Broken session API on this box: fall back once to an
                // explicit installer package (still no chooser).
                sessionInstallFailed = true;
                a.runOnUiThread(() -> {
                    if (phase == Phase.INSTALLING) {
                        phase = Phase.READY; // installExplicit re-enters INSTALLING
                        installExplicit(apk);
                    }
                });
            }
        }, "update-install-session").start();
    }

    /** Fallback: ACTION_VIEW pinned to one installer package via
     *  setPackage(), so no resolver chooser can appear. */
    private static void installExplicit(File apk) {
        if (act == null) return;
        try {
            Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".files", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            java.util.List<String> pkgs = new java.util.ArrayList<>();
            for (ResolveInfo ri : act.getPackageManager()
                    .queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY))
                if (ri.activityInfo != null) pkgs.add(ri.activityInfo.packageName);
            String pick = UpdateLogic.preferredInstaller(pkgs);
            if (pick == null) throw new Exception("no package installer found");
            i.setPackage(pick);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            phase = Phase.INSTALLING;
            installerLaunched = true;
            error = "";
            showDialog(); refreshUi(true);
            act.startActivity(i);
        } catch (Exception e) {
            phase = Phase.READY;
            installerLaunched = false;
            error = "Could not open the installer: " + friendly(e)
                    + ". Tap Install to try again.";
            showDialog(); refreshUi(true);
        }
    }

    /** PackageInstaller session status (InstallReceiver). */
    static void onInstallStatus(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                installerLaunched = true;
                phase = Phase.INSTALLING;
                error = "";
                try { ctx.startActivity(confirm); return; }
                catch (Exception e) { msg = friendly(e); }
            }
            status = PackageInstaller.STATUS_FAILURE;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            phase = Phase.IDLE;
            installerLaunched = false;
            post(() -> dismissDialog());
            return;
        }
        boolean aborted = status == PackageInstaller.STATUS_FAILURE_ABORTED;
        installerLaunched = false;
        if (!aborted && !sessionInstallFailed) {
            // Session route failed on this box (not a user cancel):
            // retry automatically via explicit installer, no click.
            sessionInstallFailed = true;
            phase = Phase.READY;
            error = "";
            post(() -> installCached());
            return;
        }
        phase = Phase.READY;
        error = aborted
                ? "Install was not completed. Tap Install to try again."
                : "Install failed" + (msg == null || msg.isEmpty() ? "" : ": " + msg)
                        + ". Tap Install to try again.";
        post(() -> { showDialog(); refreshUi(true); });
    }

    private static void openInstallSettings() {
        try {
            permissionLaunched = true;
            act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + act.getPackageName())));
        } catch (Exception e) {
            permissionLaunched = false;
            error = "This box has no 'Install unknown apps' screen. "
                    + "Allow installs for EgyMayorStreamMuse in Android Settings, then come back.";
            refreshUi(true);
        }
    }

    // ------------------------------------------------------------------ UI

    private static void showDialog() {
        if (act == null || act.isFinishing()) return;
        act.runOnUiThread(() -> {
            if (act == null || act.isFinishing()) return;
            if (dialog != null && dialog.isShowing()) { refreshUi(true); return; }

            LinearLayout root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(Ui.round(act, Ui.SURF, Ui.LINE, 12));
            int p = Ui.dp(act, 28);
            root.setPadding(p, p, p, p);

            TextView title = Ui.text(act, "Update required", 26, Ui.TXT, true);
            root.addView(title);
            TextView ver = Ui.text(act, "", 16, Ui.DIM, false);
            ver.setTag("ver");
            root.addView(ver, lp(0, 6, 0, 14));

            statusTv = Ui.text(act, "", 17, Ui.TXT, true);
            root.addView(statusTv);
            bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
            Ui.tintBar(bar);
            bar.setMax(1000);
            root.addView(bar, lp(0, 12, 0, 8));
            detailTv = Ui.text(act, "", 15, Ui.DIM, false);
            root.addView(detailTv, lp(0, 0, 0, 18));

            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.END);
            closeBtn = Ui.button(act, "Exit");
            closeBtn.setOnClickListener(v -> { if (act != null) act.finishAffinity(); });
            primaryBtn = Ui.primaryButton(act, "Update now");
            primaryBtn.setOnClickListener(v -> onPrimary());
            LinearLayout.LayoutParams cb = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            cb.rightMargin = Ui.dp(act, 12);
            row.addView(closeBtn, cb);
            row.addView(primaryBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            root.addView(row);

            dialog = Ui.dialog(act).setView(root).create();
            dialog.setCancelable(false);            // Back does nothing
            dialog.setCanceledOnTouchOutside(false); // touch outside does nothing
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0));
            try {
                dialog.show();
            } catch (Exception e) {
                // Activity backgrounded/finishing: onResume re-shows.
                dialog = null;
                return;
            }
            // Keep a reference to the version line for refreshUi.
            root.setTag(ver);
            dialog.getWindow().getDecorView().setTag(root);
            refreshUi(true);
            primaryBtn.requestFocus();
        });
    }

    private static LinearLayout.LayoutParams lp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams x = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        if (act != null) x.setMargins(Ui.dp(act, l), Ui.dp(act, t), Ui.dp(act, r), Ui.dp(act, b));
        return x;
    }

    private static void onPrimary() {
        Phase ph;
        synchronized (Updater.class) { ph = phase; }
        switch (ph) {
            case AVAILABLE:
                new Updater(act).startDownloadOrInstall();
                break;
            case READY:
                installCached();
                break;
            case PERMISSION:
                openInstallSettings();
                break;
            case ERROR:
                // Retry whatever failed: known update -> resume download,
                // unknown state -> re-check.
                Updater u = new Updater(act);
                if (newCode > u.currentCode() && !apkUrl.isEmpty())
                    u.startDownloadOrInstall();
                else {
                    synchronized (Updater.class) { phase = Phase.IDLE; }
                    errorFromCheck = false;
                    u.check(true); // dialog Retry always reports back
                }
                break;
            default:
                break; // busy phases: button disabled anyway
        }
    }

    private static void refreshUi(boolean force) {
        if (act == null) return;
        long now = System.currentTimeMillis();
        int pct = totalBytes > 0 ? (int) Math.min(100, downloaded * 100 / totalBytes) : -1;
        if (!force && now - lastUiMs < 120 && pct == lastPct) return;
        lastUiMs = now; lastPct = pct;
        act.runOnUiThread(() -> {
            if (dialog == null || !dialog.isShowing() || statusTv == null) return;
            Phase ph; String err, nm;
            long dl, tot;
            synchronized (Updater.class) {
                ph = phase; err = error; nm = newName; dl = downloaded; tot = totalBytes;
            }
            Object rootTag = dialog.getWindow().getDecorView().getTag();
            if (rootTag instanceof View && ((View) rootTag).getTag() instanceof TextView) {
                ((TextView) ((View) rootTag).getTag()).setText(
                        (nm.isEmpty() ? "You have v" + currentNameStatic()
                                : UpdateLogic.versionLine(currentNameStatic(), nm))
                                + "\nYour accounts and history stay.");
            }
            String status, detail, primary;
            boolean busy = false, determinate = true;
            int progress = 0;
            switch (ph) {
                case CHECKING:
                    status = "Checking for updates…";
                    detail = "Please wait."; primary = "Checking…";
                    busy = true; determinate = false; break;
                case AVAILABLE:
                    status = "A new version is ready to download.";
                    detail = expectedSize > 0 ? "Size: " + mb(expectedSize) : "";
                    primary = "Update now"; break;
                case DOWNLOADING:
                    status = "Downloading update…";
                    if (tot > 0) {
                        progress = (int) Math.min(1000, dl * 1000 / tot);
                        detail = pctOf(dl, tot) + "%  ·  " + mb(dl) + " of " + mb(tot);
                    } else {
                        determinate = false;
                        detail = mb(dl) + " downloaded";
                    }
                    primary = "Downloading…"; busy = true; break;
                case VERIFYING:
                    status = "Verifying download…";
                    detail = "Checking file integrity and signature.";
                    primary = "Verifying…"; busy = true; determinate = false; break;
                case READY:
                    status = err.isEmpty() ? "Opening Android installer…"
                            : "Ready to install.";
                    detail = err.isEmpty()
                            ? "Tap Install in the Android screen." : err;
                    primary = "Install update"; progress = 1000;
                    busy = err.isEmpty(); break;
                case PERMISSION:
                    status = "Install permission needed.";
                    detail = err; primary = "Open settings"; progress = 1000; break;
                case INSTALLING:
                    status = "Installing…";
                    detail = "Confirm the install in the Android screen.";
                    primary = "Installing…"; busy = true; determinate = false; break;
                case ERROR:
                    status = "Update problem.";
                    detail = err; primary = "Retry"; break;
                default:
                    status = ""; detail = ""; primary = "Update now"; break;
            }
            statusTv.setText(status);
            detailTv.setText(detail);
            detailTv.setTextColor(ph == Phase.ERROR ? Ui.ERR : Ui.DIM);
            bar.setIndeterminate(!determinate);
            if (determinate) bar.setProgress(progress);
            primaryBtn.setText(primary);
            primaryBtn.setEnabled(!busy);
            primaryBtn.setAlpha(busy ? 0.5f : 1f);
            closeBtn.setEnabled(true);
            if (busy && primaryBtn.isFocused()) closeBtn.requestFocus();
            else if (!busy && !primaryBtn.isFocused()
                    && !closeBtn.isFocused())
                primaryBtn.requestFocus();
        });
    }

    private static void dismissDialog() {
        if (dialog != null) { try { dialog.dismiss(); } catch (Exception ignored) { } }
        dialog = null;
    }

    // ------------------------------------------------------------- helpers

    private void setPhase(Phase ph, String err) {
        synchronized (Updater.class) { phase = ph; error = err == null ? "" : err; }
    }

    private static void post(Runnable r) { if (act != null) act.runOnUiThread(r); }
    private void postShow() { post(() -> { showDialog(); refreshUi(true); }); }

    /** Verified: go straight to the system Install prompt. */
    private void postAutoInstall() {
        if (!UpdateLogic.autoInstallAfterVerify(true, false)) { postShow(); return; }
        post(() -> { showDialog(); refreshUi(true); installCached(); });
    }

    private File cachedApk() { return new File(act.getCacheDir(), "update.apk"); }

    /** Partial download, keyed by the expected SHA-256: a
     *  partial from another version has a different name and
     *  can never be resumed into this download. */
    private File partFile() { return partFileFor(sha); }

    private File partFileFor(String forSha) {
        String key = forSha != null
                && forSha.matches("[0-9a-fA-F]{64}")
                ? forSha.toLowerCase(Locale.US) : "unknown";
        return new File(act.getCacheDir(),
                "update-" + key + ".apk.part");
    }

    /** Delete every partial except keepSha's (null = all),
     *  including the legacy unkeyed update.apk.part. */
    private void deleteStaleParts(String keepSha) {
        try {
            File keep = keepSha == null ? null : partFileFor(keepSha);
            File[] files = act.getCacheDir().listFiles();
            if (files == null) return;
            for (File f : files) {
                String n = f.getName();
                if ((n.equals("update.apk.part")
                        || (n.startsWith("update-")
                            && n.endsWith(".apk.part")))
                        && (keep == null
                            || !f.getAbsolutePath().equals(
                                    keep.getAbsolutePath())))
                    try { f.delete(); } catch (Exception ignored) { }
            }
        } catch (Throwable ignored) { }
    }
    private void deleteCached() {
        try { cachedApk().delete(); } catch (Exception ignored) { }
    }

    private void loadKnown() {
        synchronized (Updater.class) {
            newCode = sp.getInt("upd_code", 0);
            newName = sp.getString("upd_name", "");
            apkUrl = sp.getString("upd_url", "");
            sha = sp.getString("upd_sha", "");
            expectedSize = sp.getLong("upd_size", 0);
        }
    }

    private void saveKnown() {
        synchronized (Updater.class) {
            sp.edit().putInt("upd_code", newCode).putString("upd_name", newName)
                    .putString("upd_url", apkUrl).putString("upd_sha", sha)
                    .putLong("upd_size", expectedSize).apply();
        }
    }

    private void clearKnown() {
        sp.edit().remove("upd_code").remove("upd_name").remove("upd_url")
                .remove("upd_sha").remove("upd_size").apply();
        synchronized (Updater.class) { newCode = 0; }
    }

    private int currentCode() {
        try {
            PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return (int) (Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
        } catch (Exception e) { return 0; }
    }

    private String currentName() { return currentNameStatic(); }

    private static String currentNameStatic() {
        try {
            String v = act.getPackageManager()
                    .getPackageInfo(act.getPackageName(), 0).versionName;
            return v == null ? "?" : v;
        } catch (Exception e) { return "?"; }
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private static int pctOf(long dl, long tot) {
        return tot > 0 ? (int) Math.min(100, dl * 100 / tot) : 0;
    }

    private static String friendly(Throwable e) {
        if (e == null) return "Unknown error.";
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        String cls = e.getClass().getName();
        if (cls.contains("SSL") || cls.contains("Certificate")
                || m.contains("certificate") || m.contains("Certificate")
                || m.contains("Trust anchor"))
            return "Secure connection failed. If this box lost power, "
                    + "check its date & time are correct, then Retry.";
        if (m.contains("Unable to resolve host") || m.contains("No address associated"))
            return "No internet connection.";
        if (m.contains("timed out") || m.contains("Timeout"))
            return "The server took too long to answer.";
        if (e instanceof IOException && m.contains("ENOSPC"))
            return "Not enough free storage.";
        return m;
    }

    /** HTTPS + host allow-list, redirects followed manually hop by hop.
     *  rangeHeader (nullable) enables download resume; a 206 is returned
     *  to the caller, a 200 means the server ignored the range. */
    private HttpURLConnection openAllowed(String url, boolean start,
                                          String rangeHeader) throws Exception {
        return openAllowed(url, start, rangeHeader, false);
    }

    private HttpURLConnection openAllowed(String url, boolean start,
                                          String rangeHeader,
                                          boolean shortTimeout) throws Exception {
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            URL u = new URL(cur);
            if (!"https".equalsIgnoreCase(u.getProtocol()))
                throw new Exception("Update address is not HTTPS, rejected");
            if (!allowedHost(u.getHost(), start && hop == 0))
                throw new Exception("Update address is not allowed: " + u.getHost());
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(shortTimeout ? 10000 : 15000);
            conn.setReadTimeout(shortTimeout ? 15000 : 60000);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "EgyMayorStreamMuse-updater");
            conn.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0");
            conn.setRequestProperty("Pragma", "no-cache");
            if (rangeHeader != null) conn.setRequestProperty("Range", rangeHeader);
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                if (loc == null) throw new Exception("Redirect without location");
                cur = new URL(u, loc).toString();
                conn.disconnect();
                continue;
            }
            if (code == 416) { // range beyond file: restart once only
                conn.disconnect();
                if (rangeHeader == null)
                    throw new Exception("Server answered HTTP 416");
                return openAllowed(url, start, null, shortTimeout);
            }
            if (code < 200 || code >= 300)
                throw new Exception("Server answered HTTP " + code);
            return conn;
        }
        throw new Exception("Too many redirects");
    }

    private static boolean allowedHost(String host, boolean start) {
        if (host == null) return false;
        host = host.toLowerCase(Locale.US);
        if (start) return host.equals("api.github.com")
                || host.equals("raw.githubusercontent.com")
                || host.equals("egymayor.github.io")
                || host.equals("github.com");
        return host.equals("raw.githubusercontent.com")
                || host.equals("egymayor.github.io")
                || host.equals("github.com")
                || host.equals("objects.githubusercontent.com")
                || host.equals("release-assets.githubusercontent.com");
    }
}
