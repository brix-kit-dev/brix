package io.infra.adapter.identity.provider.support;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Fixed-window counters per key, kept in this process and bounded in size.
 *
 * <p>Used for the request limit of the identity protocol surface and for failed-login
 * throttling per account and source (root {@code BRX-RS-SECURITY-014}); neither locks the
 * identity for other entries or sources.</p>
 *
 * <p>An attempt takes its place before it is judged, and only a wrong one keeps it. If wrong
 * attempts were counted after they are judged, all that arrive together would get through
 * (standard-link plan point 45c-6, D291).</p>
 *
 * @since 3.2.0
 */
public final class SourceRateLimiter {

    private static final int MAX_KEYS = 50_000;

    private final int limit;
    private final long windowMillis;
    private final Clock clock;
    private final Map<String, long[]> windows = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> eldest) {
            return size() > MAX_KEYS;
        }
    };

    public SourceRateLimiter(int limit, Duration window) {
        this(limit, window, Clock.systemUTC());
    }

    public SourceRateLimiter(int limit, Duration window, Clock clock) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        this.limit = limit;
        this.windowMillis = window.toMillis();
        this.clock = clock;
    }

    /** Counts one event; returns {@code false} when the key already used up its window. */
    public boolean tryAcquire(String key) {
        return take(key).isPresent();
    }

    /** Takes a place for an attempt that is still to be judged; empty when the key already used up its window. */
    public synchronized Optional<Place> take(String key) {
        long now = clock.millis();
        long[] window = windows.get(key);
        if (window == null || now - window[0] >= windowMillis) {
            window = new long[] {now, 0};
            windows.put(key, window);
        }
        if (window[1] >= limit) {
            return Optional.empty();
        }
        window[1]++;
        return Optional.of(new Place(window));
    }

    /** Returns whether the key has used up its window, without counting. */
    public synchronized boolean isExhausted(String key) {
        long[] window = windows.get(key);
        return window != null && clock.millis() - window[0] < windowMillis && window[1] >= limit;
    }

    public synchronized void reset(String key) {
        windows.remove(key);
    }

    /** The place of one attempt, in the window it arrived in. */
    public final class Place {

        private final long[] window;
        private boolean held = true;

        private Place(long[] window) {
            this.window = window;
        }

        /**
         * Judges the attempt. A wrong one keeps its place; one that was right, or that the host
         * failed to judge, gives it back.
         */
        public <T> T judge(Supplier<T> judgement, Predicate<? super T> wrong) {
            boolean counts = false;
            try {
                T verdict = judgement.get();
                counts = wrong.test(verdict);
                return verdict;
            } finally {
                if (!counts) {
                    giveBack();
                }
            }
        }

        /** Does nothing when the place is given back already. */
        public void giveBack() {
            synchronized (SourceRateLimiter.this) {
                if (held) {
                    held = false;
                    window[1]--;
                }
            }
        }
    }
}
