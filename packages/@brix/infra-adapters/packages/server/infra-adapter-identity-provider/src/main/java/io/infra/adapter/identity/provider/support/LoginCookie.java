package io.infra.adapter.identity.provider.support;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.util.WebUtils;

/**
 * What a login needs before somebody has signed in. The browser keeps it and the host does not: anybody can begin a
 * login, and whatever the host kept for one could fill its memory, or a limit on it could keep people out (root
 * {@code BRX-RS-SECURITY-001}; standard-link plan point 45c-7, D292). The login session begins with the right password
 * or passkey, or with the link of an invitation or an account setup.
 *
 * <p>A cookie holds nothing that its browser may not know, and whoever reads it checks it like a parameter. So it is
 * encoded for the header and neither encrypted nor signed.</p>
 *
 * @since 3.4.0
 */
public enum LoginCookie {

    /** The query of the authorization request that the login continues with. */
    REQUEST("__Host-brix-idp-request"),
    /** The same for a login to the platform console, so that neither login continues with the other's. */
    PLATFORM_REQUEST("__Host-brix-idp-platform-request"),
    /**
     * The challenge that this browser's passkey is to sign, so that no other browser brings the answer. Whether it
     * still works is in the state store, under an entry that runs out by itself.
     */
    PLATFORM_CHALLENGE("__Host-brix-idp-platform-challenge"),
    /** The identifier that the caller gave. */
    IDENTIFIER("__Host-brix-idp-identifier");

    private final String cookieName;

    LoginCookie(String cookieName) {
        this.cookieName = cookieName;
    }

    public Optional<String> read(HttpServletRequest request) {
        Cookie cookie = WebUtils.getCookie(request, cookieName);
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new String(Base64.getUrlDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public void write(HttpServletResponse response, String value, Duration maxAge) {
        // Only the login page's own calls read it, and those come from the same site.
        ResponseCookie cookie = ResponseCookie.from(cookieName,
                        Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8)))
                .secure(true)
                .httpOnly(true)
                .path("/")
                .sameSite("Strict")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void clear(HttpServletResponse response) {
        write(response, "", Duration.ZERO);
    }
}
