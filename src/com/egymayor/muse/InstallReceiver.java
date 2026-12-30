package com.egymayor.muse;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** PackageInstaller session status -> Updater (system Install prompt,
 *  no "Open with / Just once / Always" chooser).
 *  Manifest: exported=false, reached only by our own explicit
 *  PendingIntent (mutable, so the installer can fill in the
 *  status extras). Still exact-action gated: the old code
 *  forwarded ANY intent, and Updater.onInstallStatus defaults
 *  a missing status extra to STATUS_FAILURE, which triggers
 *  the fallback installer / failure dialog -- a stray or
 *  malformed broadcast must not read as a failed install. */
public class InstallReceiver extends BroadcastReceiver {
    /** Must match Updater.INSTALL_ACTION (the action set on
     *  the session-commit PendingIntent); pinned against
     *  Updater.java by tests/manifest_test.py. */
    static final String INSTALL_ACTION =
            "com.egymayor.muse.INSTALL_STATUS";

    /** Pure gate (host-tested in tests/AuditTest.java). */
    static boolean accepts(String action) {
        return INSTALL_ACTION.equals(action);
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        if (ctx == null || intent == null
                || !accepts(intent.getAction())) return;
        try {
            Updater.onInstallStatus(ctx, intent);
        } catch (Throwable ignored) {
            // Malformed status extras (wrong parcelable type
            // from an OEM installer) must not crash the
            // receiver; Updater's dialog/phase stays as-is
            // and the user can tap Install again.
        }
    }
}
