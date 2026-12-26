/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxTransport;
import io.runtime.orchestrator.outbox.OutboxTransportException;

/**
 * The host's queue of BEST_EFFORT events (waits and connections design §3.3, D388): the call that publishes one never
 * waits, the queue is bounded, a type that cannot be sent keeps no other waiting, and whatever is dropped is counted
 * with its reason.
 */
@Timeout(60)
class QueuedBestEffortSenderTest {

    private static final Duration SOON = Duration.ofSeconds(10);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Broker broker = new Broker();
    private QueuedBestEffortSender sender = started(Duration.ofSeconds(5));

    @AfterEach
    void stop() {
        broker.answerAll();
        sender.stop();
    }

    @Test
    void theNextEventGoesBeforeTheLastOnesAnswerIsThere() {
        send("event-1", "event-2", "event-3");

        await("all three handed over", () -> broker.taken().size() == 3);
        assertEquals(List.of("event-1", "event-2", "event-3"), broker.taken());
        assertEquals(Map.of(), dropped(), "and none has its answer");
    }

    @Test
    void theCallReturnsAtOnceWhileTheTransportTakesNothing() {
        broker.blocks();

        long began = System.nanoTime();
        send("event-1", "event-2", "event-3");

        assertTrue(Duration.ofNanos(System.nanoTime() - began).toMillis() < 2_000, "the call does not wait");
        broker.unblocks();
        await("they go once the transport takes events again", () -> broker.taken().size() == 3);
        assertEquals(List.of("event-1", "event-2", "event-3"), broker.taken());
    }

    @Test
    void anEventOnTopOfWhatTheHostHoldsIsDroppedUntilAnAnswerMakesRoom() {
        IntStream.rangeClosed(1, QueuedBestEffortSender.MAX_EVENTS).forEach(i -> send("event-" + i));
        await("handed over, unanswered", () -> broker.taken().size() == QueuedBestEffortSender.MAX_EVENTS);

        send("one-too-many");
        assertEquals(Map.of("BEST_EFFORT_QUEUE_FULL", 1), dropped());

        broker.answer("event-1");
        send("event-after");
        await("the next one goes", () -> broker.taken().contains("event-after"));
        assertEquals(Map.of("BEST_EFFORT_QUEUE_FULL", 1), dropped());
        assertFalse(broker.taken().contains("one-too-many"));
    }

    @Test
    void theHostHoldsSixteenMegabytesOfPayloadsAtMost() {
        // Two bytes each in UTF-8, one character each in memory. The key counts too.
        String quarter = "\"" + "é".repeat((PayloadLimit.MAX_BYTES - 2 - "heartbeat ".length()) / 2) + " \"";
        IntStream.rangeClosed(1, 64).forEach(i -> sender.send(event("event-" + i, quarter)));

        sender.send(event("one-more", "1"));

        assertEquals(Map.of("BEST_EFFORT_QUEUE_FULL", 1), dropped());
        await("the others go", () -> broker.taken().size() == 64);
        broker.answer("event-1");
        send("event-after");
        await("an answer makes room", () -> broker.taken().contains("event-after"));
    }

    @Test
    void whatTheTransportDoesNotTakeIsCountedWithItsCodeAndTheNextOneGoes() {
        broker.refuses("topic", () -> {
            throw new OutboxTransportException("KAFKA_TOPIC_UNAVAILABLE", "no topic", null);
        });
        broker.refuses("closed", () -> {
            throw new IllegalStateException("the producer is closed");
        });
        broker.refuses("class", () -> {
            throw new NoClassDefFoundError("io/runtime/Missing");
        });

        send("topic", "closed", "class", "event-1", "event-2");
        await("the others go", () -> broker.taken().size() == 2);
        assertEquals(Map.of("KAFKA_TOPIC_UNAVAILABLE", 1, "BEST_EFFORT_SEND_FAILED", 2), dropped());

        broker.fail("event-1", new OutboxTransportException("KAFKA_SEND_TIMEOUT", "no answer", null));
        broker.fail("event-2", new IllegalStateException("something else"));
        await("both counted", () -> dropped().equals(
            Map.of("KAFKA_TOPIC_UNAVAILABLE", 1, "BEST_EFFORT_SEND_FAILED", 3, "KAFKA_SEND_TIMEOUT", 1)));
    }

