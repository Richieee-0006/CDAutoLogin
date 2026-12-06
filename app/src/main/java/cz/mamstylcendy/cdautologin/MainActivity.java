package cz.mamstylcendy.cdautologin;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import androidx.core.content.PackageManagerCompat;
import androidx.core.content.UnusedAppRestrictionsConstants;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.work.WorkInfo;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.format.DateFormat;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

public class MainActivity extends AppCompatActivity {

    private static final String PK_HIBERNATION_DIALOG_SUPPRESS = "hibernation_dialog_suppress";

    private TextView tvStatus;
    private TextView tvLastLogin;
    private TextView tvAutoLoginState;
    private TextView tvBatteryState;
    private View rowBattery;
    private View vStatusDot;
    private CircularProgressIndicator progressLogin;
    private Button btnConnect;
    private TextView tvActionNeeded;
    private TextView tvDisclaimer;

    private ActivityResultLauncher<String> mNotificationPermissionLauncher;
    private ActivityResultLauncher<String> mLocalNetworkPermissionLauncher;

    private UUID mShownWorkUUID = null;

    private SharedPreferences mPreferences;

    private final List<PendingPermission> pendingPermissions = new ArrayList<>();
    private boolean isPermissionDialogActive = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdgeSupport.registerCompatInsetsFixups(this);
        boolean isNight = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        SystemBarStyle barStyle = isNight
                ? SystemBarStyle.dark(Color.TRANSPARENT)
                : SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT);
        EdgeToEdge.enable(this, barStyle, barStyle);

        mPreferences = getSharedPreferences(getPackageName(), MODE_PRIVATE);

        setContentView(R.layout.activity_main);
        tvStatus = findViewById(R.id.tvStatus);
        tvLastLogin = findViewById(R.id.tvLastLogin);
        tvAutoLoginState = findViewById(R.id.tvAutoLoginState);
        tvBatteryState = findViewById(R.id.tvBatteryState);
        rowBattery = findViewById(R.id.rowBattery);
        vStatusDot = findViewById(R.id.vStatusDot);
        progressLogin = findViewById(R.id.progressLogin);
        btnConnect = findViewById(R.id.btnConnect);
        tvActionNeeded = findViewById(R.id.tvActionNeeded);
        tvDisclaimer = findViewById(R.id.tvDisclaimer);

        setNormalUI();
        setupDisclaimerLinks();
        updateDiagnosticRows();
        updateLastLoginRow();

        mNotificationPermissionLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            permissionDialogDone();
        });
        mLocalNetworkPermissionLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            updateLocalNetPermissionUI();
            permissionDialogDone();
        });

        CaptivePortalMonitor.register(this);
        BackgroundLoginWorker.registerIfNotPresent(this);

        BackgroundLoginWorker.getWorkInfo(this).observe(this, this::updateWorkStatus);

        if (NetworkStackNotifierCompat.isUsed() || BackgroundLoginWorker.needsForegroundNotification()) {
            pushPendingPermission(PendingPermission.NOTIFICATION);
        }

        checkHibernationExemption();
        updateLocalNetPermissionUI();

        if (!isLocalNetworkPermissionGranted()) {
            pushPendingPermission(PendingPermission.LOCAL_NETWORK);
        }

        processPendingPermissions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateLocalNetPermissionUI();
        updateDiagnosticRows();
        updateLastLoginRow();
        processPendingPermissions();
    }

    private void setupDisclaimerLinks() {
        String fullText = getString(R.string.eula_information);
        String termsPhrase = getString(R.string.eula_link_terms_phrase);
        String portalPhrase = getString(R.string.eula_link_portal_phrase);

        SpannableString spannable = new SpannableString(fullText);
        attachClickableLink(spannable, fullText, termsPhrase, () -> openValidatedUrl(LoginHistoryStore.DEFAULT_TERMS_URL));
        attachClickableLink(spannable, fullText, portalPhrase, () -> openValidatedUrl(LoginHistoryStore.getSafePortalUrl(this)));

        tvDisclaimer.setText(spannable);
        tvDisclaimer.setMovementMethod(LinkMovementMethod.getInstance());
        tvDisclaimer.setHighlightColor(Color.TRANSPARENT);
    }

    private void attachClickableLink(
            @NonNull SpannableString spannable,
            @NonNull String fullText,
            @NonNull String phrase,
            @NonNull Runnable onClick
    ) {
        int start = fullText.indexOf(phrase);
        if (start < 0) {
            return;
        }
        int end = start + phrase.length();
        spannable.setSpan(new ClickableSpan() {
            @Override
            public void onClick(@NonNull View widget) {
                onClick.run();
            }

            @Override
            public void updateDrawState(@NonNull TextPaint ds) {
                super.updateDrawState(ds);
                ds.setColor(ContextCompat.getColor(MainActivity.this, R.color.colorPrimary));
                ds.setUnderlineText(true);
            }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void openValidatedUrl(@NonNull String candidateUrl) {
        String safeUrl = CDWiFiLoginImpl.isSafePortalUrl(candidateUrl)
                ? candidateUrl
                : LoginHistoryStore.DEFAULT_PORTAL_URL;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl));
            startActivity(intent);
        } catch (ActivityNotFoundException ex) {
            Toast.makeText(this, R.string.error_open_browser_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateDiagnosticRows() {
        tvAutoLoginState.setText(CaptivePortalMonitor.isSupported()
                ? R.string.row_auto_login_active
                : R.string.row_auto_login_legacy);

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean unrestricted = pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        if (unrestricted) {
            tvBatteryState.setText(R.string.row_battery_ok);
            tvBatteryState.setTextColor(ContextCompat.getColor(this, R.color.status_success));
            rowBattery.setOnClickListener(null);
            rowBattery.setClickable(false);
        } else {
            tvBatteryState.setText(R.string.row_battery_restricted);
            tvBatteryState.setTextColor(ContextCompat.getColor(this, R.color.status_warning));
            rowBattery.setClickable(true);
            rowBattery.setOnClickListener(v -> openAppDetailsSettings());
        }
    }

    private void updateLastLoginRow() {
        long lastSuccessMs = LoginHistoryStore.getLastSuccessTimeMs(this);
        if (lastSuccessMs <= 0L) {
            tvLastLogin.setVisibility(View.GONE);
            return;
        }
        String formattedTime = DateFormat.getTimeFormat(this).format(new Date(lastSuccessMs));
        CDCaptiveType type = LoginHistoryStore.getLastPortalType(this);
        String typeLabel = type == CDCaptiveType.CDWIFI_BASIC
                ? getString(R.string.portal_type_basic)
                : getString(R.string.portal_type_passengera);
        tvLastLogin.setText(getString(R.string.last_login_format, formattedTime, typeLabel));
        tvLastLogin.setVisibility(View.VISIBLE);
    }

    private void setStatusIndicator(boolean working, @ColorRes int dotColorRes) {
        if (working) {
            vStatusDot.setVisibility(View.GONE);
            progressLogin.setVisibility(View.VISIBLE);
        } else {
            progressLogin.setVisibility(View.GONE);
            vStatusDot.setVisibility(View.VISIBLE);
            Drawable bg = vStatusDot.getBackground();
            if (bg != null) {
                Drawable wrapped = DrawableCompat.wrap(bg.mutate());
                DrawableCompat.setTint(wrapped, ContextCompat.getColor(this, dotColorRes));
                vStatusDot.setBackground(wrapped);
            }
        }
    }

    private void openAppDetailsSettings() {
        try {
            startActivity(
                    new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", getPackageName(), null))
            );
        } catch (ActivityNotFoundException ex) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.error)
                    .setMessage(R.string.error_open_settings_failed)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        }
    }

    private void pushPendingPermission(PendingPermission permission) {
        if (!pendingPermissions.contains(permission)) {
            pendingPermissions.add(permission);
            Collections.sort(pendingPermissions);
        }
    }

    private void permissionDialogStarted() {
        isPermissionDialogActive = true;
    }

    private void permissionDialogDone() {
        isPermissionDialogActive = false;
        processPendingPermissions();
    }

    private void processPendingPermissions() {
        if (isPermissionDialogActive) {
            return;
        }
        while (!pendingPermissions.isEmpty()) {
            PendingPermission permission = pendingPermissions.remove(0);
            switch (permission) {
                case LOCAL_NETWORK:
                    requestLocalNetworkPermission();
                    break;
                case NOTIFICATION:
                    requestRuntimeNotificationPermission();
                    break;
                case HIBERNATION_EXEMPTION:
                    requestHibernationExemption();
                    break;
            }
            if (isPermissionDialogActive) {
                break;
            }
        }
    }

    private void checkHibernationExemption() {
        if (mPreferences.getBoolean(PK_HIBERNATION_DIALOG_SUPPRESS, false)) {
            return;
        }

        ListenableFuture<Integer> future = PackageManagerCompat.getUnusedAppRestrictionsStatus(this);
        future.addListener(() -> {
            try {
                int result = future.get();
                if (!Set.of(
                        UnusedAppRestrictionsConstants.DISABLED,
                        UnusedAppRestrictionsConstants.ERROR,
                        UnusedAppRestrictionsConstants.FEATURE_NOT_AVAILABLE
                ).contains(result)) {
                    pushPendingPermission(PendingPermission.HIBERNATION_EXEMPTION);
                    processPendingPermissions();
                }
            } catch (ExecutionException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void requestHibernationExemption() {
        permissionDialogStarted();
        new AlertDialog.Builder(this)
                .setTitle(R.string.hibernation_exemption_title)
                .setMessage(R.string.hibernation_exemption_message)
                .setPositiveButton(R.string.hibernation_exemption_button, (dialog, which) -> {
                    callHibernationExemptionActivity();
                    permissionDialogDone();
                })
                .setNeutralButton(R.string.hibernation_exemption_cancel, (dialog, which) -> permissionDialogDone())
                .setNegativeButton(R.string.hibernation_exemption_dont_show_again, (dialog, which) -> {
                    mPreferences.edit()
                            .putBoolean(PK_HIBERNATION_DIALOG_SUPPRESS, true)
                            .apply();
                    permissionDialogDone();
                })
                .setCancelable(false)
                .show();
    }

    @SuppressWarnings("deprecation")
    private void callHibernationExemptionActivity() {
        Intent intent = IntentCompat.createManageUnusedAppRestrictionsIntent(this, getPackageName());
        startActivityForResult(intent, 0);
    }

    private void requestRuntimeNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                mNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
                permissionDialogStarted();
            }
        }
    }

    private boolean isLocalNetworkPermissionGranted() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            return checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void updateLocalNetPermissionUI() {
        if (isLocalNetworkPermissionGranted()) {
            setNormalUI();
        } else {
            tvActionNeeded.setVisibility(View.VISIBLE);
            tvActionNeeded.setText(R.string.action_needed_local_network_permission);
            btnConnect.setText(R.string.open_settings);
            btnConnect.setOnClickListener(v -> openAppDetailsSettings());
            setStatusIndicator(false, R.color.status_warning);
        }
    }

    private void requestLocalNetworkPermission() {
        if (!isLocalNetworkPermissionGranted() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            mLocalNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
            permissionDialogStarted();
        }
    }

    private void setNormalUI() {
        tvActionNeeded.setVisibility(View.GONE);
        btnConnect.setText(R.string.btn_login_text);
        btnConnect.setOnClickListener(this::btnConnectClicked);
        setStatusIndicator(false, R.color.status_idle);
    }

    private void updateWorkStatus(WorkInfo workInfo) {
        if (workInfo == null || workInfo.getState().isFinished()) {
            btnConnect.setEnabled(true);
            updateLastLoginRow();
            if (workInfo != null && mShownWorkUUID != null && mShownWorkUUID.equals(workInfo.getId())) {
                if (BackgroundLoginWorker.isSuccess(workInfo)) {
                    tvStatus.setText(R.string.status_success);
                    setStatusIndicator(false, R.color.status_success);
                } else {
                    BackgroundLoginWorker.ErrorCode err = BackgroundLoginWorker.getError(workInfo);
                    tvStatus.setText(getErrorText(err));
                    setStatusIndicator(false, err == BackgroundLoginWorker.ErrorCode.NO_CAPTIVE_PORTAL
                            ? R.color.status_idle : R.color.status_error);
                }
            } else {
                tvStatus.setText(R.string.status_ready);
                setStatusIndicator(false, R.color.status_idle);
            }
        } else {
            BackgroundLoginWorker.ProgressCode progress = BackgroundLoginWorker.getProgress(workInfo);
            if (progress != BackgroundLoginWorker.ProgressCode.NOT_STARTED) {
                mShownWorkUUID = workInfo.getId();
                btnConnect.setEnabled(false);
                tvStatus.setText(getProgressText(progress));
                setStatusIndicator(true, R.color.status_active);
            }
        }
    }

    private @StringRes int getErrorText(BackgroundLoginWorker.ErrorCode error) {
        switch (error) {
            case NO_CAPTIVE_PORTAL:
                return R.string.error_not_captive;
            case CAPTIVE_DETECTION_FAILED:
                return R.string.error_detection;
            case CAPTIVE_LOGIN_FAILED:
                return R.string.error_login;
            case CAPTIVE_NOT_CD_WIFI:
                return R.string.error_not_cd_wifi;
            default:
                return R.string.error_unknown;
        }
    }

    private @StringRes int getProgressText(BackgroundLoginWorker.ProgressCode progress) {
        if (progress != null) {
            switch (progress) {
                case DETECT:
                    return R.string.status_detecting;
                case LOGIN:
                    return R.string.status_logging_in;
            }
        }
        return R.string.status_connecting;
    }

    public void btnConnectClicked(View view) {
        view.setEnabled(false);
        tvStatus.setText(getProgressText(null));
        setStatusIndicator(true, R.color.status_active);

        BackgroundLoginWorker.runNow(this);
    }

    private enum PendingPermission {
        LOCAL_NETWORK,
        NOTIFICATION,
        HIBERNATION_EXEMPTION
    }
}
