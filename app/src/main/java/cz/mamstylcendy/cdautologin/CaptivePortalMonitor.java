package cz.mamstylcendy.cdautologin;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;

/**
 * Registers a system-managed {@link PendingIntent} network callback so Android wakes up
 * {@link CaptivePortalReceiver} when a Wi-Fi captive portal connects even while cellular
 * mobile data remains the default active network.
 */
public final class CaptivePortalMonitor {

    private static final String TAG = "CaptivePortalMonitor";
    static final int REQUEST_CODE_CAPTIVE_PORTAL = 1001;

    private CaptivePortalMonitor() {
    }

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;
    }

    @VisibleForTesting
    @NonNull
    static PendingIntent createPendingIntent(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        // Explicit intent targeting non-exported receiver prevents PendingIntent hijacking on API 34+.
        Intent intent = new Intent(appContext, CaptivePortalReceiver.class);
        intent.setAction(CaptivePortalReceiver.ACTION_CAPTIVE_PORTAL_NETWORK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(appContext, REQUEST_CODE_CAPTIVE_PORTAL, intent, flags);
    }

    public static boolean register(@NonNull Context context) {
        if (!isSupported()) {
            return false;
        }
        ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return false;
        }

        PendingIntent pendingIntent = createPendingIntent(context);
        // Unregister prior callback first to stay well below Android's 100-callback per-UID limit.
        try {
            cm.unregisterNetworkCallback(pendingIntent);
        } catch (IllegalArgumentException | SecurityException ignored) {
            // No prior registration or already removed.
        }

        NetworkRequest primary = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .build();

        try {
            cm.registerNetworkCallback(primary, pendingIntent);
            Log.i(TAG, "Registered captive-portal PendingIntent callback.");
            return true;
        } catch (IllegalArgumentException ex) {
            Log.w(TAG, "OEM rejected CAPTIVE_PORTAL capability in NetworkRequest; falling back to Wi-Fi internet filter.", ex);
        } catch (RuntimeException ex) {
            Log.e(TAG, "Failed to register primary network callback.", ex);
            return false;
        }

        NetworkRequest fallback = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        try {
            cm.registerNetworkCallback(fallback, pendingIntent);
            Log.i(TAG, "Registered fallback Wi-Fi PendingIntent callback.");
            return true;
        } catch (RuntimeException ex) {
            Log.e(TAG, "Failed to register fallback network callback.", ex);
            return false;
        }
    }
}
