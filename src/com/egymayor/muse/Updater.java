package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ClipData;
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
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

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
 *
 * Dev channel: checkDev() is manual-only, reads version-dev.json
 * from the dev-apk branch, beside the dev APK itself, so one
 * commit there publishes APK + metadata together (no dev
 * pre-release, no version-dev.json push to main; stable still
 * reads main/version.json + Releases Latest). It is fully
 * optional — a cancellable
 * confirmation, cancellable download/error boxes, no persisted
 * known-update, so it can never block the old version. Validation,
 * download, SHA-256 and signer checks are the same code as stable.
 * Confirming persists upd_channel=dev + upd_dev_code; a newer (or
 * caught-up) stable clears that marker back to Stable.
 */
final class Updater {
    static final String UPDATE_URL =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/main/version.json";
    // Same file via a different path = different CDN cache key. A
    // manual check reads both and takes the newer, so one stale edge
    // copy can never hide a published update.
    static final String UPDATE_URL_ALT =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/refs/heads/main/version.json";
    // Dev channel: manual checkDev() only, never automatic.
    // Metadata lives on dev-apk next to the APK: publishing a
    // dev build is ONE commit on that branch carrying both
    // files, so the metadata can never point at an APK that
    // is not there yet, and no main push / pre-release is
    // needed for dev. The dev record carries no apkUrlAlt:
    // download attempts stay on the raw dev-apk address and
    // resume there (a stale alternate 404 would abort the
    // download instead of falling back).
    static final String DEV_URL =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/dev-apk/version-dev.json";
    static final String DEV_URL_ALT =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/refs/heads/dev-apk/version-dev.json";
    private static final long MAX_APK = 60L * 1024 * 1024;

    private enum Phase {
        IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING,
        READY, PERMISSION, INSTALLING, ERROR
    }

    // ---- static state: survives activity recreation within the process
    private static Phase phase = Phase.IDLE;
    private static String newName = "", apkUrl = "", apkUrlAlt = "",
            sha = "", error = "", downloadNote = "";
    private static int newCode = 0;
    private static long expectedSize = 0, downloaded = 0, totalBytes = 0;
    // Volatile: a manual tap during the silent check upgrades
    // it from the UI thread; the fetch thread must see it.
    private static volatile boolean manualCheck = false;
    // Current flow is the optional dev channel (checkDev only).
    // devDismissed: user cancelled/closed the dev box; background
    // dev work must then abort/stay hidden, never pop back up.
    private static volatile boolean devMode = false;
    private static volatile boolean devDismissed = false;
    // Flow generation: every new check / cancel / reset bumps
    // it, and background fetch/download work from an older
    // generation is dropped. Without it a stable fetch and a
    // dev fetch racing on the shared static metadata above
    // could pair a dev code with the stable name/size and
    // force a downgrade box (v0.9.174 -> Required v0.9.162).
    private static volatile int flowGen = 0;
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
    private static TextView titleTv, statusTv, detailTv;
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
        // Never reload persisted metadata over a live flow
        // (dev or stable): loadKnown() would overwrite its
        // version/SHA/URL/size and the box would then offer
        // the persisted record under the live flow's phase.
        synchronized (Updater.class) {
            if (phase != Phase.IDLE) return;
        }
        loadKnown();
        if (offeredNewer()) { check(false); return; }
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

    /** True when the installed build is the confirmed dev
     *  build (upd_channel=dev and upd_dev_code == installed). */
    static boolean isDevBuild(Activity a) {
        try {
            SharedPreferences sp = a.getSharedPreferences(
                    "muse", Activity.MODE_PRIVATE);
            PackageInfo pi = a.getPackageManager()
                    .getPackageInfo(a.getPackageName(), 0);
            int cur = (int) (Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode);
            return UpdateLogic.isDevBuild(
                    sp.getString("upd_channel", "stable"),
                    sp.getInt("upd_dev_code", 0), cur);
        } catch (Exception e) { return false; }
    }

    /** "Dev" / "Stable" for Settings. */
    static String channelLabel(Activity a) {
        try {
            SharedPreferences sp = a.getSharedPreferences(
                    "muse", Activity.MODE_PRIVATE);
            PackageInfo pi = a.getPackageManager()
                    .getPackageInfo(a.getPackageName(), 0);
            int cur = (int) (Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode);
            return UpdateLogic.channelLabel(
                    sp.getString("upd_channel", "stable"),
                    sp.getInt("upd_dev_code", 0), cur);
        } catch (Exception e) { return "Stable"; }
    }

    private void saveDevMarker(int code) {
        sp.edit().putString("upd_channel", UpdateLogic.CHANNEL_DEV)
                .putInt("upd_dev_code", code).apply();
    }

    private void clearDevMarker() {
        sp.edit().putString("upd_channel", UpdateLogic.CHANNEL_STABLE)
                .remove("upd_dev_code").apply();
    }

    private void recordCheck(String result) {
        lastCheckMs = System.currentTimeMillis();
        sp.edit().putLong("upd_last_check", lastCheckMs)
                .putString("upd_last_result", result).apply();
    }

