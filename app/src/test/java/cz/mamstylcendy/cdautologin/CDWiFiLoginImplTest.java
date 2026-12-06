package cz.mamstylcendy.cdautologin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Dns;

public class CDWiFiLoginImplTest {

    private HttpServer server;
    private String baseUrl;
    private final Dns loopbackDns = hostname -> Collections.singletonList(InetAddress.getByName("127.0.0.1"));

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void isCdWifiHost_acceptsOnlyCdWifiDomainAndSubdomains() {
        assertTrue(CDWiFiLoginImpl.isCdWifiHost("cdwifi.cz"));
        assertTrue(CDWiFiLoginImpl.isCdWifiHost("CDWIFI.CZ"));
        assertTrue(CDWiFiLoginImpl.isCdWifiHost("virtual-gw.cdwifi.cz"));
        assertTrue(CDWiFiLoginImpl.isCdWifiHost("www.info.cdwifi.cz"));

        assertFalse(CDWiFiLoginImpl.isCdWifiHost(null));
        assertFalse(CDWiFiLoginImpl.isCdWifiHost(""));
        assertFalse(CDWiFiLoginImpl.isCdWifiHost(".cdwifi.cz"));
        assertFalse(CDWiFiLoginImpl.isCdWifiHost("cdwifi.cz."));
        assertFalse(CDWiFiLoginImpl.isCdWifiHost("evil-cdwifi.cz"));
        assertFalse(CDWiFiLoginImpl.isCdWifiHost("cdwifi.cz.evil.com"));
        assertFalse(CDWiFiLoginImpl.isCdWifiHost("example.com"));
    }

    @Test
    public void isPrivateIpv4_allowsOnlyRfc1918() throws Exception {
        assertTrue(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("10.200.0.10")));
        assertTrue(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("172.16.2.2")));
        assertTrue(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("172.31.255.1")));
        assertTrue(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("192.168.1.1")));

        assertFalse(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("1.1.1.1")));
        assertFalse(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("127.0.0.1")));
        assertFalse(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("172.15.0.1")));
        assertFalse(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("172.32.0.1")));
        assertFalse(CDWiFiLoginImpl.isPrivateIpv4(InetAddress.getByName("::1")));
    }

    @Test
    public void customDnsResolver_prefersIpv4AndIncludesGatewayFallback() throws Exception {
        CustomDNSResolver resolver = new CustomDNSResolver();
        InetAddress ipv6 = InetAddress.getByName("fe80::1");
        InetAddress dns4 = InetAddress.getByName("10.200.0.12");
        InetAddress gw = InetAddress.getByName("10.200.0.1");

        resolver.setNameservers(Arrays.asList(ipv6, dns4), gw);
        List<InetAddress> ordered = resolver.getNameservers();
        assertEquals(3, ordered.size());
        assertEquals(dns4, ordered.get(0));
        assertEquals(ipv6, ordered.get(1));
        assertEquals(gw, ordered.get(2));
        assertTrue(CustomDNSResolver.isIPAddress("172.16.2.2"));
        assertFalse(CustomDNSResolver.isIPAddress("cdwifi.cz"));
    }

    @Test
    public void parseLegacyLoginForm_extractsActionAndSecret() {
        String html = "<html><body><form method='POST' action='/portal/login'>"
                + "<input type='hidden' name='secret' value='tok_42'/>"
                + "</form></body></html>";
        CDWiFiLoginImpl.LegacyFormInfo form = CDWiFiLoginImpl.parseLegacyLoginForm(html);
        assertNotNull(form);
        assertEquals("/portal/login", form.action);
        assertEquals("tok_42", form.secret);

        assertNull(CDWiFiLoginImpl.parseLegacyLoginForm("<html><body>No form here</body></html>"));
    }

    @Test
    public void passengeraEndToEndLogin_succeeds() throws Exception {
        AtomicReference<String> authQuery = new AtomicReference<>();
        server.createContext("/generate_204", ex -> {
            ex.getResponseHeaders().add("Location", baseUrl + "/captive");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/captive", ex -> {
            byte[] body = "<html><title>On Board Portal</title></html>".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/portal/api/vehicle/gateway/user/authenticate", ex -> {
            authQuery.set(ex.getRequestURI().getQuery());
            ex.getResponseHeaders().add("Location", baseUrl + "/portal/api/vehicle/gateway/user/success");
            ex.sendResponseHeaders(307, -1);
            ex.close();
        });

        CDWiFiLoginImpl impl = new CDWiFiLoginImpl(baseUrl + "/generate_204", baseUrl, loopbackDns, "127.0.0.1");
        CaptivePortalInfo info = impl.detectCaptivePortal();
        assertEquals(CDCaptiveType.CDWIFI_PASSENGERA, info.type);
        assertTrue(impl.cdWifiLogin(info));
        assertNotNull(authQuery.get());
        assertTrue(authQuery.get().contains("category=internet"));
    }

    @Test
    public void legacyBasicPortalEndToEndLogin_submitsSecretAndEula() throws Exception {
        AtomicReference<String> postedBody = new AtomicReference<>();
        server.createContext("/generate_204", ex -> {
            ex.getResponseHeaders().add("Location", baseUrl + "/portal/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/portal/", ex -> {
            byte[] body = "<form action='/portal/accept'><input name='secret' value='sec99'/></form>"
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/portal/accept", ex -> {
            byte[] reqBytes = ex.getRequestBody().readAllBytes();
            postedBody.set(new String(reqBytes, StandardCharsets.UTF_8));
            byte[] ok = "<html>Connected</html>".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(ok);
            }
        });

        CDWiFiLoginImpl impl = new CDWiFiLoginImpl(baseUrl + "/generate_204", baseUrl, loopbackDns, "127.0.0.1");
        CaptivePortalInfo info = impl.detectCaptivePortal();
        assertEquals(CDCaptiveType.CDWIFI_BASIC, info.type);
        assertTrue(impl.cdWifiLogin(info));
        assertNotNull(postedBody.get());
        assertTrue(postedBody.get().contains("secret=sec99"));
        assertTrue(postedBody.get().contains("eula=on"));
    }

    @Test
    public void unknownCaptivePortal_isRejected() throws Exception {
        server.createContext("/generate_204", ex -> {
            ex.getResponseHeaders().add("Location", "http://hotel-wifi.example/login");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });

        CDWiFiLoginImpl impl = new CDWiFiLoginImpl(baseUrl + "/generate_204", baseUrl, loopbackDns, "127.0.0.1");
        CaptivePortalInfo info = impl.detectCaptivePortal();
        assertEquals(CDCaptiveType.UNKNOWN, info.type);
        assertFalse(impl.cdWifiLogin(info));
    }
}
