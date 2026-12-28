package io.infra.adapter.identity.provider.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;

import io.infra.adapter.identity.provider.support.LoginCookie;

/** Which authorization request a login continues with (standard-link plan point 45c-7, D292). */
class AuthorizationEntryPointTest {

    private static final String QUERY = "response_type=code&client_id=console&note=%E4%BD%A0,;";
    private static final String LONGEST = "x".repeat(2048);
    private static final int MOST_OF_A_COOKIE = 4096;

    private final AuthorizationEntryPoint entryPoint = new AuthorizationEntryPoint(
            (request, response, exception) -> response.setStatus(HttpServletResponse.SC_FOUND),
            (request, response, exception) -> { throw new AssertionError("not the platform console's"); },
            Duration.ofMinutes(10));

    @Test
    void theBrowserKeepsTheQuery() throws Exception {
        assertThat(continuedWith(answerTo("GET", QUERY))).isEqualTo(QUERY);

        MockHttpServletResponse longest = answerTo("GET", LONGEST);
        assertThat(continuedWith(longest)).isEqualTo(LONGEST);
        assertThat(longest.getHeader(HttpHeaders.SET_COOKIE).length()).isLessThan(MOST_OF_A_COOKIE);
    }

    @Test
    void aRequestThatCannotBeKeptEndsTheOneBefore() throws Exception {
        assertThat(answerTo("GET", LONGEST + "x").getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0;");
        assertThat(answerTo("GET", null).getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0;");
        assertThat(answerTo("POST", QUERY).getHeader(HttpHeaders.SET_COOKIE))
                .as("its parameters are in the body").contains("Max-Age=0;");
    }

    private MockHttpServletResponse answerTo(String method, String query) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/oauth2/authorize");
        request.setQueryString(query);
        MockHttpServletResponse response = new MockHttpServletResponse();
        entryPoint.commence(request, response, new InsufficientAuthenticationException("nobody"));
        assertThat(request.getSession(false)).isNull();
        return response;
    }

    private static String continuedWith(MockHttpServletResponse response) {
        MockHttpServletRequest next = new MockHttpServletRequest();
        next.setCookies(new Cookie("other", "x"), response.getCookies()[0]);
        return LoginCookie.REQUEST.read(next).orElse(null);
    }
}