    @Test
    void aTypeTheTransportCanTakeNoneOfKeepsTheOtherTypesWaitingForOneTryOnly() {
        // As a topic that is gone: Kafka's producer waits for it, and gives up after its timeout.
        broker.takesNoneOf("Gone", Duration.ofMillis(500));

        IntStream.rangeClosed(1, 20).forEach(i -> sender.send(event("Gone", "gone-" + i, "{}")));
        send("event-1");

        await("the other type's event goes", () -> broker.taken().equals(List.of("event-1")));
        assertEquals(1, broker.triesOf("Gone"));
        assertEquals(20, dropped("Gone", "KAFKA_SEND_TIMEOUT"), "every one is counted with what the transport said");

        await("the type is tried again after as long as the try took", () -> {
            sender.send(event("Gone", "gone-later", "{}"));
            return broker.triesOf("Gone") == 2;
        });
    }

    @Test
    void aMeterThatFailsEndsNeitherTheCallNorTheQueue() {
        broker.refuses("event-1", () -> {
            throw new IllegalStateException("the producer is closed");
        });
        QueuedBestEffortSender other = new QueuedBestEffortSender(() -> broker, (type, code) -> {
            throw new IllegalStateException("the registry is closed");
        }, Duration.ofSeconds(5));
        other.start();
        try {
            other.send(event("event-1", "{}"));
            other.send(event("event-2", "{}"));

            await("the next one goes", () -> broker.taken().equals(List.of("event-2")));
        } finally {
            broker.answerAll();
            other.stop();
        }
        other.send(event("after-the-stop", "{}"));
    }

    @Test
    void theAgeOfTheOldestEventTheHostHoldsShowsAQueueThatHasStopped() {
        assertEquals(0, oldestAge());
        send("event-1", "event-2");
        await("it grows until the answer is there", () -> oldestAge() > 0.05);

        broker.answer("event-1");
        broker.answer("event-2");

        await("nothing is held", () -> oldestAge() == 0);
    }

    @Test
    void anInterruptASendLeavesBehindReachesNoOtherEvent() {
        // The in-process transport of automated tests runs the handlers on this thread.
        broker.afterEach(() -> Thread.currentThread().interrupt());

        send("event-1", "event-2", "event-3");

        await("all three go", () -> broker.taken().size() == 3);
        assertEquals(List.of(false, false, false), broker.interruptedBefore());
        send("event-4");
        await("and the next one", () -> broker.taken().size() == 4);
    }

    @Test
    void aStoppingHostTakesNoMoreEventsAndWaitsForTheAnswers() {
        send("event-1", "event-2");
        await("handed over", () -> broker.taken().size() == 2);
        ExecutorService host = Executors.newSingleThreadExecutor();
        try {
            Future<?> stopping = host.submit(() -> sender.stop());
            // The first ones may still be taken: they are held and answered like the two before them.
            await("it takes no more", () -> {
                send("late");
                return dropped().containsKey("BEST_EFFORT_HOST_STOPPING");
            });
            assertFalse(stopping.isDone(), "it waits for the answers");

            await("it stops once they are there", () -> {
                broker.answerAll();
                return stopping.isDone();
            });
            assertEquals(Map.of("BEST_EFFORT_HOST_STOPPING", 1), dropped(), "nothing it held was dropped");
            assertFalse(sender.isRunning());
        } finally {
            host.shutdownNow();
        }
    }

    @Test
    void aHostThatStopsWhileTheBrokerDoesNotAnswerDropsWhatItStillHolds() {
        sender.stop();
        sender = started(Duration.ofMillis(200));
        send("handed-over");
        await("handed over", () -> broker.taken().size() == 1);
        broker.blocks();
        send("in-hand", "waiting-1", "waiting-2");
        await("the transport has it in hand", broker::busy);

        long began = System.nanoTime();
        sender.stop();

        assertTrue(Duration.ofNanos(System.nanoTime() - began).toSeconds() < 5, "the stop is bounded");
        assertEquals(Map.of("BEST_EFFORT_HOST_STOPPING", 4), dropped());
        await("the thread ends, though it was waiting for the broker", () -> !broker.busy());
        broker.answer("handed-over");
        assertEquals(Map.of("BEST_EFFORT_HOST_STOPPING", 4), dropped(), "an answer after that changes nothing");
        assertEquals(List.of("handed-over"), broker.taken());
    }

