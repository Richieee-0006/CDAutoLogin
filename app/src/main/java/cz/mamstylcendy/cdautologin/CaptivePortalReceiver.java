package cz.mamstylcendy.cdautologin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.VisibleForTesting;
import androidx.core.content.IntentCompat;

/**
 * Receives system {@link ConnectivityManager#EXTRA_NETWORK} broadcasts for captive-portal Wi-Fi
 * networks (including non-default Wi-Fi while mobile data is active) and enqueues an expedited
 * login worker bound to that exact {@link Network}.
 */
public class CaptivePortalReceiver extends BroadcastReceiver {

    private static final String TAG = "CaptivePortalReceiver";
    public static final String ACTION_CAPTIVE_PORTAL_NETWORK =
            "cz.mamstylcendy.cdautologin.action.CAPTIVE_PORTAL_NETWORK";

    private static final String PREFS_NAME = "cdwifi_monitor_state";
    private static final String KEY_LAST_HANDLE = "last_trigger_handle";
    private static final String KEY_LAST_ELAPSED_MS = "last_trigger_elapsed_ms";
    static final long DEDUPE_WINDOW_MS = 5_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        if (!ACTION_CAPTIVE_PORTAL_NETWORK.equals(intent.getAction())) {
            Log.w(TAG, "Ignoring unexpected broadcast action: " + intent.getAction());
            return;
        }

        Network network = IntentCompat.getParcelableExtra(
                intent, ConnectivityManager.EXTRA_NETWORK, Network.class);
        if (network == null) {
            return;
        }

        ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return;
        }

        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null
                || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) {
            return;
        }

        long handle = network.getNetworkHandle();
        if (isDuplicateTrigger(context, handle, SystemClock.elapsedRealtime())) {
            Log.d(TAG, "Skipping duplicate captive trigger for network handle " + handle);
            return;
        }

        Log.i(TAG, "Detected captive Wi-Fi network (handle=" + handle + "), enqueuing login worker.");
        BackgroundLoginWorker.runForNetwork(context.getApplicationContext(), handle);
    }

    @VisibleForTesting
    static boolean isDuplicateTrigger(Context context, long networkHandle, long nowElapsedMs) {
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long prevHandle = prefs.getLong(KEY_LAST_HANDLE, -1L);
        long prevTime = prefs.getLong(KEY_LAST_ELAPSED_MS, -1L);
        if (prevHandle == networkHandle && prevTime >= 0 && (nowElapsedMs - prevTime) < DEDUPE_WINDOW_MS && nowElapsedMs >= prevTime) {
            return true;
        }
        prefs.edit()
                .putLong(KEY_LAST_HANDLE, networkHandle)
                .putLong(KEY_LAST_ELAPSED_MS, nowElapsedMs)
                .apply();
        return false;
    }
}
