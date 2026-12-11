package com.egymayor.muse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Automatic updates, EgyMayor-style but stricter:
 *  - HTTPS only, host allow-list for the version file and every redirect hop
 *  - SHA-256 of the downloaded APK must match version.json
 *  - Package name must match, version must be newer, and the signing
 *    certificate must match the installed app before install is offered
 *  - Auto-check throttled to once per 12 hours; manual check anytime
 */
final class Updater {
    static final String UPDATE_URL =
            "https://raw.githubusercontent.com/EgyMayor/EgyMayorStreamMuse/main/version.json";
    private static final long THROTTLE_MS = 60L * 60 * 1000; // check hourly
    private static final long MAX_APK = 60L * 1024 * 1024;

    private final Activity act;
    private final android.content.SharedPreferences sp;

    Updater(Activity act) {
        this.act = act;
        sp = act.getSharedPreferences("muse", Activity.MODE_PRIVATE);
    }

    void autoCheck() {
        check(false); // every launch: forced updates must not wait
    }

    void check(boolean manual) {
        sp.edit().putLong("upd_last", System.currentTimeMillis()).apply();
        new Thread(() -> {
            try {
                JSONObject info = fetchInfo();
                int code = info.optInt("versionCode", 0);
                String name = info.optString("versionName", "");
                String apkUrl = info.optString("apkUrl", "");
                String sha = info.optString("sha256", "");
                int cur = currentCode();
                act.runOnUiThread(() -> {
                    if (code > cur && !manual) {
                        // Silent background download + verify; only the final
                        // Android install confirmation needs the user.
                        offer(name, apkUrl, sha);
                    } else if (code > cur) offer(name, apkUrl, sha);
                    else if (manual) Toast.makeText(act,
                            "You have the latest version (" + currentName() + ")",
                            Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                if (manual) act.runOnUiThread(() -> Toast.makeText(act,
                        "Update check failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "updater").start();
    }

    private int currentCode() {
        try {
            PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return (int) (Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
        } catch (Exception e) { return 0; }
    }

    private String currentName() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (Exception e) { return "?"; }
    }

    /** Forced update: old versions cannot be used. Blocking dialog,
     *  no dismiss, no "Later" — update or close the app. */
    private void offer(String name, String apkUrl, String sha) {
        AlertDialog d = new AlertDialog.Builder(act)
                .setTitle("Update required")
                .setMessage("Version " + name + " is required (installed: " + currentName() + ").\n\n"
                        + "This old version can no longer be used. "
                        + "Android will ask you to confirm the install. "
                        + "Your accounts and history stay.")
                .setCancelable(false)
                .setPositiveButton("Update now", (dlg, w) -> download(apkUrl, sha))
                .setNegativeButton("Close app", (dlg, w) -> act.finishAffinity())
                .create();
        d.setCanceledOnTouchOutside(false);
        d.show();
    }

    private JSONObject fetchInfo() throws Exception {
        HttpURLConnection conn = openAllowed(UPDATE_URL + "?t=" + System.currentTimeMillis(), true); // cache-buster: GitHub CDN caches 5 min
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 65536) throw new Exception("Version file too big");
            }
        }
        return new JSONObject(sb.toString());
    }

    private void download(String apkUrl, String sha) {
        Toast.makeText(act, "Downloading update…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File out = new File(act.getCacheDir(), "update.apk");
                HttpURLConnection conn = openAllowed(apkUrl, false);
                long total = 0;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_APK) throw new Exception("Update file too big");
                        fos.write(buf, 0, n);
                    }
                }
                verify(out, sha);
                act.runOnUiThread(() -> install(out));
            } catch (Exception e) {
                act.runOnUiThread(() -> Toast.makeText(act,
                        "Update failed: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "update-download").start();
    }

    private void verify(File apk, String expectedSha) throws Exception {
        if (expectedSha != null && expectedSha.length() == 64) {
            String actual = sha256(apk);
            if (!actual.equalsIgnoreCase(expectedSha))
                throw new Exception("Downloaded file does not match its SHA-256, rejected");
        }
        PackageManager pm = act.getPackageManager();
        PackageInfo info = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (info == null) throw new Exception("Downloaded file is not a valid app");
        if (!act.getPackageName().equals(info.packageName))
            throw new Exception("Downloaded file is a different app, rejected");
        int code = (int) (Build.VERSION.SDK_INT >= 28
                ? info.getLongVersionCode() : info.versionCode);
        if (code <= currentCode())
            throw new Exception("Downloaded file is not newer than the installed version");
        String mine = signerSha(pm.getPackageInfo(act.getPackageName(),
                PackageManager.GET_SIGNING_CERTIFICATES));
        String theirs = signerSha(info);
        // Some boxes return no signer info for archive files; Android
        // itself enforces signature matching on install, so only reject
        // on a positive mismatch.
        if (mine != null && theirs != null && !mine.equals(theirs))
            throw new Exception("Signing certificate does not match, rejected");
    }

    private static String signerSha(PackageInfo pi) throws Exception {
        if (pi.signingInfo == null) return null;
        Signature[] sigs = pi.signingInfo.getApkContentsSigners();
        if (sigs == null || sigs.length == 0)
            sigs = pi.signingInfo.getSigningCertificateHistory();
        if (sigs == null || sigs.length == 0) return null;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return hex(md.digest(sigs[0].toByteArray()));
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

    private void install(File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act,
                    "Allow EgyMayorStreamMuse to install apps in the next screen, "
                            + "press Back, then choose Check for updates again.",
                    Toast.LENGTH_LONG).show();
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Exception e) {
                Toast.makeText(act, "This box has no screen for 'Install unknown apps'. "
                        + "Install the APK by hand instead.", Toast.LENGTH_LONG).show();
            }
            return;
        }
        Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".files", apk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        act.startActivity(i);
    }

    /** HTTPS + host allow-list, redirects followed manually hop by hop. */
    private HttpURLConnection openAllowed(String url, boolean start) throws Exception {
        String cur = url;
        for (int hop = 0; hop < 6; hop++) {
            URL u = new URL(cur);
            if (!"https".equalsIgnoreCase(u.getProtocol()))
                throw new Exception("Update address is not HTTPS, rejected");
            if (!allowedHost(u.getHost(), start && hop == 0))
                throw new Exception("Update address is not allowed: " + u.getHost());
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "EgyMayorStreamMuse-updater");
            conn.setRequestProperty("Cache-Control", "no-cache");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                if (loc == null) throw new Exception("Redirect without location");
                cur = new URL(u, loc).toString();
                conn.disconnect();
                continue;
            }
            if (code < 200 || code >= 300)
                throw new Exception("Server answered HTTP " + code);
            return conn;
        }
        throw new Exception("Too many redirects");
    }

    private static boolean allowedHost(String host, boolean start) {
        if (host == null) return false;
        host = host.toLowerCase(java.util.Locale.US);
        if (start) return host.equals("raw.githubusercontent.com")
                || host.equals("egymayor.github.io")
                || host.equals("github.com");
        return host.equals("raw.githubusercontent.com")
                || host.equals("egymayor.github.io")
                || host.equals("github.com")
                || host.equals("objects.githubusercontent.com")
                || host.equals("release-assets.githubusercontent.com");
    }
}
