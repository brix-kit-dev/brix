package io.infra.adapter.identity.provider.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

/** One use of a passkey opens one console session (identity-auth {@code BRX-IA-MFA-002}: every login takes it). */
class PlatformLoginTest {

    /** A double click, two tabs that go on at the same time, a browser that sends the request again. */
    @Test
    void ofTwoRequestsAtTheSameTimeOneGetsTheLogin() throws Exception {
        CyclicBarrier bothHaveLooked = new CyclicBarrier(2);
        MockHttpSession session = new MockHttpSession() {
            @Override
            public Object getAttribute(String name) {
                Object found = super.getAttribute(name);
                try {
                    bothHaveLooked.await(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return found;
            }
        };
        Instant now = Instant.now();
        PlatformLogin.open(request(session), HostedLoginAuthentication.platform(7L, "admin", "admin@example.invalid",
                "brix:aal2-phr", List.of("hwk", "user"), now, "sid-1", "cGFzc2tleQ"));

        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            List<Future<Optional<HostedLoginAuthentication>>> taken = two.invokeAll(List.of(
                    () -> PlatformLogin.take(request(session), now), () -> PlatformLogin.take(request(session), now)));
            assertThat(List.of(taken.get(0).get().isPresent(), taken.get(1).get().isPresent()))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            two.shutdownNow();
        }
    }

    private static MockHttpServletRequest request(MockHttpSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        return request;
    }
}