    void check(boolean manual) {
        synchronized (Updater.class) {
            if (devMode && phase != Phase.IDLE) {
                // Optional dev flow in progress: do not corrupt
                // its metadata. Stable re-checks on the next
                // launch/resume/manual tap after it ends.
                if (phase == Phase.CHECKING)
                    Toast.makeText(act, "Checking for dev updates…",
                            Toast.LENGTH_SHORT).show();
                else { devDismissed = false; showDialog(); }
                return;
            }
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
                // But a stale phase whose offered record is no
                // longer newer than installed (dev build ahead
                // of stable, mixed metadata) must never re-show
                // as a forced downgrade: drop it and check fresh.
                if (phase != Phase.INSTALLING && !errorFromCheck
                        && !offeredNewer()) {
                    phase = Phase.IDLE;
                    error = "";
                    clearMetadataLocked();
                } else {
                    showDialog();
                    return;
                }
            }
        }
        manualCheck = manual;
        devMode = false;
        devDismissed = false;
        flowGen++;
        // A previously-known newer version blocks immediately, even offline.
        loadKnown();
        if (offeredNewer()) {
            setPhase(Phase.AVAILABLE, null);
            showDialog();
            // Still refresh metadata in the background (newer still / fixed URL).
            fetchInBackground(true, false);
            return;
        }
        setPhase(Phase.CHECKING, null);
        // Silent check: never show the box while checking. It appears
        // only when an update is actually found (or already known).
        if (manual) Toast.makeText(act, "Checking for updates…",
                Toast.LENGTH_SHORT).show();
        fetchInBackground(false, false);
    }

    /** Manual-only dev check: version-dev.json, cancellable
     *  confirmation, no forced block, nothing persisted as a
     *  known update. Never called automatically. */
    void checkDev() {
        synchronized (Updater.class) {
            if (phase == Phase.CHECKING) {
                Toast.makeText(act, devMode
                        ? "Checking for dev updates…"
                        : "Checking for updates…",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            if (phase != Phase.IDLE) {
                // Stale non-newer offer (dev ahead of stable /
                // mixed metadata): drop it, never re-show it
                // as required, and run the dev check fresh.
                if (phase != Phase.INSTALLING && !errorFromCheck
                        && !offeredNewer()) {
                    phase = Phase.IDLE;
                    devMode = false;
                    error = "";
                    clearMetadataLocked();
                } else {
                if (!devMode) Toast.makeText(act,
                        "Stable update required first",
                        Toast.LENGTH_LONG).show();
                devDismissed = false;
                // Permission granted while the dev box was
                // closed: continue to install, no Settings loop.
                if (devMode && phase == Phase.PERMISSION
                        && canInstall()) {
                    phase = Phase.READY;
                    error = "";
                    showDialog();
                    installCached();
                    return;
                }
                showDialog();
                return;
                }
            }
        }
        devMode = true;
        devDismissed = false;
        flowGen++;
        manualCheck = true;
        errorFromCheck = false;
        setPhase(Phase.CHECKING, null);
        Toast.makeText(act, "Checking for dev updates…",
                Toast.LENGTH_SHORT).show();
        fetchInBackground(false, true);
    }

    /** Cancel/close the optional dev box (Cancel button or
     *  Back/touch-outside). Download/verify abort in their
     *  threads; an already-launched installer is left alone
     *  but its box never reappears. */
    private static void cancelDev() {
        synchronized (Updater.class) {
            if (!devMode) return;
            devDismissed = true;
            flowGen++; // in-flight fetch/download is now stale
            if (phase != Phase.DOWNLOADING
                    && phase != Phase.VERIFYING
                    && phase != Phase.INSTALLING) {
                phase = Phase.IDLE;
                devMode = false;
                error = "";
                // Dev metadata must not leak into stable logic.
                clearMetadataLocked();
            }
        }
        dismissDialog();
    }

    private static boolean devAborted() {
        return devMode && devDismissed;
    }

    /** Background work from an older flow, or a cancelled
     *  dev flow, must not touch phase/metadata/dialog. */
    private static boolean flowStale(int gen) {
        return gen != flowGen || devAborted();
    }

    /** Download/verify abort: a superseded generation just
     *  stops (resetting would kill the flow that replaced
     *  it); a cancelled dev flow of the current generation
     *  resets itself. */
    private static boolean downloadAborted(int gen) {
        if (gen != flowGen) {
            // Cancelled dev download with no flow replacing
            // it yet: phase is still its own, so reset it.
            // A replacing flow has moved phase on; leave it.
            synchronized (Updater.class) {
                if (devMode && devDismissed
                        && (phase == Phase.DOWNLOADING
                                || phase == Phase.VERIFYING))
                    resetDevFlow();
            }
            return true;
        }
        if (devAborted()) { resetDevFlow(); return true; }
        return false;
    }

    private static void resetDevFlow() {
        synchronized (Updater.class) {
            phase = Phase.IDLE;
            devMode = false;
            error = "";
            flowGen++;
            clearMetadataLocked();
        }
    }

    /** Drop the offered record from static state. Caller
     *  holds Updater.class (or accepts the benign race on
     *  the volatile-adjacent fields, all guarded by phase). */
    private static void clearMetadataLocked() {
        newCode = 0; newName = ""; apkUrl = ""; apkUrlAlt = "";
        sha = ""; expectedSize = 0; downloaded = 0; totalBytes = 0;
        downloadNote = "";
    }

    /** The offered record is genuinely ahead of installed,
     *  code and name agreeing. Every box/download/install
     *  entry gates on this, so a dev build ahead of stable
     *  can never be forced down to the stable record. */
    private static boolean offeredNewer() {
        int code; String name;
        synchronized (Updater.class) { code = newCode; name = newName; }
        return UpdateLogic.isNewer(code, name,
                currentCodeStatic(), currentNameStatic());
    }

    /** Reset a stale/non-newer offer and close its box. */
    private static void dropStaleOffer() {
        synchronized (Updater.class) {
            phase = Phase.IDLE;
            devMode = false;
            devDismissed = false;
            error = "";
            flowGen++;
            clearMetadataLocked();
        }
        dismissDialog();
    }

    /** MainActivity.onResume: restore the box after installer / settings
     *  detours, backgrounding or recreation. */
    static void onResume(Activity a) {
        act = a;
        synchronized (Updater.class) {
            if (phase == Phase.IDLE || phase == Phase.CHECKING) return;
            // Cancelled dev box stays gone (no forced block).
            if (devMode && devDismissed) return;
            // Stale/non-newer offer never reappears on resume.
            if (phase != Phase.INSTALLING && !errorFromCheck
                    && !offeredNewer()) {
                dropStaleOffer();
                return;
            }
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
                dialog = null; titleTv = null;
                statusTv = null; detailTv = null;
                bar = null; primaryBtn = null; closeBtn = null;
                act = null; // state itself persists for the next activity
            }
        }
    }

    // ---------------------------------------------------------------- check

    private void fetchInBackground(boolean knownAlready,
                                   boolean dev) {
        final int gen = flowGen;
        new Thread(() -> {
            // Silent check yields to a starting/fullscreen
            // stream (bandwidth is the picture's), capped
            // 20s so a forced-update check is never parked
            // behind a whole movie; a manual tap during the
            // wait ends it at once. Known-update metadata
            // refresh is silent too and yields the same.
            if (!manualCheck && !dev) {
                try {
                    Learn.awaitStreamYield(20_000,
                            () -> manualCheck);
                } catch (InterruptedException ignored) { }
            }
            Exception failure = null;
            int attempts = UpdateLogic.maxAttempts(manualCheck || dev);
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    JSONObject info = fetchInfo(attempt, manualCheck, dev);
                    // Read manualCheck NOW, not at thread start:
                    // a manual tap during the silent check
                    // upgrades it, and its result must report.
                    handleInfo(info, knownAlready, manualCheck, dev, gen);
                    return;
                } catch (Exception e) {
                    if (flowStale(gen)) return;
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
            // All attempts failed. Dev failure is optional and
            // cancellable, and must not touch the stable
            // last-check record (resume timing depends on it).
            if (flowStale(gen)) return;
            if (dev) {
                errorFromCheck = true;
                setPhase(Phase.ERROR,
                        "Could not check for dev updates: "
                        + friendly(failure)
                        + "\nCheck your internet connection, "
                        + "then Retry or Cancel.");
                postShow();
                return;
            }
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
                            boolean manual, boolean dev,
                            int gen) throws Exception {
        // A superseded/cancelled flow, or a stable result
        // landing inside a live dev flow (or vice versa),
        // must never write phase/metadata: that mixing is
        // what paired a dev code with the stable record.
        if (flowStale(gen)) return;
        synchronized (Updater.class) {
            if (dev != devMode && phase != Phase.IDLE) return;
        }
        int code = info.optInt("versionCode", 0);
        String name = info.optString("versionName", "");
        String url = info.optString("apkUrl", "");
        String urlAlt = info.optString("apkUrlAlt", "");
        String s = info.optString("sha256", "");
        long size = info.optLong("size", 0);
        if (UpdateLogic.isNewer(code, name, currentCode(), currentName())) {
            if (url.isEmpty()) throw new Exception("Version file has no download address");
            // Reject up front, not after a wasted download:
            // verify() would refuse a missing SHA anyway,
            // and the download chain is HTTPS + allow-list.
            if (!UpdateLogic.isSha256(s))
                throw new Exception("Version file has no SHA-256, rejected");
            try {
                URL u = new URL(url);
                if (!"https".equalsIgnoreCase(u.getProtocol())
                        || !UpdateLogic.allowedUpdateHost(
                                u.getHost(), false))
                    throw new Exception("Update address is not allowed");
            } catch (java.net.MalformedURLException e) {
                throw new Exception("Update address is not allowed");
            }
            // Optional alternate address (same file, other
            // allow-listed host): used when the primary
            // host's TLS path fails on this network. A bad
            // alternate is ignored, never offered; the
            // SHA-256/signer gates verify the file either
            // way, so the source host cannot substitute it.
            try {
                URL ua = new URL(urlAlt);
                if (!"https".equalsIgnoreCase(ua.getProtocol())
                        || !UpdateLogic.allowedUpdateHost(
                                ua.getHost(), false))
                    urlAlt = "";
            } catch (Exception e) { urlAlt = ""; }
            // Size gate up front: the download loop rejects
            // >MAX_APK only after fetching it, and a missing
            // size breaks resume/storage checks.
            if (size <= 0 || size > MAX_APK)
                throw new Exception("Version file has no valid size, rejected");
            if (code <= 0) code = currentCode() + 1; // name-only file
            if (!dev) {
                recordCheck("update " + name + " found");
                // Stable newer clears the dev marker: forced
                // stable supersedes a dev/pending-dev build.
                clearDevMarker();
            }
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
                newCode = code; newName = name; apkUrl = url;
                apkUrlAlt = urlAlt; sha = s;
                expectedSize = size;
            }
            // Dev is never persisted as a known update: that
            // record is what blocks the old version offline.
            if (!dev) saveKnown();
            errorFromCheck = false;
            if (!knownAlready || phase == Phase.CHECKING
                    || phase == Phase.AVAILABLE) {
                setPhase(Phase.AVAILABLE, null);
                postShow();
            } else refreshUi(true);
        } else if (dev) {
            // No dev update: keep stable known-update, cached
            // APK and dev marker exactly as they are.
            resetDevFlow();
            post(() -> {
                dismissDialog();
                if (act != null) Toast.makeText(act,
                        "No dev update. You're on v" + currentName()
                                + " (" + channelLabel(act) + ")",
                        Toast.LENGTH_LONG).show();
            });
        } else {
            // Not newer (includes a dev build ahead of
            // stable). Only keep blocking on a known update
            // when the known record itself is genuinely
            // newer than installed, code and name agreeing,
            // and this file is older than it — a stale CDN
            // copy must not unblock the old version, and a
            // mixed/dev code must not force a downgrade.
            int known;
            synchronized (Updater.class) { known = newCode; }
            if (offeredNewer()
                    && !UpdateLogic.mayClearKnown(code, known)) {
                recordCheck("update " + newName + " found");
                setPhase(Phase.AVAILABLE, null);
                postShow();
                return;
            }
            // Up to date: the cached update APK/.part (6.5 MB)
            // must not sit in cache forever (storage slimming).
            // A dev build ahead of stable keeps its cache:
            // the cached file may be the next dev update.
            boolean stableBehind = code > 0
                    ? code < currentCode()
                    : UpdateLogic.compareNames(name, currentName()) < 0;
            if (!stableBehind) {
                deleteCached();
                deleteStaleParts(null);
            }
            recordCheck("up to date");
            // Stable caught up to the installed dev build:
            // back to Stable. Older stable keeps the marker.
            if (UpdateLogic.stableClearsDev(false, code, name,
                    sp.getInt("upd_dev_code", 0),
                    currentCode(), currentName()))
                clearDevMarker();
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
    private JSONObject fetchInfo(int attempt, boolean manual,
                                 boolean dev) throws Exception {
        // Dev: version-dev.json only, never Releases Latest.
        if (dev) return fetchDual(DEV_URL, DEV_URL_ALT, attempt);
        // Stable: Releases latest AND version.json, max of
        // both wins. Either alone can lag the other (release
        // published before version.json bump, or the reverse);
        // taking only the first that answers could hide the
        // newer stable or offer an older one. One failing
        // source never blocks the other.
        JSONObject release = null, file = null;
        Exception failure = null;
        try { release = fetchRelease(attempt); }
        catch (Exception e) { failure = e; }
        try {
            file = manual ? fetchDual(UPDATE_URL, UPDATE_URL_ALT, attempt)
                    : fetchOne(UPDATE_URL, attempt);
        } catch (Exception e) { if (failure == null) failure = e; }
        if (release == null && file == null) throw failure;
        if (release == null) return file;
        if (file == null) return release;
        return newerInfo(release, file);
    }

    /** The newer of two version records (code first, then
     *  name; a name-only release record still beats an older
     *  coded file, and vice versa). */
    private static JSONObject newerInfo(JSONObject a, JSONObject b) {
        int ac = a.optInt("versionCode", 0);
        int bc = b.optInt("versionCode", 0);
        if (ac > 0 && bc > 0) return ac >= bc ? a : b;
        int cmp = UpdateLogic.compareNames(
                a.optString("versionName", ""),
                b.optString("versionName", ""));
        if (cmp != 0) return cmp > 0 ? a : b;
        return ac >= bc ? a : b;
    }

    /** Primary + alternate path of the same file: BOTH are
     *  always read and the max wins, so one stale CDN edge
     *  can never hide a published update -- including when
     *  the stale copy is already newer than the installed
     *  build but older than the fresh copy. */
    private JSONObject fetchDual(String primary, String altUrl,
                                 int attempt) throws Exception {
        JSONObject info = null;
        Exception failure = null;
        try { info = fetchOne(primary, attempt); }
        catch (Exception e) { failure = e; }
        try {
            JSONObject alt = fetchOne(altUrl, attempt);
            info = info == null ? alt : newerInfo(info, alt);
        } catch (Exception e) {
            if (info == null) throw failure != null ? failure : e;
            // Primary already answered; alternate is best-effort.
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
        // Strict: only our distribution-v<version> tags
        // (UpdateLogic.releaseVersion, unit-tested).
        String name = UpdateLogic.releaseVersion(
                rel.optString("tag_name", ""));
        if (name == null)
            throw new Exception("Unexpected release tag");
        String sha = UpdateLogic.releaseSha(rel.optString("body", ""));
        org.json.JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            // Only our own release APK for exactly this
            // version, with a SHA-256 in the release body.
            // Anything else (wrong asset name/version, no
            // SHA, no URL/size) throws, and fetchInfo
            // falls back to version.json instead of offering
            // an unverifiable download.
            if (a != null
                    && UpdateLogic.isReleaseApkName(
                            a.optString("name", ""), name)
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

    private static String blockedSuffix() {
        return devMode
                ? "\nYou can Cancel and keep using this version."
                : "\nThe old version stays blocked. Retry to continue.";
    }

    private void startDownloadOrInstall() {
        if (!offeredNewer()) { dropStaleOffer(); return; }
        final int gen = flowGen;
        // Cached, already-verified APK? Skip straight to install.
        setPhase(Phase.VERIFYING, null);
        refreshUi(true);
        new Thread(() -> {
            File apk = cachedApk();
            if (apk.exists() && apk.length() > 0) {
                try {
                    verify(apk, sha);
                    if (downloadAborted(gen)) return;
                    downloaded = totalBytes = apk.length();
                    setPhase(Phase.READY, null);
                    postAutoInstall(gen);
                    return;
                } catch (Exception bad) {
                    deleteCached(); // corrupt/stale cache: fetch fresh below
                } catch (Throwable bad) {
                    // Error (e.g. missing API class on an old
                    // box), not a bad file: re-downloading
                    // would hit the same wall. ERROR + Retry,
                    // never a thread dying in VERIFYING.
                    if (downloadAborted(gen)) return;
                    errorFromCheck = false;
                    setPhase(Phase.ERROR, "Verify failed: "
                            + friendly(bad) + blockedSuffix());
                    postShow();
                    return;
                }
            }
            download(gen);
        }, "update-verify-cache").start();
    }

    private void download(final int gen) {
        setPhase(Phase.DOWNLOADING, null);
        downloadNote = "";
        refreshUi(true);
        new Thread(() -> {
            // .part is keyed by SHA (partFile): a partial from
            // another version can never be resumed into this
            // one. Stale keyed/legacy partials are deleted.
            deleteStaleParts(sha);
            File part = partFile();
            try {
                // Automatic resume-retries: a TLS reset or
                // dropped connection (GitHub redirect chain)
                // resumes the .part instead of failing the
                // update; attempts alternate primary and
                // alternate address when one is published.
                // Certificate-validation and other permanent
                // failures surface at once (UpdateLogic).
                int attempts = UpdateLogic.downloadAttempts();
                for (int attempt = 1; ; attempt++) {
                    String url = UpdateLogic.downloadUrlForAttempt(
                            apkUrl, apkUrlAlt, attempt);
                    try {
                        downloadOnce(url, part, gen);
                        break;
                    } catch (Throwable e) {
                        if (flowStale(gen)) throw e;
                        if (attempt >= attempts
                                || !UpdateLogic.downloadRetryable(
                                        e.getClass().getName(),
                                        e.getMessage()))
                            throw e;
                        downloadNote = "retry " + (attempt + 1)
                                + "/" + attempts;
                        refreshUi(true);
                        try {
                            // Chunked so dev Cancel during
                            // backoff aborts promptly.
                            long wait = UpdateLogic
                                    .retryDelayMs(attempt);
                            while (wait > 0 && !flowStale(gen)) {
                                long step = Math.min(wait, 250);
                                Thread.sleep(step);
                                wait -= step;
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw e;
                        }
                        if (flowStale(gen))
                            throw new Exception("dev-cancelled");
                    }
                }
                downloadNote = "";

                if (downloadAborted(gen)) return;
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
                if (downloadAborted(gen)) return;
                downloaded = totalBytes = apk.length();
                setPhase(Phase.READY, null);
                postAutoInstall(gen);
            } catch (Throwable e) {
                downloadNote = "";
                if (downloadAborted(gen)) return;
                // Throwable, not Exception: an Error (missing
                // API class on an old box) must land in ERROR
                // with Retry, not kill the thread in
                // DOWNLOADING/VERIFYING forever.
                // Partial .part is kept so Retry resumes where it stopped.
                errorFromCheck = false;
                setPhase(Phase.ERROR, "Download failed: " + friendly(e)
                        + blockedSuffix());
                postShow();
            }
        }, "update-download").start();
    }

    /** One download attempt from url, resuming the .part.
     *  Returns only with a complete file of expectedSize;
     *  anything else throws (retryable or not, per
     *  UpdateLogic.downloadRetryable). */
    private void downloadOnce(String url, File part, int gen) throws Exception {
        long have = part.exists() ? part.length() : 0;
        if (expectedSize > 0 && have >= expectedSize) { part.delete(); have = 0; }
        checkStorage(expectedSize > 0 ? expectedSize - have : 8L * 1024 * 1024);

        // One clean restart if a 206 range does not
        // match the resume offset (below).
        for (int restart = 0; ; restart++) {
            HttpURLConnection conn = openAllowed(url, false,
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
                    if (flowStale(gen))
                        throw new Exception("dev-cancelled");
                    fos.write(buf, 0, n);
                    downloaded += n;
                    if (downloaded > MAX_APK)
                        throw new Exception("Update file is too big, rejected");
                    refreshUi(false); // throttled
                }
                fos.flush();
                // Durable before the rename to
                // update.apk: a power cut must not
                // publish a torn file as complete.
                fos.getFD().sync();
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
    }

    /** 206 Content-Range gate; pure logic in
     *  UpdateLogic.rangeMatches (unit-tested). */
    private static boolean rangeMatches(String header, long have,
                                        long expectedSize) {
        return UpdateLogic.rangeMatches(header, have, expectedSize);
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
        // Archive signingInfo is null on API 28/29 (and some
        // API 33 builds) when only GET_SIGNING_CERTIFICATES is
        // passed: getPackageArchiveInfo only fills it when
        // GET_SIGNATURES is also requested. That made every
        // correctly signed update read as signer mismatch on
        // Android 9 boxes. Always ask for both; signerSha
        // falls back to the legacy signatures array.
        int sigFlag = PackageManager.GET_SIGNATURES
                | (Build.VERSION.SDK_INT >= 28
                        ? PackageManager.GET_SIGNING_CERTIFICATES : 0);
        PackageInfo info = pm.getPackageArchiveInfo(
                apk.getAbsolutePath(), sigFlag);
        if (info == null) throw new Exception("Downloaded file is not a valid app");
        if (!act.getPackageName().equals(info.packageName))
            throw new Exception("Downloaded file is a different app, rejected");
        int code = (int) (Build.VERSION.SDK_INT >= 28
                ? info.getLongVersionCode() : info.versionCode);
        if (code <= currentCode()
                || (info.versionName != null
                        && UpdateLogic.compareNames(
                                info.versionName, currentName()) < 0))
            throw new Exception("Downloaded file is not newer than the installed version");
        // The APK must be exactly the version the metadata
        // named (stable version.json / release tag / dev
        // file), not merely some newer build.
        if (!newName.isEmpty() && info.versionName != null
                && !newName.equals(info.versionName))
            throw new Exception("Downloaded file is not version "
                    + newName + ", rejected");
        String mine = signerSha(pm.getPackageInfo(
                act.getPackageName(), sigFlag));
        String theirs = signerSha(info);
        // Signer gate, fail-closed: the archive signer must
        // be readable AND equal the pinned release signer.
        // An unreadable signer is a rejection, not a pass --
        // SHA-256 alone only proves the file matches the
        // metadata, not who signed it.
        if (theirs == null)
            throw new Exception("Signing certificate unreadable, rejected");
        if (!PINNED_SIGNER_SHA256.equals(theirs))
            throw new Exception("Signing certificate does not match, rejected");
        if (mine != null && !mine.equals(theirs))
            throw new Exception("Installed app signer differs, rejected");
    }

    private static String signerSha(PackageInfo pi) throws Exception {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs == null || sigs.length == 0)
                sigs = pi.signingInfo.getSigningCertificateHistory();
        }
        // Fallback: archive signingInfo is null on API 28/29;
        // the v1/JAR cert in signatures is populated there and
        // is the same certificate (APK is v1+v2+v3 signed).
        if (sigs == null || sigs.length == 0) sigs = pi.signatures;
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
        // Never install a record that is not ahead of
        // installed, whatever phase/metadata produced it.
        // verify() re-checks the APK itself as well.
        if (!offeredNewer()) { dropStaleOffer(); return; }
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
            Uri uri = CacheFileProvider.uriForFile(act, apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            java.util.List<String> pkgs = new java.util.ArrayList<>();
            for (ResolveInfo ri : act.getPackageManager()
                    .queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY))
                if (ri.activityInfo != null) pkgs.add(ri.activityInfo.packageName);
            String pick = UpdateLogic.preferredInstaller(pkgs);
            if (pick == null) throw new Exception("no package installer found");
            i.setPackage(pick);
            // ClipData carries the URI grant to the installer
            // on Android 11+ / OEM builds that ignore the
            // intent-data grant alone.
            i.setClipData(ClipData.newUri(
                    act.getContentResolver(), "update", uri));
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
            synchronized (Updater.class) {
                phase = Phase.IDLE;
                devMode = false;
                devDismissed = false;
                installerLaunched = false;
                flowGen++;
                clearMetadataLocked();
            }
            try {
                ctx.getSharedPreferences("muse", Activity.MODE_PRIVATE)
                        .edit().remove("upd_code").remove("upd_name")
                        .remove("upd_url").remove("upd_url_alt")
                        .remove("upd_sha").remove("upd_size").apply();
            } catch (Exception ignored) { }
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
                : "Install failed" + (msg == null || msg.isEmpty() ? ""
                        : ": " + UpdateLogic.sanitizeError(msg))
                        + ". Tap Install to try again.";
        if (devMode && devDismissed) {
            // User closed the dev box: report, never pop it back.
            // checkDev() re-shows READY for a retry.
            try { Toast.makeText(ctx, error, Toast.LENGTH_LONG).show(); }
            catch (Exception ignored) { }
            return;
        }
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
            // Last gate before paint: an available/ready/
            // permission box for a record not ahead of
            // installed (dev ahead of stable, mixed
            // metadata) is dropped, never shown as required.
            synchronized (Updater.class) {
                if ((phase == Phase.AVAILABLE
                        || phase == Phase.READY
                        || phase == Phase.PERMISSION)
                        && !offeredNewer()) {
                    dropStaleOffer();
                    return;
                }
            }
            if (dialog != null && dialog.isShowing()) {
                // Mode can differ from creation (dev vs stable).
                dialog.setCancelable(devMode);
                dialog.setCanceledOnTouchOutside(devMode);
                refreshUi(true);
                return;
            }

            LinearLayout root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(Ui.round(act, Ui.SURF, Ui.LINE, 12));
            int p = Ui.dp(act, 28);
            root.setPadding(p, p, p, p);

            titleTv = Ui.text(act, devMode ? "Dev update"
                    : "Update required", 26, Ui.TXT, true);
            root.addView(titleTv);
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
            closeBtn = Ui.button(act, devMode ? "Cancel" : "Exit");
            closeBtn.setOnClickListener(v -> {
                if (devMode) cancelDev();
                else if (act != null) act.finishAffinity();
            });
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
            // Stable forced: Back/touch-outside do nothing.
            // Dev optional: both cancel (cancelDev).
            dialog.setCancelable(devMode);
            dialog.setCanceledOnTouchOutside(devMode);
            dialog.setOnCancelListener(d -> { if (devMode) cancelDev(); });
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
        if ((ph == Phase.AVAILABLE || ph == Phase.READY
                || ph == Phase.PERMISSION)
                && !offeredNewer()) {
            dropStaleOffer();
            return;
        }
        switch (ph) {
            case AVAILABLE: {
                Updater u = new Updater(act);
                // Confirming dev persists the channel marker;
                // cancelling the confirmation persists nothing.
                if (devMode) u.saveDevMarker(newCode);
                u.startDownloadOrInstall();
                break;
            }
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
                if (devMode && errorFromCheck) {
                    synchronized (Updater.class) { phase = Phase.IDLE; }
                    u.checkDev();
                } else if (offeredNewer() && !apkUrl.isEmpty())
                    u.startDownloadOrInstall();
                else if (devMode) {
                    synchronized (Updater.class) { phase = Phase.IDLE; }
                    u.checkDev();
                } else {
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
            Phase ph; String err, nm; boolean dev;
            long dl, tot;
            synchronized (Updater.class) {
                ph = phase; err = error; nm = newName; dl = downloaded; tot = totalBytes;
                dev = devMode;
            }
            if (titleTv != null) titleTv.setText(dev ? "Dev update"
                    : "Update required");
            Object rootTag = dialog.getWindow().getDecorView().getTag();
            if (rootTag instanceof View && ((View) rootTag).getTag() instanceof TextView) {
                ((TextView) ((View) rootTag).getTag()).setText(
                        (nm.isEmpty() ? "You have v" + currentNameStatic()
                                : UpdateLogic.versionLine(
                                        currentNameStatic(), nm, dev))
                                + "\nYour accounts and history stay.");
            }
            String status, detail, primary;
            boolean busy = false, determinate = true;
            int progress = 0;
            switch (ph) {
                case CHECKING:
                    status = dev ? "Checking for dev updates…"
                            : "Checking for updates…";
                    detail = "Please wait."; primary = "Checking…";
                    busy = true; determinate = false; break;
                case AVAILABLE:
                    status = dev ? "A dev version is available. Install it?"
                            : "A new version is ready to download.";
                    detail = (expectedSize > 0
                            ? "Size: " + mb(expectedSize) : "")
                            + (dev ? (expectedSize > 0 ? "  ·  " : "")
                                    + "Optional. Stable updates still apply."
                                    : "");
                    primary = dev ? "Install dev update" : "Update now";
                    break;
                case DOWNLOADING:
                    status = "Downloading update…";
                    if (tot > 0) {
                        progress = (int) Math.min(1000, dl * 1000 / tot);
                        detail = pctOf(dl, tot) + "%  ·  " + mb(dl) + " of " + mb(tot);
                    } else {
                        determinate = false;
                        detail = mb(dl) + " downloaded";
                    }
                    if (!downloadNote.isEmpty())
                        detail += "  ·  " + downloadNote;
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
            closeBtn.setText(!dev ? "Exit"
                    : (ph == Phase.READY || ph == Phase.PERMISSION
                            || ph == Phase.INSTALLING)
                            ? "Close" : "Cancel");
            primaryBtn.setText(primary);
            primaryBtn.setEnabled(!busy);
            primaryBtn.setAlpha(busy ? 0.5f : 1f);
            closeBtn.setEnabled(true);
            // Never move focus to Exit/Cancel automatically:
            // Update now -> busy -> focus on Exit -> one stray
            // OK (bounce/double press) exited the whole app.
            // Busy clears primary focus; Exit is deliberate
            // D-pad/touch only. After busy, primary refocuses
            // only when nothing is focused (user focus kept).
            if (busy && primaryBtn.isFocused())
                primaryBtn.clearFocus();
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
    private void postAutoInstall(int gen) {
        if (downloadAborted(gen)) return;
        if (!offeredNewer()) { dropStaleOffer(); return; }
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
        int code = sp.getInt("upd_code", 0);
        String name = sp.getString("upd_name", "");
        // A persisted record at/behind installed (a dev
        // install superseded it, or code/name disagree)
        // is dead: clear it instead of offering a
        // downgrade offline. Static metadata is reset
        // either way so no stale record survives the load.
        if (!UpdateLogic.isNewer(code, name,
                currentCode(), currentName())) {
            clearKnown();
            return;
        }
        synchronized (Updater.class) {
            newCode = code;
            newName = name;
            apkUrl = sp.getString("upd_url", "");
            apkUrlAlt = sp.getString("upd_url_alt", "");
            sha = sp.getString("upd_sha", "");
            expectedSize = sp.getLong("upd_size", 0);
        }
    }

    private void saveKnown() {
        if (!offeredNewer()) return;
        synchronized (Updater.class) {
            sp.edit().putInt("upd_code", newCode).putString("upd_name", newName)
                    .putString("upd_url", apkUrl)
                    .putString("upd_url_alt", apkUrlAlt)
                    .putString("upd_sha", sha)
                    .putLong("upd_size", expectedSize).apply();
        }
    }

    private void clearKnown() {
        sp.edit().remove("upd_code").remove("upd_name").remove("upd_url")
                .remove("upd_url_alt")
                .remove("upd_sha").remove("upd_size").apply();
        synchronized (Updater.class) { clearMetadataLocked(); }
    }

    private int currentCode() { return currentCodeStatic(); }

    private static int currentCodeStatic() {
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

    /** Friendly, address-free error text; pure logic in
     *  UpdateLogic.friendlyError (unit-tested). Exception
     *  messages carry hosts/IPs/URLs and must never
     *  surface an address in the update box. */
    private static String friendly(Throwable e) {
        if (e == null) return "Unknown error.";
        return UpdateLogic.friendlyError(
                e.getClass().getName(), e.getMessage());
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
                // No host in the message: it reaches the UI.
                throw new Exception("Update address is not allowed");
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            if (conn instanceof HttpsURLConnection) {
                // TLS 1.2/1.3 explicitly: GitHub requires
                // 1.2+, old Android may not enable it by
                // default. Default trust manager and
                // hostname verification are untouched.
                try {
                    ((HttpsURLConnection) conn)
                            .setSSLSocketFactory(tlsFactory());
                } catch (Throwable ignored) { }
            }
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


    private static SSLSocketFactory tlsFactoryCache;

    private static synchronized SSLSocketFactory tlsFactory() {
        if (tlsFactoryCache == null)
            tlsFactoryCache = new TlsSocketFactory(
                    (SSLSocketFactory) SSLSocketFactory.getDefault());
        return tlsFactoryCache;
    }

    /** Delegating factory that enables TLS 1.2/1.3 on
     *  every socket it creates. Everything else (trust,
     *  ciphers, hostname checks by the connection) is
     *  the platform default. */
    private static final class TlsSocketFactory
            extends SSLSocketFactory {
        private final SSLSocketFactory base;
        TlsSocketFactory(SSLSocketFactory base) { this.base = base; }

        private Socket enable(Socket s) {
            if (s instanceof SSLSocket) {
                SSLSocket ssl = (SSLSocket) s;
                String[] protos = UpdateLogic.tlsProtocols(
                        ssl.getSupportedProtocols());
                if (protos.length > 0)
                    ssl.setEnabledProtocols(protos);
            }
            return s;
        }
        @Override public String[] getDefaultCipherSuites() {
            return base.getDefaultCipherSuites();
        }
        @Override public String[] getSupportedCipherSuites() {
            return base.getSupportedCipherSuites();
        }
        @Override public Socket createSocket(Socket s, String host,
                int port, boolean autoClose) throws IOException {
            return enable(base.createSocket(s, host, port, autoClose));
        }
        @Override public Socket createSocket(String host, int port)
                throws IOException {
            return enable(base.createSocket(host, port));
        }
        @Override public Socket createSocket(String host, int port,
                InetAddress local, int localPort) throws IOException {
            return enable(base.createSocket(host, port, local, localPort));
        }
        @Override public Socket createSocket(InetAddress host, int port)
                throws IOException {
            return enable(base.createSocket(host, port));
        }
        @Override public Socket createSocket(InetAddress addr, int port,
                InetAddress local, int localPort) throws IOException {
            return enable(base.createSocket(addr, port, local, localPort));
        }
    }

    /** Host allow-list; pure logic in
     *  UpdateLogic.allowedUpdateHost (unit-tested). */
    private static boolean allowedHost(String host, boolean start) {
        return UpdateLogic.allowedUpdateHost(host, start);
    }
}
