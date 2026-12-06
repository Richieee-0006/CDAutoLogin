package cz.mamstylcendy.cdautologin;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.xbill.DNS.ARecord;
import org.xbill.DNS.Lookup;
import org.xbill.DNS.Record;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.TextParseException;
import org.xbill.DNS.Type;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import okhttp3.Dns;

/**
 * Resolves portal hostnames directly against the Wi-Fi DHCP DNS servers / default gateway,
 * bypassing Android Private DNS (DoT) which is unreachable before captive portal login.
 */
public class CustomDNSResolver implements Dns {

    private static final Pattern IP4_PATTERN = Pattern.compile("^((25[0-5]|(2[0-4]|1\\d|[1-9]|)\\d)\\.?\\b){4}$");
    private static final Pattern IP6_PATTERN = Pattern.compile("^[0-9a-fA-F:]+$");
    private static final Duration DNS_TIMEOUT = Duration.ofSeconds(3);

    private volatile List<InetAddress> mNameservers = Collections.emptyList();

    public void setNameserver(@Nullable InetAddress address) {
        if (address == null) {
            mNameservers = Collections.emptyList();
        } else {
            mNameservers = Collections.singletonList(address);
        }
    }

    public void setNameservers(@Nullable List<InetAddress> servers, @Nullable InetAddress gatewayFallback) {
        Set<InetAddress> ordered = new LinkedHashSet<>();
        if (servers != null) {
            // Prefer IPv4 onboard DNS servers first for train captive portals.
            for (InetAddress addr : servers) {
                if (addr instanceof Inet4Address) {
                    ordered.add(addr);
                }
            }
            for (InetAddress addr : servers) {
                if (addr != null) {
                    ordered.add(addr);
                }
            }
        }
        if (gatewayFallback != null) {
            ordered.add(gatewayFallback);
        }
        mNameservers = Collections.unmodifiableList(new ArrayList<>(ordered));
    }

    @VisibleForTesting
    List<InetAddress> getNameservers() {
        return mNameservers;
    }

    @VisibleForTesting
    static boolean isIPAddress(@NonNull String hostname) {
        return IP4_PATTERN.matcher(hostname).matches() || IP6_PATTERN.matcher(hostname).matches();
    }

    @NonNull
    @Override
    public List<InetAddress> lookup(@NonNull String hostname) throws UnknownHostException {
        if (isIPAddress(hostname)) {
            return List.of(InetAddress.getAllByName(hostname));
        }

        List<InetAddress> servers = mNameservers;
        if (servers.isEmpty()) {
            return Dns.SYSTEM.lookup(hostname);
        }

        UnknownHostException lastError = null;
        for (InetAddress server : servers) {
            try {
                List<InetAddress> resolved = lookupOnServer(hostname, server);
                if (!resolved.isEmpty()) {
                    return resolved;
                }
            } catch (UnknownHostException ex) {
                lastError = ex;
            }
        }

        if (lastError != null) {
            throw lastError;
        }
        throw new UnknownHostException("No A records for " + hostname);
    }

    @NonNull
    private List<InetAddress> lookupOnServer(@NonNull String hostname, @NonNull InetAddress server)
            throws UnknownHostException {
        Lookup lookup;
        try {
            lookup = new Lookup(hostname, Type.A);
        } catch (TextParseException e) {
            throw new UnknownHostException("Invalid hostname: " + hostname);
        }
        SimpleResolver resolver = new SimpleResolver(server);
        resolver.setTimeout(DNS_TIMEOUT);
        lookup.setResolver(resolver);
        // Disable shared static cache so stale pre-login or cross-train IPs are never reused.
        lookup.setCache(null);

        Record[] results = lookup.run();
        if (results == null) {
            throw new UnknownHostException("No results for " + hostname + " via " + server.getHostAddress());
        }
        List<InetAddress> addresses = new ArrayList<>();
        for (Record rec : results) {
            if (rec instanceof ARecord) {
                addresses.add(((ARecord) rec).getAddress());
            }
        }
        if (addresses.isEmpty()) {
            throw new UnknownHostException("No A records for " + hostname + " via " + server.getHostAddress());
        }
        return addresses;
    }
}
