package cz.mamstylcendy.cdautologin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.sun.net.httpserver.HttpServer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.ResponseBody;
import okio.Okio;

/**
 * L3 adversarial security test suite executed strictly against local 127.0.0.1 mock servers.
 */
public class AdversarialPortalSecurityTest {

    private HttpServer portalServer;
    private HttpServer trapServer;
    private String portalBaseUrl;
    private String trapBaseUrl;
    private final Dns loopbackDns = hostname -> Collections.singletonList(InetAddress.getByName("127.0.0.1"));

    @Before
    public void setUp() throws IOException {
        portalServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        portalServer.start();
        portalBaseUrl = "http://127.0.0.1:" + portalServer.getAddress().getPort();

        trapServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        trapServer.start();
        trapBaseUrl = "http://127.0.0.1:" + trapServer.getAddress().getPort();
    }

    @After
    public void tearDown() {
        if (portalServer != null) {
            portalServer.stop(0);
        }
        if (trapServer != null) {
            trapServer.stop(0);
        }
    }

    @Test
    public void rogueFormAction_pointingOutsideAllowedHost_isBlocked() throws Exception {
        AtomicInteger trapHits = new AtomicInteger(0);
        trapServer.createContext("/steal", ex -> {
            trapHits.incrementAndGet();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });

        portalServer.createContext("/generate_204", ex -> {
            ex.getResponseHeaders().add("Location", portalBaseUrl + "/portal");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        portalServer.createContext("/portal", ex -> {
            // Hostile form action pointing to attacker domain.
            byte[] body = ("<form action='http://evil-cdwifi.cz/steal'>"
                    + "<input name='secret' value='stolen'/></form>").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });

        CDWiFiLoginImpl impl = new CDWiFiLoginImpl(portalBaseUrl + "/generate_204", portalBaseUrl, loopbackDns, "127.0.0.1");
        CaptivePortalInfo info = impl.detectCaptivePortal();
        assertEquals(CDCaptiveType.CDWIFI_BASIC, info.type);

        try {
            impl.cdWifiLogin(info);
            fail("Expected IOException blocking rogue form action outside allowed CDWiFi host");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Blocked"));
        }
        assertEquals(0, trapHits.get());
    }

    @Test
    public void openRedirect_outsideCdWifi_isBlockedDuringDetection() throws Exception {
        portalServer.createContext("/generate_204", ex -> {
            ex.getResponseHeaders().add("Location", portalBaseUrl + "/hop1");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        portalServer.createContext("/hop1", ex -> {
            ex.getResponseHeaders().add("Location", "http://cdwifi.cz.attacker.invalid/phish");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });

        CDWiFiLoginImpl impl = new CDWiFiLoginImpl(portalBaseUrl + "/generate_204", portalBaseUrl, loopbackDns, "127.0.0.1");
        try {
            impl.detectCaptivePortal();
            fail("Expected IOException blocking off-domain redirect");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Blocked redirect"));
        }
    }

    @Test
    public void infiniteRedirectLoop_terminatesCleanlyAtMaxRedirects() throws Exception {
        portalServer.createContext("/generate_204", ex -> {
            ex.getResponseHeaders().add("Location", portalBaseUrl + "/loop");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        portalServer.createContext("/loop", ex -> {
            ex.getResponseHeaders().add("Location", portalBaseUrl + "/loop");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });

        CDWiFiLoginImpl impl = new CDWiFiLoginImpl(portalBaseUrl + "/generate_204", portalBaseUrl, loopbackDns, "127.0.0.1");
        try {
            impl.detectCaptivePortal();
            fail("Expected IOException for infinite redirect loop");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Too many portal redirects"));
        }
    }

    @Test
    public void responseBomb_isCappedAtMaxBodyBytes() throws Exception {
        // 2 MiB payload must be truncated cleanly to 256 KiB without OOM.
        byte[] huge = new byte[2 * 1024 * 1024];
        for (int i = 0; i < huge.length; i++) {
            huge[i] = 'A';
        }
        ResponseBody body = ResponseBody.create(
                MediaType.get("text/html; charset=utf-8"),
                huge.length,
                Okio.buffer(Okio.source(new ByteArrayInputStream(huge)))
        );

        String read = CDWiFiLoginImpl.readBoundedString(body, CDWiFiLoginImpl.MAX_BODY_BYTES);
        assertEquals(CDWiFiLoginImpl.MAX_BODY_BYTES, read.length());
    }

    @Test
    public void disclaimerUrlValidation_rejectsNonHttpSchemesAndExternalHosts() {
        assertFalse(CDWiFiLoginImpl.isSafePortalUrl("javascript:alert(1)"));
        assertFalse(CDWiFiLoginImpl.isSafePortalUrl("file:///etc/passwd"));
        assertFalse(CDWiFiLoginImpl.isSafePortalUrl("intent://scan/#Intent;end"));
        assertFalse(CDWiFiLoginImpl.isSafePortalUrl("https://evil.com/cdwifi.cz"));
        assertFalse(CDWiFiLoginImpl.isSafePortalUrl("http://cdwifi.cz.evil.com/captive"));
        assertFalse(CDWiFiLoginImpl.isSafePortalUrl("http://127.0.0.1/captive"));

        assertTrue(CDWiFiLoginImpl.isSafePortalUrl("http://cdwifi.cz/captive"));
        assertTrue(CDWiFiLoginImpl.isSafePortalUrl("https://virtual-gw.cdwifi.cz/portal"));
        assertTrue(CDWiFiLoginImpl.isSafePortalUrl("http://cdwifi.cz/page/pages.static.terms"));
    }
}