    @Test
    void aHostThatStartsAgainSendsAgain() {
        send("event-1");
        await("sent", () -> broker.taken().size() == 1);
        broker.answer("event-1");
        sender.stop();
        send("while-stopped");

        sender.start();
        send("event-2");

        await("sent by the second start", () -> broker.taken().equals(List.of("event-1", "event-2")));
        assertEquals(Map.of("BEST_EFFORT_HOST_STOPPING", 1), dropped());
    }

    @Test
    void aThreadOfTheFirstStartTakesNoSignalOfTheSecond() {
        // CI ran into it once: the first start's thread had not run since stop(), still stood in the wait and took the
        // signal of the next event. This one stands in for it: stop() does not interrupt it.
        ReentrantLock lock = (ReentrantLock) ReflectionTestUtils.getField(sender, "lock");
        Condition arrived = (Condition) ReflectionTestUtils.getField(sender, "arrived");
        Thread late = new Thread(() -> {
            lock.lock();
            try {
                arrived.awaitUninterruptibly();
            } finally {
                lock.unlock();
            }
        }, "late");
        late.setDaemon(true);
        late.start();
        await("it waits", () -> LockSupport.getBlocker(late) == arrived);

        sender.stop();
        sender.start();
        Thread second = (Thread) ReflectionTestUtils.getField(sender, "thread");
        await("the second start's thread waits", () -> LockSupport.getBlocker(second) == arrived);
        send("event-1");

        await("sent", () -> broker.taken().equals(List.of("event-1")));
    }

    @Test
    void theHostStopsItAfterTheWebServer() {
        // A lower phase stops later and starts earlier.
        assertTrue(sender.getPhase() < WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE);
        assertTrue(sender.isAutoStartup());
    }

    @Test
    void theLogNamesOneOfManyDroppedEvents() {
        Logger logger = (Logger) LoggerFactory.getLogger(QueuedBestEffortSender.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            IntStream.rangeClosed(1, QueuedBestEffortSender.MAX_EVENTS).forEach(i -> send("event-" + i));

            IntStream.rangeClosed(1, 500).forEach(i -> send("dropped-" + i));
        } finally {
            logger.detachAppender(logged);
        }

        assertEquals(Map.of("BEST_EFFORT_QUEUE_FULL", 500), dropped());
        List<String> lines = logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertTrue(lines.size() < 10, lines.size() + " lines for 500 dropped events");
        assertEquals("event=event.best_effort_dropped type=Heartbeat event_id=dropped-1 code=BEST_EFFORT_QUEUE_FULL"
            + " total=1", lines.get(0));
    }

    @Test
    void aTransportWithoutAnAsynchronousSendIsAskedToPublish() {
        List<String> published = new CopyOnWriteArrayList<>();
        OutboxTransport synchronous = message -> published.add(message.eventId());
        QueuedBestEffortSender other = new QueuedBestEffortSender(() -> synchronous, BestEffortEventMetrics.NOOP);
        other.start();
        try {
            other.send(event("event-1", "{}"));
            await("published", () -> published.equals(List.of("event-1")));
        } finally {
            other.stop();
        }
        assertNull(registry.find(MicrometerBestEffortEventMetrics.DROPPED).counter());
    }

    private QueuedBestEffortSender started(Duration stopTimeout) {
        QueuedBestEffortSender created = new QueuedBestEffortSender(() -> broker,
            new MicrometerBestEffortEventMetrics(() -> registry), stopTimeout);
        created.start();
        return created;
    }

    private void send(String... eventIds) {
        for (String eventId : eventIds) {
            sender.send(event(eventId, "{}"));
        }
    }

