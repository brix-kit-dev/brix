package io.infra.adapter.identity.provider.support;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives each request of the identity protocol surface a trace ID in the log context, as the Dispatcher does for the
 * calls of endpoints. The identity Owner takes it from there into the audit, so what one request changed belongs
 * together (super-admin §15.5). A caller's own trace is not used: anybody can send any.
 *
 * @since 3.4.0
 */
public final class RequestTraceFilter extends OncePerRequestFilter {

    private static final String TRACE_ID = "traceId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String outer = MDC.get(TRACE_ID);
        MDC.put(TRACE_ID, UUID.randomUUID().toString().replace("-", ""));
        try {
            chain.doFilter(request, response);
        } finally {
            if (outer == null) {
                MDC.remove(TRACE_ID);
            } else {
                MDC.put(TRACE_ID, outer);
            }
        }
    }
}
