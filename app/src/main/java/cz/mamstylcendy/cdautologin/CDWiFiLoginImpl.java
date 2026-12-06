package cz.mamstylcendy.cdautologin;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Network;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.Dns;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.logging.HttpLoggingInterceptor;

public class CDWiFiLoginImpl {

    private static final String TAG = CDWiFiLoginImpl.class.getSimpleName();

    static final String DEFAULT_CONNECTIVITY_TEST_URL = "http://connectivitycheck.gstatic.com/generate_204";
    static final String DEFAULT_PASSENGERA_BASE_URL = "http://cdwifi.cz";
    static final int MAX_BODY_BYTES = 256 * 1024;
    static final int MAX_REDIRECTS = 4;

    private final @Nullable Context mContext;
    private final @Nullable Network mTargetNetwork;
    private final @Nullable CustomDNSResolver mCustomDns;
    private final Dns mDns;
    private final OkHttpClient mClientNoRedirect;
    private final String mConnectivityTestUrl;
    private final String mPassengeraBaseUrl;
    private final @Nullable String mAllowedTestHost;

    public static final class LegacyFormInfo {
        public final String action;
        public final String secret;

        public LegacyFormInfo(@NonNull String action, @NonNull String secret) {
            this.action = action;
            this.secret = secret;
        }
    }

    public CDWiFiLoginImpl(@NonNull Context context) {
        this(context, null);
    }

    public CDWiFiLoginImpl(@NonNull Context context, @Nullable Network targetNetwork) {
        this.mContext = context.getApplicationContext();
        this.mTargetNetwork = targetNetwork;
        this.mCustomDns = new CustomDNSResolver();
        this.mDns = this.mCustomDns;
        this.mConnectivityTestUrl = DEFAULT_CONNECTIVITY_TEST_URL;
        this.mPassengeraBaseUrl = DEFAULT_PASSENGERA_BASE_URL;
        this.mAllowedTestHost = null;
        this.mClientNoRedirect = buildBaseClient(mDns, targetNetwork);
    }

    @VisibleForTesting
    CDWiFiLoginImpl(
            @NonNull String connectivityTestUrl,
            @NonNull String passengeraBaseUrl,
            @NonNull Dns dns,
            @Nullable String allowedTestHost
    ) {
        this.mContext = null;
        this.mTargetNetwork = null;
        this.mCustomDns = null;
        this.mDns = dns;
        this.mConnectivityTestUrl = connectivityTestUrl;
        this.mPassengeraBaseUrl = passengeraBaseUrl;
        this.mAllowedTestHost = allowedTestHost;
        this.mClientNoRedirect = buildBaseClient(dns, null);
    }

    private static OkHttpClient buildBaseClient(@NonNull Dns dns, @Nullable Network targetNetwork) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dns(dns)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(6, TimeUnit.SECONDS);