    private static CanonicalOutboxMessage event(String eventId, String payload) {
        return event("Heartbeat", eventId, payload);
    }

    private static CanonicalOutboxMessage event(String type, String eventId, String payload) {
        return new CanonicalOutboxMessage(eventId, eventId, "EVENT", type, "1.0.0", "BEST_EFFORT",
            "test-owner", "PLATFORM", null, "heartbeat", OffsetDateTime.parse("2026-12-25T03:00:00Z"),
            "correlation-" + eventId, null, null, null, payload, 0);
    }

    /** What was counted as dropped, by code. */
    private Map<String, Integer> dropped() {
        Map<String, Integer> counts = new TreeMap<>();
        registry.find(MicrometerBestEffortEventMetrics.DROPPED).tag("type", "Heartbeat").counters()
            .forEach(counter -> counts.put(counter.getId().getTag("code"), (int) counter.count()));
        return counts;
    }

    private int dropped(String type, String code) {
        return (int) registry.get(MicrometerBestEffortEventMetrics.DROPPED).tags("type", type, "code", code).counter()
            .count();
    }

    private double oldestAge() {
        return registry.get(MicrometerBestEffortEventMetrics.OLDEST_AGE).gauge().value();
    }

    private static void await(String what, BooleanSupplier condition) {
        long end = System.nanoTime() + SOON.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, what + ": not within " + SOON);
            try {
                Thread.sleep(2);
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
        }
    }

    /** A transport whose answers the test gives. */
    private static final class Broker implements OutboxTransport {

        private final List<String> taken = new CopyOnWriteArrayList<>();
        private final List<Boolean> interruptedBefore = new CopyOnWriteArrayList<>();
        private final Map<String, CompletableFuture<Void>> answers = new ConcurrentHashMap<>();
        private final Map<String, Runnable> refusals = new ConcurrentHashMap<>();
        private final Map<String, Duration> gone = new ConcurrentHashMap<>();
        private final List<String> tried = new CopyOnWriteArrayList<>();
        private volatile CountDownLatch blocked = new CountDownLatch(0);
        private volatile boolean busy;
        private volatile Runnable afterEach = () -> {
        };

        @Override
        public void publish(CanonicalOutboxMessage message) {
            throw new UnsupportedOperationException("the queue hands events over and does not wait for them");
        }

        @Override
        public CompletionStage<Void> publishAsync(CanonicalOutboxMessage message) {
            interruptedBefore.add(Thread.currentThread().isInterrupted());
            tried.add(message.messageType());
            Duration timeout = gone.get(message.messageType());
            if (timeout != null) {
                LockSupport.parkNanos(timeout.toNanos());
                throw OutboxTransportException.typeUnavailable("KAFKA_SEND_TIMEOUT", "no such topic", null);
            }
            busy = true;
            try {
                blocked.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while the broker did not answer", stopped);
            } finally {
                busy = false;
            }
            refusals.getOrDefault(message.eventId(), () -> { }).run();
            CompletableFuture<Void> answer = answers.computeIfAbsent(message.eventId(), id -> new CompletableFuture<>());
            taken.add(message.eventId());
            afterEach.run();
            return answer;
        }

        List<String> taken() {
            return List.copyOf(taken);
        }

        List<Boolean> interruptedBefore() {
            return List.copyOf(interruptedBefore);
        }

        boolean busy() {
            return busy;
        }

        void blocks() {
            blocked = new CountDownLatch(1);
        }

        void unblocks() {
            blocked.countDown();
        }

        void takesNoneOf(String type, Duration timeout) {
            gone.put(type, timeout);
        }

        long triesOf(String type) {
            return tried.stream().filter(type::equals).count();
        }

        void refuses(String eventId, Runnable refusal) {
            refusals.put(eventId, refusal);
        }

        void afterEach(Runnable action) {
            afterEach = action;
        }

        void answer(String eventId) {
            answers.get(eventId).complete(null);
        }

        void fail(String eventId, RuntimeException failure) {
            answers.get(eventId).completeExceptionally(failure);
        }

        void answerAll() {
            unblocks();
            answers.values().forEach(answer -> answer.complete(null));
        }
    }
}
