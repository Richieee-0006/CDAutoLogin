package cz.mamstylcendy.cdautologin;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Build;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Instrumentation smoke test executed across the AOSP Emulator Matrix (API 23, 26, 30, 31, 34, 35).
 */
@RunWith(AndroidJUnit4.class)
public class MainActivityInstrumentedTest {

    @Before
    public void suppressFirstRunDialogs() {
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        // Suppress first-run hibernation AlertDialog on API 30+ so Espresso inspects MainActivity directly.
        appContext.getSharedPreferences(appContext.getPackageName(), Context.MODE_PRIVATE)
                .edit()
                .putBoolean("hibernation_dialog_suppress", true)
                .commit();
    }

    @Test
    public void mainActivity_rendersModernUiAndHandlesLoginClickWithoutCrash() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            onView(withId(R.id.cardStatus)).check(matches(isDisplayed()));
            onView(withId(R.id.tvStatus)).check(matches(isDisplayed()));
            onView(withId(R.id.btnConnect)).check(matches(isDisplayed()));
            onView(withId(R.id.tvDisclaimer)).check(matches(isDisplayed()));

            // Trigger login flow on real device/emulator without NPE or crash.
            onView(withId(R.id.btnConnect)).perform(click());
        }
    }

    @Test
    public void captivePortalMonitor_registersAgainstRealConnectivityService() {
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean registered = CaptivePortalMonitor.register(appContext);
        assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O, registered);
        assertTrue(CDWiFiLoginImpl.isSafePortalUrl(LoginHistoryStore.getSafePortalUrl(appContext)));
    }
}