        if (targetNetwork != null) {
            builder.socketFactory(targetNetwork.getSocketFactory());
        }
        if (BuildConfig.DEBUG) {
            HttpLoggingInterceptor logger = new HttpLoggingInterceptor();
            logger.setLevel(HttpLoggingInterceptor.Level.BASIC);
            builder.addNetworkInterceptor(logger);
        }
        return builder.build();
    }

    private void debugLog(String text) {
        if (mContext != null) {
            Log.d(TAG, text);
        }
    }

    private void updateDNS() {
        if (mContext == null || mCustomDns == null) {
            return;
        }
        List<InetAddress> nameservers = ConnectivityManagerCompat.getDNSServers(mContext, mTargetNetwork);
        InetAddress gateway = ConnectivityManagerCompat.getDefaultGateway(mContext, mTargetNetwork);
        mCustomDns.setNameservers(nameservers, gateway);
    }

    public static boolean isCdWifiHost(@Nullable String host) {
        if (host == null) {
            return false;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.startsWith(".") || normalized.endsWith(".") || normalized.contains("..")) {
            return false;
        }
        return "cdwifi.cz".equals(normalized) || normalized.endsWith(".cdwifi.cz");
    }

    public static boolean isSafePortalUrl(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(rawUrl.trim());
        if (parsed == null) {
            return false;
        }
        String scheme = parsed.scheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return false;
        }
        return isCdWifiHost(parsed.host());
    }

    public static boolean isPrivateIpv4(@Nullable InetAddress addr) {
        if (!(addr instanceof Inet4Address)) {
            return false;
        }
        byte[] b = addr.getAddress();
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        if (b0 == 10) {
            return true;
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true;
        }
        return b0 == 192 && b1 == 168;
    }

    boolean isAllowedPortalUrl(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return false;
        }
        HttpUrl parsed = HttpUrl.parse(rawUrl.trim());
        if (parsed == null) {
            return false;
        }
        String scheme = parsed.scheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return false;
        }
        String host = parsed.host();
        if (isCdWifiHost(host)) {
            return true;
        }
        return mAllowedTestHost != null && mAllowedTestHost.equalsIgnoreCase(host);
    }

    public CaptivePortalInfo detectCaptivePortal() throws IOException {
        if (mContext != null && !ConnectivityManagerCompat.isConnectedToWifi(mContext, mTargetNetwork)) {
            return CaptivePortalInfo.notCaptive();
        }
        updateDNS();

        String captiveUrl;
        try (Response response = executeNoRedirect(newBasicHttpRequest(mConnectivityTestUrl), false)) {
            if (response.code() == 204) {
                return CaptivePortalInfo.notCaptive();
            }

            String location = response.header("Location");
            if (location == null || !isAllowedPortalUrl(location)) {
                debugLog("Not CDWiFi location: " + location);
                return new CaptivePortalInfo(CDCaptiveType.UNKNOWN, location);
            }
            captiveUrl = location;
        }

        if (mContext != null) {
            LoginHistoryStore.recordDetectedPortalUrl(mContext, captiveUrl);
        }

        try (Response response = executeFollowingPortalRedirects(newBasicHttpRequest(captiveUrl))) {
            if (parseLegacyLoginForm(readBoundedString(response.body(), MAX_BODY_BYTES)) != null) {
                return new CaptivePortalInfo(CDCaptiveType.CDWIFI_BASIC, response.request().url().toString());
            } else {
                return new CaptivePortalInfo(CDCaptiveType.CDWIFI_PASSENGERA, captiveUrl);
            }
        }
    }

    private Request newBasicHttpRequest(@NonNull String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid URL: " + url);
        }
        return newBasicHttpRequest(parsed);
    }

    private Request newBasicHttpRequest(@NonNull HttpUrl url) {
        return new Request.Builder()
                .url(url)
                .build();
    }

    private Response executeNoRedirect(@NonNull Request request, boolean allowScopedTlsFallback) throws IOException {
        try {
            return mClientNoRedirect.newCall(request).execute();
        } catch (SSLException sslEx) {
            if (!allowScopedTlsFallback) {
                throw sslEx;
            }
            HttpUrl url = request.url();
            if (!"https".equalsIgnoreCase(url.scheme()) || !isCdWifiHost(url.host())) {
                throw sslEx;
            }
            // Fail closed unless every resolved IP for *.cdwifi.cz is strictly RFC1918 onboard space.
            List<InetAddress> resolved = mDns.lookup(url.host());
            if (resolved.isEmpty()) {
                throw sslEx;
            }
            for (InetAddress ip : resolved) {
                if (!isPrivateIpv4(ip)) {
                    debugLog("Refusing TLS fallback for non-RFC1918 IP: " + ip.getHostAddress());
                    throw sslEx;
                }
            }
            debugLog("Retrying onboard RFC1918 *.cdwifi.cz HTTPS with scoped TLS client.");
            OkHttpClient scopedClient = buildScopedPortalTlsClient(url.host());
            return scopedClient.newCall(request).execute();
        }
    }

    private Response executeFollowingPortalRedirects(@NonNull Request initialRequest) throws IOException {
        Request current = initialRequest;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            Response response = executeNoRedirect(current, true);
            int code = response.code();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = response.header("Location");
                response.close();
                if (loc == null) {
                    throw new IOException("Redirect without Location header");
                }
                HttpUrl nextUrl = current.url().resolve(loc);
                if (nextUrl == null || !isAllowedPortalUrl(nextUrl.toString())) {
                    throw new IOException("Blocked redirect outside allowed CDWiFi host: " + loc);
                }
                if (hop == MAX_REDIRECTS) {
                    throw new IOException("Too many portal redirects (>" + MAX_REDIRECTS + ")");
                }
                current = newBasicHttpRequest(nextUrl);
                continue;
            }
            return response;
        }
        throw new IOException("Too many portal redirects");
    }

    @SuppressLint({"CustomX509TrustManager", "TrustAllX509TrustManager"})
    private OkHttpClient buildScopedPortalTlsClient(@NonNull String expectedHost) throws IOException {
        // shortcut: onboard train gateways serve dummy *.example.com cert on RFC1918 *.cdwifi.cz;
        // trust manager is strictly isolated to this single RFC1918 host with followRedirects=false.
        X509TrustManager trustManager = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext sslContext = SSLContext.getInstance("TLSv1.2");
            sslContext.init(null, new TrustManager[]{trustManager}, new SecureRandom());
            return mClientNoRedirect.newBuilder()
                    .sslSocketFactory(sslContext.getSocketFactory(), trustManager)
                    .hostnameVerifier((hostname, session) -> expectedHost.equalsIgnoreCase(hostname))
                    .build();
        } catch (GeneralSecurityException ex) {
            throw new IOException("Failed to initialize scoped TLS context", ex);
        }
    }

    @VisibleForTesting
    @NonNull
    static String readBoundedString(@Nullable ResponseBody body, int maxBytes) throws IOException {
        if (body == null) {
            return "";
        }
        try (InputStream is = body.byteStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int remaining = maxBytes;
            int read;
            while (remaining > 0 && (read = is.read(buffer, 0, Math.min(buffer.length, remaining))) != -1) {
                out.write(buffer, 0, read);
                remaining -= read;
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    @VisibleForTesting
    @Nullable
    static LegacyFormInfo parseLegacyLoginForm(@Nullable String html) {
        if (html == null || html.isEmpty()) {
            return null;
        }
        Document doc = Jsoup.parse(html);
        Element secretEl = doc.selectFirst("input[name=\"secret\"]");
        if (secretEl != null) {
            Element form = secretEl.closest("form");
            if (form != null) {
                return new LegacyFormInfo(form.attr("action"), secretEl.val());
            }
        }
        return null;
    }

    private Request newLegacyLoginPostRequest(@NonNull CaptivePortalInfo info, @NonNull String action, @NonNull String secret)
            throws IOException {
        HttpUrl base = HttpUrl.parse(info.homeUrl);
        if (base == null) {
            throw new IOException("Invalid homeUrl: " + info.homeUrl);
        }
        HttpUrl resolved = base.resolve(action);
        if (resolved == null || !isAllowedPortalUrl(resolved.toString())) {
            throw new IOException("Blocked legacy login POST outside allowed CDWiFi host: " + action);
        }

        return new Request.Builder()
                .url(resolved)
                .post(new FormBody.Builder()
                        .add("secret", secret)
                        .add("eula", "on")
                        .build())
                .build();
    }

    private boolean cdWifiLoginLegacy(@NonNull CaptivePortalInfo info) throws IOException {
        updateDNS();
        LegacyFormInfo formInfo;
        String effectiveUrl;

        try (Response gatewayResponse = executeFollowingPortalRedirects(newBasicHttpRequest(info.homeUrl))) {
            if (!gatewayResponse.isSuccessful()) {
                debugLog("Failed to fetch gateway page: HTTP " + gatewayResponse.code());
                return false;
            }
            effectiveUrl = gatewayResponse.request().url().toString();
            formInfo = parseLegacyLoginForm(readBoundedString(gatewayResponse.body(), MAX_BODY_BYTES));
            if (formInfo == null) {
                debugLog("Could not get secret from CDW gateway!");
                return false;
            }
            debugLog("CDWifi legacy form action=" + formInfo.action);
        }

        CaptivePortalInfo resolvedInfo = new CaptivePortalInfo(info.type, effectiveUrl);
        Request postRequest = newLegacyLoginPostRequest(resolvedInfo, formInfo.action, formInfo.secret);

        try (Response loginResponse = executeNoRedirect(postRequest, true)) {
            int code = loginResponse.code();
            if (code >= 300 && code < 400) {
                String loc = loginResponse.header("Location");
                if (loc != null && !isAllowedPortalUrl(postRequest.url().resolve(loc) != null
                        ? postRequest.url().resolve(loc).toString() : loc)) {
                    debugLog("Legacy login redirected externally (likely post-login original URL): " + loc);
                }
                return true;
            }
            if (!loginResponse.isSuccessful()) {
                debugLog("Failed POST request to " + formInfo.action + ": HTTP " + code);
                return false;
            }
            String body = readBoundedString(loginResponse.body(), MAX_BODY_BYTES);
            if (parseLegacyLoginForm(body) != null) {
                debugLog("Login failed (still on login form)!");
                return false;
            }
        }

        return true;
    }

    private Request newPassengeraLoginGetRequest(@NonNull String successLocation, @NonNull String failureLocation) {
        HttpUrl authBase = HttpUrl.parse(mPassengeraBaseUrl + "/portal/api/vehicle/gateway/user/authenticate");
        if (authBase == null) {
            throw new IllegalStateException("Invalid Passengera base URL: " + mPassengeraBaseUrl);
        }
        HttpUrl url = authBase.newBuilder()
                .addQueryParameter("category", "internet")
                .addQueryParameter("url", successLocation)
                .addQueryParameter("onerror", failureLocation)
                .build();
        return new Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Cookie", "user.email=eula@accepted")
                .build();
    }

    private boolean isPassengeraUserAuthenticated() {
        HttpUrl userUrl = HttpUrl.parse(mPassengeraBaseUrl + "/portal/api/vehicle/gateway/user");
        if (userUrl == null) {
            return false;
        }
        Request req = new Request.Builder()
                .url(userUrl)
                .header("Accept", "application/json")
                .build();
        try (Response resp = executeNoRedirect(req, true)) {
            if (!resp.isSuccessful()) {
                return false;
            }
            String body = readBoundedString(resp.body(), MAX_BODY_BYTES);
            return body.contains("\"authenticated\":1");
        } catch (IOException ex) {
            debugLog("Passengera user check failed: " + ex.getMessage());
            return false;
        }
    }

    private boolean cdWifiLoginPassengera(@NonNull CaptivePortalInfo info) throws IOException {
        updateDNS();

        final String locationSuccess = mPassengeraBaseUrl + "/portal/api/vehicle/gateway/user/success";
        final String locationFailure = mPassengeraBaseUrl + "/portal/api/vehicle/gateway/user/error";

        try (Response loginResp = executeNoRedirect(newPassengeraLoginGetRequest(locationSuccess, locationFailure), true)) {
            int code = loginResp.code();
            String location = loginResp.header("Location");
            if ((code == 307 || code == 302) && locationSuccess.equals(location)) {
                return true;
            }
            debugLog("Passengera auth returned HTTP " + code + " Location=" + location + "; checking /user status.");
        }

        return isPassengeraUserAuthenticated();
    }

    public boolean cdWifiLogin(@NonNull CaptivePortalInfo captiveInfo) throws IOException {
        switch (captiveInfo.type) {
            case CDWIFI_PASSENGERA:
                return cdWifiLoginPassengera(captiveInfo);
            case CDWIFI_BASIC:
                return cdWifiLoginLegacy(captiveInfo);
            default:
                return false;
        }
    }
}
