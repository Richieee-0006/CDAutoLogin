package cz.mamstylcendy.cdautologin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Restores {@link CaptivePortalMonitor} and {@link BackgroundLoginWorker} after reboot or app update.
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            Log.w(TAG, "Ignoring unexpected action: " + action);
            return;
        }

        Log.i(TAG, "Restoring CDAutoLogin monitors after " + action);
        Context appContext = context.getApplicationContext();
        CaptivePortalMonitor.register(appContext);
        BackgroundLoginWorker.registerIfNotPresent(appContext);
    }
}
