package io.infra.adapter.identity.provider.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

/** How long a key is out of tries, and what never gives it more (standard-link plan point 45c-6, D291). */
class SourceRateLimiterTest {

    private static final Duration WINDOW = Duration.ofMinutes(15);

    private final SettableClock clock = new SettableClock();
    private final SourceRateLimiter limiter = new SourceRateLimiter(2, WINDOW, clock);

    @Test
    void aKeyWithoutTriesGetsNewOnesWhenItsWindowEnds() {
        useUp("a");
        clock.now = clock.now.plus(WINDOW).minusMillis(1);
        assertThat(limiter.take("a")).isEmpty();
        clock.now = clock.now.plusMillis(1);
        assertThat(limiter.take("a")).isPresent();
    }

    @Test
    void aPlaceGivenBackLateOrTwiceGivesNobodyMoreTries() {
        SourceRateLimiter.Place ofTheWindowBefore = limiter.take("a").orElseThrow();
        clock.now = clock.now.plus(WINDOW);
        useUp("a");
        ofTheWindowBefore.giveBack();
        assertThat(limiter.take("a")).isEmpty();

        SourceRateLimiter.Place beforeTheReset = limiter.take("b").orElseThrow();
        limiter.reset("b");
        useUp("b");
        beforeTheReset.giveBack();
        assertThat(limiter.take("b")).isEmpty();

        SourceRateLimiter.Place twice = limiter.take("c").orElseThrow();
        assertThat(limiter.take("c")).isPresent();
        twice.giveBack();
        twice.giveBack();
        assertThat(limiter.take("c")).isPresent();
        assertThat(limiter.take("c")).isEmpty();
    }

    @Test
    void of50000KeysTheOneNotUsedForLongestMakesRoom() {
        useUp("used again");
        useUp("not used again");
        for (int key = 2; key < 50_000; key++) {
            limiter.take("key " + key);
        }
        assertThat(limiter.take("used again")).as("50,000 have room").isEmpty();
        limiter.take("one more");
        assertThat(limiter.take("used again")).isEmpty();
        assertThat(limiter.take("not used again")).isPresent();
    }

    private void useUp(String key) {
        assertThat(limiter.take(key)).isPresent();
        assertThat(limiter.take(key)).isPresent();
        assertThat(limiter.take(key)).isEmpty();
    }

    private static final class SettableClock extends Clock {

        private Instant now = Instant.parse("2026-12-20T09:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
