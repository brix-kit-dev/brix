package io.infra.adapter.identity.provider.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * What a request of the identity protocol surface gets when it fails and nobody has answered it: as a rule the
 * database or the state store does not answer. "Not for now" (503) and never 500, so that no console takes it for
 * "not signed in"; a browser on its way to a console lands on the console's error page. The log has the reason.
 * Every 503 of the surface says when to ask again, also when a controller answers it.
 *
 * @since 3.4.0
 */
public final class OutageFilter extends OncePerRequestFilter {

    /** When it is worth asking again. */
    public static final Duration PAUSE = Duration.ofSeconds(5);
    /** The error code, for programs and for the error pages. */
    public static final String ERROR = "temporarily_unavailable";

    /** How Tomcat says that the parameters of a request cannot be decoded. */
    private static final String UNREADABLE_PARAMETERS = "org.apache.tomcat.util.http.InvalidParameterException";

    private static final Logger audit = LoggerFactory.getLogger("brix.identity.audit");

    private final Function<HttpServletRequest, String> errorPage;

    /**
     * Creates the filter.
     *
     * @param errorPage the page that tells the browser of this request why it does not arrive, or {@code null} when
     *                  the request does not lead to a console
     */
    public OutageFilter(Function<HttpServletRequest, String> errorPage) {
        this.errorPage = Objects.requireNonNull(errorPage, "errorPage must not be null");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, new Answer(response));
        } catch (ServletException | RuntimeException e) {
            if (response.isCommitted() || isAboutTheRequest(e)) {
                throw e;
            }
            audit.error("event=identity.request_failed method={} path={}", request.getMethod(),
                    request.getRequestURI(), e);
            response.resetBuffer();
            String page = isNavigation(request) ? errorPage.apply(request) : null;
            if (page != null) {
                response.setStatus(HttpServletResponse.SC_FOUND);
                response.setHeader(HttpHeaders.LOCATION, page + "?reason=" + ERROR);
            } else {
                answer(response, "{\"error\":\"" + ERROR + "\"}");
            }
        }
    }

    /**
     * Whether it is the request that is wrong. Such a failure knows its status, which Spring or the container answers,
     * and it is no outage: anybody can send such a request at any time.
     */
    static boolean isAboutTheRequest(Exception failure) {
        Throwable cause = failure instanceof ServletException wrapped && wrapped.getCause() != null
                ? wrapped.getCause() : failure;
        return cause instanceof ErrorResponse || cause instanceof HttpMessageNotReadableException
                || UNREADABLE_PARAMETERS.equals(cause.getClass().getName());
    }

    /** Answers "not for now" with that JSON. */
    public static void answer(HttpServletResponse response, String json) throws IOException {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(PAUSE.toSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
    }

    /** The answer of whoever gives one. */
    private static final class Answer extends HttpServletResponseWrapper {

        Answer(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setStatus(int status) {
            super.setStatus(status);
            if (status == SC_SERVICE_UNAVAILABLE) {
                setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(PAUSE.toSeconds()));
            }
        }
    }

    private static boolean isNavigation(HttpServletRequest request) {
        String accepts = request.getHeader(HttpHeaders.ACCEPT);
        return "GET".equals(request.getMethod()) && accepts != null && accepts.contains(MediaType.TEXT_HTML_VALUE);
    }
}
