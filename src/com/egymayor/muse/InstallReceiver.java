package com.egymayor.muse;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** PackageInstaller session status -> Updater (system Install prompt,
 *  no "Open with / Just once / Always" chooser). */
public class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        if (intent != null) Updater.onInstallStatus(ctx, intent);
    }
}
