package io.infra.adapter.identity.provider.bff;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.infra.adapter.identity.provider.support.EncryptedStateStore;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.StateStoreCapability;
import tools.jackson.databind.json.JsonMapper;

/** When a console's session is over, and that it stays over (identity-auth {@code BRX-IA-SESSION-005}, §12). */
class BffSessionStoreTest {

    private static final Duration LONGEST = Duration.ofHours(12);

    private final SetClock clock = new SetClock();
    private final StepByStepStore steps = new StepByStepStore();
    private final EncryptedStateStore store =
            new EncryptedStateStore(steps, new PlainEncryption(), JsonMapper.builder().build());
    private final LoginSessionRevocations revocations = new LoginSessionRevocations(store, LONGEST);
    private final BffSessionStore sessions =
            new BffSessionStore(store, "bff:", Duration.ofMinutes(30), revocations, clock);

    /** The request has read the session before; it writes it back at whatever moment of the end. */
    @Test
    void aSessionThatHasEndedIsNotBroughtBackByARequestUnderWay() {
        for (int step = 1; step <= 4; step++) {
            String id = sessions.create(session("sid-1")).orElseThrow();
            BffSession read = sessions.find(id).orElseThrow();
            steps.before(step, () -> sessions.keep(id, read));
            sessions.end(id);
            steps.finish();
            assertThat(sessions.find(id)).as("written back before step %s of the end", step).isEmpty();
        }
        for (int step = 1; step <= 5; step++) {
            String id = sessions.create(session("sid-1")).orElseThrow();
            BffSession read = sessions.find(id).orElseThrow();
            steps.before(step, () -> sessions.end(id));
            sessions.keep(id, read);
            steps.finish();
            assertThat(sessions.find(id)).as("ended before step %s of the write", step).isEmpty();
        }
    }

    /** Somebody switches the tenant in one tab and signs out in another. */
    @Test
    void aLoginThatHasEndedOpensNoSession() {
        revocations.revoke("sid-1");
        assertThat(sessions.create(session("sid-1"))).isEmpty();
        assertThat(steps.values.keySet()).noneMatch(key -> key.contains("bff:session:"));
        assertThat(sessions.create(session("sid-2"))).isPresent();
    }

    @Test
    void aSessionIsOverAtItsEndAlsoInAStoreThatStillHasIt() {
        String id = sessions.create(session("sid-1")).orElseThrow();
        clock.now = clock.now.plus(LONGEST).minusSeconds(1);
        assertThat(sessions.find(id)).isPresent();
        clock.now = clock.now.plusSeconds(1);
        assertThat(sessions.find(id)).isEmpty();
    }

    @Test
    void theUseOfASessionIsRecordedOnceAMinute() {
        String id = sessions.create(session("sid-1")).orElseThrow();
        Instant opened = clock.now;
        clock.now = opened.plusSeconds(59);
        assertThat(sessions.find(id).orElseThrow().lastSeenAt()).isEqualTo(opened.getEpochSecond());
        clock.now = opened.plusSeconds(60);
        assertThat(sessions.find(id).orElseThrow().lastSeenAt()).isEqualTo(opened.getEpochSecond() + 60);
        clock.now = opened.plusSeconds(61);
        assertThat(sessions.find(id).orElseThrow().lastSeenAt()).isEqualTo(opened.getEpochSecond() + 60);
    }

    private BffSession session(String sid) {
        long now = clock.now.getEpochSecond();
        return new BffSession("csrf", now, now + LONGEST.toSeconds(), now, "access", now + 900, "refresh", "id", "26",
                "admin@example.test", "admin", "platform", null, null, null, null, "brix:aal2-phr",
                List.of("hwk", "user"), now, sid);
    }

    private static final class SetClock extends Clock {

        Instant now = Instant.parse("2026-12-28T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Forgets nothing by itself, and lets somebody else act before one of its next steps. */
    private static final class StepByStepStore implements StateStoreCapability {

        final Map<String, Object> values = new HashMap<>();
        private int stepsUntil;
        private Runnable somebodyElse;

        void before(int step, Runnable action) {
            stepsUntil = step;
            somebodyElse = action;
        }

        /** Whoever has not had a turn yet has it now. */
        void finish() {
            stepsUntil = 1;
            step();
        }

        private void step() {
            if (somebodyElse != null && --stepsUntil == 0) {
                Runnable action = somebodyElse;
                somebodyElse = null;
                action.run();
            }
        }

        @Override
        public <T> Optional<T> get(String key, Class<T> type) {
            step();
            return Optional.ofNullable(values.get(key)).map(type::cast);
        }

        @Override
        public void put(String key, Object value) {
            step();
            values.put(key, value);
        }

        @Override
        public void put(String key, Object value, Duration ttl) {
            put(key, value);
        }

        @Override
        public void remove(String key) {
            step();
            values.remove(key);
        }

        @Override
        public boolean exists(String key) {
            return get(key, Object.class).isPresent();
        }
    }

    private static final class PlainEncryption implements SecretEncryptionCapability {

        @Override
        public String encryptSecret(String plaintextSecret) {
            return plaintextSecret;
        }

        @Override
        public String decryptSecret(String encryptedSecret) {
            return encryptedSecret;
        }
    }
}
