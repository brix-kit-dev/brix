package io.infra.adapter.identity.provider.support;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Whom a limit per source counts a request for (root {@code BRX-RS-SECURITY-011},
 * {@code BRX-RS-SECURITY-014}): the address the host took the request's caller to have, and over
 * IPv6 the /64 network of that address. A single line has such a network to itself, so a limit per
 * address would give its owner 2^64 new starts (standard-link plan point 45c-5, D290). Logs and
 * audits keep the whole address.
 *
 * @since 3.4.0
 */
public final class CallerSource {

    private static final int IPV6_BYTES = 16;
    private static final int NETWORK_BYTES = 8;

    private CallerSource() {
    }

    /** The key to count the request under. */
    public static String of(HttpServletRequest request) {
        // The servlet container has no address when the caller has gone.
        String address = String.valueOf(request.getRemoteAddr());
        if (address.indexOf(':') < 0) {
            return address;
        }
        try {
            InetAddress caller = InetAddress.getByName(address);
            byte[] bytes = caller.getAddress();
            // An IPv4 address that was written as an IPv6 one comes back as IPv4.
            return bytes.length == IPV6_BYTES ? HexFormat.of().formatHex(bytes, 0, NETWORK_BYTES) + "/64"
                    : caller.getHostAddress();
        } catch (UnknownHostException e) {
            return address;
        }
    }
}
