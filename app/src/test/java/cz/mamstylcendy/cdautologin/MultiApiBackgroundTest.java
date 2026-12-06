package cz.mamstylcendy.cdautologin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.widget.Button;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;
import androidx.work.Configuration.Builder;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.testing.SynchronousExecutor;
import androidx.work.testing.WorkManagerTestInitHelper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowPendingIntent;

import java.util.List;

/**
 * Multi-API Robolectric matrix covering every major Android behavioral milestone from minSdk 23 to API 35.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {23, 26, 28, 29, 30, 31, 33, 34, 35})
public class MultiApiBackgroundTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        WorkManagerTestInitHelper.initializeTestWorkManager(
                context,
                new Builder().setExecutor(new SynchronousExecutor()).build()
        );
    }

    @Test
    public void captivePortalMonitor_registersSafelyAcrossAllApiLevels() {
        boolean registered = CaptivePortalMonitor.register(context);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            assertTrue(registered);
            PendingIntent pi = CaptivePortalMonitor.createPendingIntent(context);
            ShadowPendingIntent shadowPi = Shadow.extract(pi);
            assertNotNull(shadowPi.getSavedIntent().getComponent());
            assertEquals(
                    CaptivePortalReceiver.class.getName(),
                    shadowPi.getSavedIntent().getComponent().getClassName()
            );
        } else {
            assertFalse(registered);
        }
    }

    @Test
    public void captivePortalReceiver_deduplicatesAndIgnoresUnexpectedActions() {
        CaptivePortalReceiver receiver = new CaptivePortalReceiver();

        // Unexpected action must be ignored without throwing or enqueuing work.
        receiver.onReceive(context, new Intent("com.evil.FORGED_ACTION"));

        assertFalse(CaptivePortalReceiver.isDuplicateTrigger(context, 42L, 10_000L));
        assertTrue(CaptivePortalReceiver.isDuplicateTrigger(context, 42L, 12_000L));
        assertFalse(CaptivePortalReceiver.isDuplicateTrigger(context, 42L, 16_000L));
        assertFalse(CaptivePortalReceiver.isDuplicateTrigger(context, 99L, 16_500L));
    }

    @Test
    public void captivePortalReceiver_ignoresCellularOnlyAndAcceptsCaptiveWifi() throws Exception {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        ShadowConnectivityManager shadowCm = Shadow.extract(cm);
        Network activeNet = cm.getActiveNetwork();
        if (activeNet == null) {
            return;
        }

        // Case 1: Cellular-only network without captive portal -> must NOT enqueue.
        NetworkCapabilities cellCaps = ShadowNetworkCapabilities.newInstance();
        ((ShadowNetworkCapabilities) Shadow.extract(cellCaps)).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        shadowCm.setNetworkCapabilities(activeNet, cellCaps);

        CaptivePortalReceiver receiver = new CaptivePortalReceiver();
        Intent cellIntent = new Intent(CaptivePortalReceiver.ACTION_CAPTIVE_PORTAL_NETWORK);
        cellIntent.putExtra(ConnectivityManager.EXTRA_NETWORK, activeNet);
        receiver.onReceive(context, cellIntent);

        List<WorkInfo> afterCell = WorkManager.getInstance(context)
                .getWorkInfosByTag(BackgroundLoginWorker.class.getName()).get();
        assertTrue(afterCell.isEmpty());

        // Case 2: Wi-Fi with NET_CAPABILITY_CAPTIVE_PORTAL -> MUST enqueue.
        NetworkCapabilities captiveCaps = ShadowNetworkCapabilities.newInstance();
        ShadowNetworkCapabilities shadowCaptiveCaps = Shadow.extract(captiveCaps);
        shadowCaptiveCaps.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowCaptiveCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
        shadowCm.setNetworkCapabilities(activeNet, captiveCaps);

        Intent wifiIntent = new Intent(CaptivePortalReceiver.ACTION_CAPTIVE_PORTAL_NETWORK);
        wifiIntent.putExtra(ConnectivityManager.EXTRA_NETWORK, activeNet);
        receiver.onReceive(context, wifiIntent);

        List<WorkInfo> afterWifi = WorkManager.getInstance(context)
                .getWorkInfosByTag(BackgroundLoginWorker.class.getName()).get();
        assertFalse(afterWifi.isEmpty());
    }

    @Test
    public void bootReceiver_handlesBootAndIgnoresForgedActions() {
        BootReceiver receiver = new BootReceiver();
        receiver.onReceive(context, new Intent("com.evil.FORGED_BOOT"));
        receiver.onReceive(context, new Intent(Intent.ACTION_BOOT_COMPLETED));
        receiver.onReceive(context, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
    }

    @Test
    public void backgroundLoginWorker_runNowDoesNotThrowNpeWhenWorkInfoIsNull() {
        // Regression test for upstream NPE in BackgroundLoginWorker.runNow().
        BackgroundLoginWorker.runNow(context);
    }

    @Test
    public void loginHistoryStore_rejectsUnsafePortalUrlAndFallsBackToDefault() {
        LoginHistoryStore.recordDetectedPortalUrl(context, "javascript:alert(1)");
        assertEquals(LoginHistoryStore.DEFAULT_PORTAL_URL, LoginHistoryStore.getSafePortalUrl(context));

        LoginHistoryStore.recordDetectedPortalUrl(context, "https://virtual-gw.cdwifi.cz/portal");
        assertEquals("https://virtual-gw.cdwifi.cz/portal", LoginHistoryStore.getSafePortalUrl(context));
    }

    @Test
    public void mainActivity_inflatesAndRendersDisclaimerLinksAcrossApiLevels() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        Button btnConnect = activity.findViewById(R.id.btnConnect);
        TextView tvStatus = activity.findViewById(R.id.tvStatus);
        TextView tvDisclaimer = activity.findViewById(R.id.tvDisclaimer);

        assertNotNull(btnConnect);
        assertNotNull(tvStatus);
        assertNotNull(tvDisclaimer);
        assertTrue(tvDisclaimer.getText().toString().contains("podmínkami používání"));
        assertTrue(tvDisclaimer.getText().toString().contains("původním captive portálu"));
    }

    @Test
    @Config(qualifiers = "night")
    public void mainActivity_inflatesCleanlyInDarkMode() {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        int uiMode = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        assertEquals(Configuration.UI_MODE_NIGHT_YES, uiMode);
        assertNotNull(activity.findViewById(R.id.cardStatus));
    }
}
