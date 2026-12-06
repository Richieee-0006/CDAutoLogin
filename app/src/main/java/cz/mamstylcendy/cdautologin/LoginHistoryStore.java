package cz.mamstylcendy.cdautologin;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Stores lightweight status of the last CDWiFi auto-login attempt and validated portal URL
 * for display in {@link MainActivity}.
 */
public final class LoginHistoryStore {

    public static final String DEFAULT_PORTAL_URL = "http://cdwifi.cz/captive";
    public static final String DEFAULT_TERMS_URL = "http://cdwifi.cz/page/pages.static.terms";

    private static final String PREFS_NAME = "cdwifi_login_history";
    private static final String KEY_LAST_SUCCESS_MS = "last_success_ms";
    private static final String KEY_LAST_PORTAL_TYPE = "last_portal_type";
    private static final String KEY_LAST_PORTAL_URL = "last_portal_url";

    private LoginHistoryStore() {
    }

    public static void recordSuccess(@NonNull Context context, @NonNull CDCaptiveType type, @Nullable String portalUrl) {
        SharedPreferences.Editor editor = prefs(context).edit()
                .putLong(KEY_LAST_SUCCESS_MS, System.currentTimeMillis())
                .putString(KEY_LAST_PORTAL_TYPE, type.name());
        if (CDWiFiLoginImpl.isSafePortalUrl(portalUrl)) {
            editor.putString(KEY_LAST_PORTAL_URL, portalUrl);
        }
        editor.apply();
    }

    public static void recordDetectedPortalUrl(@NonNull Context context, @Nullable String portalUrl) {
        if (CDWiFiLoginImpl.isSafePortalUrl(portalUrl)) {
            prefs(context).edit().putString(KEY_LAST_PORTAL_URL, portalUrl).apply();
        }
    }

    public static long getLastSuccessTimeMs(@NonNull Context context) {
        return prefs(context).getLong(KEY_LAST_SUCCESS_MS, 0L);
    }

    @Nullable
    public static CDCaptiveType getLastPortalType(@NonNull Context context) {
        String raw = prefs(context).getString(KEY_LAST_PORTAL_TYPE, null);
        if (raw == null) {
            return null;
        }
        try {
            return CDCaptiveType.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @NonNull
    public static String getSafePortalUrl(@NonNull Context context) {
        String saved = prefs(context).getString(KEY_LAST_PORTAL_URL, null);
        return CDWiFiLoginImpl.isSafePortalUrl(saved) ? saved : DEFAULT_PORTAL_URL;
    }

    private static SharedPreferences prefs(@NonNull Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
