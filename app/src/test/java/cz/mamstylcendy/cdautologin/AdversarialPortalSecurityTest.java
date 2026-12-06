package cz.mamstylcendy.cdautologin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;

import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.ResponseBody;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Okio;

/**
 * L3 adversarial security test suite executed strictly against local 127.0.0.1 mock servers.
 */
public class AdversarialPortalSecurityTest {

    private MockWebServer portalServer;
    private MockWebServer trapServer;
    private String portalBaseUrl;
    private final Dns loopbackDns = hostname -> Collections.singletonList(InetAddress.getByName("127.0.0.1"));

    @Before
    public void setUp() throws IOException {
        portalServer = new MockWebServer();
        portalServer.start(InetAddress.getByName("127.0.0.1"), 0);
        portalBaseUrl = "http://127.0.0.1:" + portalServer.getPort();

        trapServer = new MockWebServer();
        trapServer.start(InetAddress.getByName("127.0.0.1"), 0);
    }

    @After
    public void tearDown() throws IOException {
        if (portalServer != null) {
            portalServer.shutdown();
        }
        if (trapServer != null) {
            trapServer.shutdown();
        }
    }

    @Test
    public void rogueFormAction_pointingOutsideAllowedHost_isBlocked() throws Exception {
        portalServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/generate_204".equals(request.getPath())) {
                    return new MockResponse().setResponseCode(302).addHeader("Location", portalBaseUrl + "/portal");
                }
                if ("/portal".equals(request.getPath())) {
                    return new MockResponse().setResponseCode(200)
                            .setBody("<form action='http://evil-cdwifi.cz/steal'><input name='secret' value='stolen'/></form>");
                }
                return new MockResponse().setResponseCode(404);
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
        assertEquals(0, trapServer.getRequestCount());
    }

    @Test
    public void openRedirect_outsideCdWifi_isBlockedDuringDetection() throws Exception {
        portalServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/generate_204".equals(request.getPath())) {
                    return new MockResponse().setResponseCode(302).addHeader("Location", portalBaseUrl + "/hop1");
                }
                if ("/hop1".equals(request.getPath())) {
                    return new MockResponse().setResponseCode(302).addHeader("Location", "http://cdwifi.cz.attacker.invalid/phish");
                }
                return new MockResponse().setResponseCode(404);
            }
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
        portalServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setResponseCode(302).addHeader("Location", portalBaseUrl + "/loop");
            }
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
