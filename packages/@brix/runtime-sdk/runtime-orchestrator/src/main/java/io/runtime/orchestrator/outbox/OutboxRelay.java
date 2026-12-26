/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntFunction;

import io.runtime.orchestrator.tracing.MessageTracing;

/**
 * L2B managed relay for committed canonical outbox messages.
 *
 * <p>The relay claims due messages with a lease, publishes them through a
 * broker-neutral transport, then finalizes, retries, or parks each message.
 * It does not inspect Owner business tables and does not expose an API to
 * plugins.</p>
 *
 * <p>Every claim has a token of its own ({@code <relayOwner>:<uuid>}), so relays on several
 * hosts can share one outbox: a relay finalizes only the rows of its own claim, and the store hands out
 * a later message of a type and partition key only together with the earlier ones (root BRX-RS-MESSAGE-027).
 * When the transport stops answering in the middle of a pass, or the relay is being stopped, the rest
 * of the pass goes back untried and spends no attempt (Kafka design D21).</p>
 *
 * <p>A message the receiving side cannot take now through no fault of its own waits without spending an attempt. When
 * the transport says so of its whole type, such as for a topic the broker refuses, the type stays out of the batches until
 * one of its messages leaves, so its backlog neither fills them nor holds back the other types. The store hands out what
 * has been due longest, so the message that waited goes behind the others and the next try falls on another key
 * (standard-link plan §10.28, D87).</p>
 *
 * <p>After the others, one refused type per pass gets a batch of its own, once its pause is over. The first refusal ends
 * it, and the pause doubles with each refusal in a row. A send that times out takes many seconds, so for as long as the
 * last refused one took, the others have the relay for themselves: they keep moving however many types are refused
 * (§10.341).</p>
 *
 * <p>A wait has a budget like the attempts (root BRX-RS-RESILIENCE-002): the pauses grow, with jitter, and a message that
 * has waited {@link OutboxRelayPolicy#maxWait()} is parked with what it waited for. The later messages of its type and
 * key stay behind it untried, so a long outage parks one message of these per limit, and the others leave by themselves
 * once it ends. The relay counts in memory, so a host that restarts starts counting again (standard-link plan D91, D92). A
 * transport that is not ready is no try at all: nothing is claimed, so nothing parks, and that time counts against no
 * wait (D21).</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public final class OutboxRelay implements AutoCloseable {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OutboxRelay.class);
    private static final String ERROR_UNEXPECTED = "OUTBOX_UNEXPECTED";
    private static final int MAX_RELAY_OWNER_LENGTH = 64;

    private final String relayOwner;
    private final OutboxMessageStore store;
    private final OutboxTransport transport;
    private final OutboxRelayPolicy policy;
    private final Clock clock;
    private final IntFunction<Duration> jitter;
    private final OutboxRelayMetrics metrics;
    private final MessageTracing tracing;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final Map<String, RefusedType> refusedTypes = new HashMap<>();
    private final MessageWaits waits;
    private boolean waiting;
    private OffsetDateTime waitingSince;
    private OffsetDateTime othersUntil = OffsetDateTime.MIN;

    /**
     * Creates a relay with the policy's jitter that sends each message in its PRODUCER span (root BRX-RS-OTEL-002).
     */
    public OutboxRelay(
            String relayOwner,
            OutboxMessageStore store,
            OutboxTransport transport,
            OutboxRelayPolicy policy,
            Clock clock,
            OutboxRelayMetrics metrics,
            MessageTracing tracing) {
        this(relayOwner, store, transport, policy, clock,
            ignored -> randomJitter(policy.retryJitterMax()),
            metrics, tracing);
    }

    /**
     * Creates a relay with a jitter of the caller's own.
     */
    public OutboxRelay(
            String relayOwner,
            OutboxMessageStore store,
            OutboxTransport transport,
            OutboxRelayPolicy policy,
            Clock clock,
            IntFunction<Duration> jitter,
            OutboxRelayMetrics metrics,
            MessageTracing tracing) {
        if (relayOwner == null || relayOwner.isBlank()) {
            throw new IllegalArgumentException("relayOwner must not be blank");
        }
        if (relayOwner.length() > MAX_RELAY_OWNER_LENGTH) {
            // The claim token <relayOwner>:<uuid> has to fit the canonical claim_owner column (128).
            throw new IllegalArgumentException("relayOwner must be at most " + MAX_RELAY_OWNER_LENGTH + " characters");
        }
        this.relayOwner = relayOwner;
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.transport = Objects.requireNonNull(transport, "transport must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.waits = new MessageWaits(policy.maxWait());
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.jitter = Objects.requireNonNull(jitter, "jitter must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
        this.tracing = Objects.requireNonNull(tracing, "tracing must not be null");
    }

    /**
     * Claims and processes one due batch.
     *
     * @return batch result
     */
    public OutboxRelayRunResult processDueBatch() {
        OutboxRelayRunResult result = runPass();
        metrics.recordProgress(clock.instant());
        return result;
    }

    private OutboxRelayRunResult runPass() {
        if (!accepting.get()) {
            return new OutboxRelayRunResult(0, 0, 0, 0);
        }
        OffsetDateTime now = now();
        String pending = countBacklog(now);
        boolean ready = transport.ready();
        metrics.recordWaiting(!ready);
        if (!ready) {
            // For example the plugins have not started yet, or the broker cannot be reached: claiming now
            // would spend attempts, or park rows that only wait for their subscribers.
            if (!waiting) {
                waiting = true;
                waitingSince = now;
                log.info("event=outbox.relay_waiting pending={} reason=transport_not_ready", pending);
            }
            return new OutboxRelayRunResult(0, 0, 0, 0);
        }
        if (waiting) {
            waiting = false;
            // Nothing was tried meanwhile, so that time counts against no message. The waits stay: a moment without the
            // transport says nothing about what kept refusing them before it.
            waits.leaveOut(Duration.between(waitingSince, now));
            log.info("event=outbox.relay_resumed pending={}", pending);
        }
        String claim = newClaim();
        OutboxRelayRunResult others = send(claim, store.claimDue(
            claim,
            now,
            policy.leaseDuration(),
            policy.batchSize(),
            Set.copyOf(refusedTypes.keySet())));
        OutboxRelayRunResult refused = tryARefusedType();
        return new OutboxRelayRunResult(others.claimed() + refused.claimed(), others.published() + refused.published(),
            others.retried() + refused.retried(), others.parked() + refused.parked());
    }

    /** Gives the refused type that has waited longest for it a batch of its own, if its pause is over. */
    private OutboxRelayRunResult tryARefusedType() {
        OffsetDateTime now = now();
        String type = refusedTypes.entrySet().stream()
            .filter(refused -> !refused.getValue().tryAgainAt().isAfter(now))
            .min(Comparator.comparing(refused -> refused.getValue().tryAgainAt()))
            .map(Map.Entry::getKey)
            .orElse(null);
        if (type == null || now.isBefore(othersUntil) || waiting || !accepting.get()
                || Thread.currentThread().isInterrupted()) {
            return new OutboxRelayRunResult(0, 0, 0, 0);
        }
        // Where none of its messages leaves or is refused now, such as when the claim fails, it waits as long as before.
        int times = refusedTypes.get(type).times();
        refusedTypes.put(type, new RefusedType(times, nextWaitAt(times)));
        String claim = newClaim();
        List<CanonicalOutboxMessage> due =
            store.claimDueOf(claim, now, policy.leaseDuration(), policy.batchSize(), type);
        if (due.isEmpty()) {
            // Such as the one message that waits, whose own pause ends a moment after its type's.
            refusedTypes.put(type, new RefusedType(times, nextWaitAt(1)));
        }
        return send(claim, due);
    }

    /**
     * Leaves the relay to the other types for as long as a refused try took. A host that was suspended meanwhile, or
     * whose clock jumped, counts far more than that: a minute is the most.
     */
    private void leaveToTheOthers(OffsetDateTime began) {
        OffsetDateTime now = now();
        OffsetDateTime asLong = now.plus(Duration.between(began, now));
        OffsetDateTime longest = now.plus(OutboxRelayPolicy.LONGEST_WAIT);
        OffsetDateTime until = asLong.isBefore(longest) ? asLong : longest;
        if (until.isAfter(othersUntil)) {
            othersUntil = until;
        }
    }

    /** Sends the messages of one claim. */
    private OutboxRelayRunResult send(String claim, List<CanonicalOutboxMessage> messages) {
        metrics.recordClaimed(messages.size());
        int published = 0;
        int retried = 0;
        int parked = 0;
        // The types and keys whose earlier message failed, and the types refused: their later messages wait, untried.
        Set<Line> heldBack = new HashSet<>();
        Set<String> refused = new HashSet<>();
        boolean stopped = false;
        for (CanonicalOutboxMessage message : messages) {
            // A full batch whose sends all run into their time limit takes many minutes, and is no relay that hangs.
            metrics.recordProgress(clock.instant());
            Line line = new Line(message.messageType(), message.partitionKey());
            if (stopped || heldBack.contains(line) || refused.contains(message.messageType())) {
                handBack(claim, message);
                continue;
            }
            if (!accepting.get() || Thread.currentThread().isInterrupted()) {
                stopped = true;
                handBack(claim, message);
                continue;
            }
            OutboxTransportException failure = null;
            OffsetDateTime began = now();
            try {
                send(message);
            } catch (OutboxTransportException ex) {
                failure = ex;
            } catch (RuntimeException ex) {
                failure = new OutboxTransportException(ERROR_UNEXPECTED, "Unexpected relay failure", ex);
            }
            if (failure != null && !failure.permanent() && Thread.currentThread().isInterrupted()) {
                // The relay is being stopped: the send was cut short, not refused. The message keeps its
                // attempt and is sent again by the next pass (perhaps twice; the inboxes deduplicate).
                stopped = true;
                handBack(claim, message);
                continue;
            }
            try {
                if (failure != null && failure.unavailable()) {
                    // The receiving side cannot take it now (a subscriber not started or its database down, brokers
                    // that refuse writes): it waits without spending an attempt, as the transport's own outages do
                    // (Kafka design §14 K11, D21). So do the later ones of its type and key, and all of its type if the
                    // transport says so.
                    MessageWaits.Wait wait = waits.refused(message.messageId(), now());
                    if (failure.wholeType()) {
                        refused.add(message.messageType());
                        RefusedType before = refusedTypes.get(message.messageType());
                        int times = before == null ? 1 : before.times() + 1;
                        refusedTypes.put(message.messageType(), new RefusedType(times, nextWaitAt(times)));
                        leaveToTheOthers(began);
                    }
                    Duration waited = Duration.between(wait.since(), now());
                    if (waited.compareTo(policy.maxWait()) >= 0) {
                        log.warn("event=outbox.wait_limit_reached type={} message_id={} code={} waited_s={}",
                            message.messageType(), message.messageId(), failure.errorCode(), waited.toSeconds());
                        park(claim, message, failure);
                        parked++;
                    } else {
                        store.releaseWaiting(claim, message.messageId(), nextWaitAt(wait.times()), failure.errorCode());
                        metrics.recordWait(message.messageType(), failure.errorCode());
                        heldBack.add(line);
                        log.info("event=outbox.delivery_waiting type={} message_id={} code={}", message.messageType(),
                            message.messageId(), failure.errorCode());
                    }
                    stopped = transportLost(messages.size() - published - parked);
                } else if (failure == null) {
                    store.markPublished(claim, message.messageId(), now());
                    metrics.recordPublished(message.messageType());
                    waits.forget(message.messageId());
                    refusedTypes.remove(message.messageType());
                    published++;
                } else if (shouldPark(message, failure)) {
                    park(claim, message, failure);
                    parked++;
                } else {
                    store.releaseForRetry(claim, message.messageId(), nextAvailableAt(message), failure.errorCode());
                    metrics.recordRetry(message.messageType(), failure.errorCode());
                    heldBack.add(line);
                    retried++;
                    stopped = transportLost(messages.size() - published - parked);
                }
            } catch (RuntimeException lost) {
                // The claim was lost (the lease expired and another pass took the row): its new claimant decides.
                log.warn("event=outbox.claim_lost type={} message_id={}", message.messageType(), message.messageId(), lost);
                heldBack.add(line);
            }
        }
        return new OutboxRelayRunResult(messages.size(), published, retried, parked);
    }

    private String newClaim() {
        return relayOwner + ":" + UUID.randomUUID();
    }

    /** What leaves in its order: the messages of one type with the same partition key. */
    private record Line(String messageType, String partitionKey) {
    }

    /**
     * A type the transport refused.
     *
     * @param times how often in a row
     * @param tryAgainAt when its pause is over
     */
    private record RefusedType(int times, OffsetDateTime tryAgainAt) {
    }

    /**
     * Stops admitting new polling passes. In-flight processing finishes in the
     * caller thread before this method returns.
     */
    public void drain() {
        accepting.set(false);
    }

    @Override
    public void close() {
        drain();
    }

    private void park(String claim, CanonicalOutboxMessage message, OutboxTransportException failure) {
        store.park(claim, message.messageId(), failure.errorCode(), now());
        metrics.recordParked(message.messageType(), failure.errorCode());
        waits.forget(message.messageId());
        log.warn("event=outbox.parked type={} message_id={} code={} attempts={}",
            message.messageType(), message.messageId(), failure.errorCode(), message.attemptCount(), failure);
    }

    /** Whether the transport went away during the pass: the rest of it then goes back untried and the relay waits. */
    private boolean transportLost(int left) {
        if (transport.ready()) {
            return false;
        }
        waiting = true;
        waitingSince = now();
        metrics.recordWaiting(true);
        log.info("event=outbox.relay_waiting pending={} reason=transport_lost_during_pass", left);
        return true;
    }

    /**
     * Counts what the outbox holds, for the meters, and returns how much of it waits to be sent. The longer the queue, the
     * longer that takes, up to the database's limit for a statement. The queue must not stop moving because of it, so a
     * pass goes on without the numbers.
     */
    private String countBacklog(OffsetDateTime now) {
        try {
            OutboxBacklogSnapshot backlog = store.readBacklog(now);
            metrics.recordBacklog(backlog);
            return String.valueOf(backlog.pendingCount());
        } catch (RuntimeException failure) {
            log.warn("event=outbox.backlog_not_counted relay={} reason={}", relayOwner, failure.toString());
            return "unknown";
        }
    }

    /** Sends the message in its PRODUCER span, with the span's trace context (root BRX-RS-OTEL-002). */
    private void send(CanonicalOutboxMessage message) {
        try (MessageTracing.MessageSpan span = tracing.producer(message)) {
            try {
                transport.publish(message.withTraceContext(span.traceparent(), span.tracestate()));
            } catch (RuntimeException failure) {
                span.failed(failure);
                throw failure;
            }
        }
    }

    private boolean shouldPark(CanonicalOutboxMessage message, OutboxTransportException ex) {
        return ex.permanent() || message.attemptCount() >= policy.maxAttempts();
    }

    private OffsetDateTime nextAvailableAt(CanonicalOutboxMessage message) {
        return now().plus(policy.backoffAfter(message.attemptCount())).plus(jitter.apply(message.attemptCount()));
    }

    /** When a message the receiving side could not take is tried again. */
    private OffsetDateTime nextWaitAt(int times) {
        return now().plus(policy.waitAfter(times)).plus(jitter.apply(times));
    }

    private void handBack(String claim, CanonicalOutboxMessage message) {
        try {
            store.releaseUntried(claim, message.messageId());
        } catch (RuntimeException lost) {
            log.warn("event=outbox.claim_lost type={} message_id={}", message.messageType(), message.messageId(), lost);
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }


    private static Duration randomJitter(Duration max) {
        long upperBound = max.toMillis() + 1L;
        if (upperBound <= 1L) {
            return Duration.ZERO;
        }
        long millis = ThreadLocalRandom.current().nextLong(0L, upperBound);
        return Duration.ofMillis(millis);
    }
}
