package io.infra.adapter.identity.provider.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Request limit per source ({@link CallerSource}) for the identity protocol surface (root
 * {@code BRX-RS-SECURITY-011} (2)). Behind a reverse proxy the source is the address the
 * servlet container reports, so the Host decides whether forwarded addresses are trusted.
 *
 * <p>The BFF's own token requests count for nobody: they all come from this process, so
 * beyond the limit no session of any user could be renewed (standard-link plan point 45c-5,
 * D290). The filter knows them by the client's credentials, never by their address, which a
 * proxy on this machine has too. One that waited for a thread until the BFF had given it up
 * ({@link AnswerBy}) ends here: the BFF may have renewed the session since, and the refresh
 * token would count as stolen.</p>
 *
 * @since 3.2.0
 */
public final class ProtocolRateLimitFilter extends OncePerRequestFilter {

    private final SourceRateLimiter limiter;
    private final List<String> bffAuthorizations;

    /**
     * Creates the filter.
     *
     * @param requestsPerMinute how many requests a source may send in a minute
     * @param bffAuthorizations the {@code Authorization} of the BFF's token requests, one for each console
     */
    public ProtocolRateLimitFilter(int requestsPerMinute, List<String> bffAuthorizations) {
        this.limiter = new SourceRateLimiter(requestsPerMinute, Duration.ofMinutes(1));
        this.bffAuthorizations = List.copyOf(bffAuthorizations);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (bffAuthorizations.stream().anyMatch(own -> Secrets.matches(own, authorization))) {
            AnswerBy.begin(request.getParameter(AnswerBy.PARAMETER));
            try {
                if (AnswerBy.passed()) {
                    refuse(response, 503, "temporarily_unavailable");
                } else {
                    chain.doFilter(request, response);
                }
            } finally {
                AnswerBy.end();
            }
        } else if (limiter.tryAcquire(CallerSource.of(request))) {
            chain.doFilter(request, response);
        } else {
            response.setHeader("Retry-After", "60");
            refuse(response, 429, "too_many_requests");
        }
    }

    private static void refuse(HttpServletResponse response, int status, String error) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(("{\"error\":\"" + error + "\"}").getBytes(StandardCharsets.UTF_8));
    }
}
