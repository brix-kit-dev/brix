/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.kafka.clients.consumer.CommitFailedException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RebalanceInProgressException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.command.CommandDelivery;
import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.EventDeliveryScopes;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.event.EventSubscribers;
import io.runtime.orchestrator.event.EventSubscriptionMetrics;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.event.SubscriptionDelivery.Kind;
import io.runtime.orchestrator.event.SubscriptionDelivery.Outcome;
import io.runtime.orchestrator.event.SubscriptionWindow;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxRelayPolicy;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.tracing.MessageTracing;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.InvocationScope;

/**
 * One subscription's consumer (Kafka design §4.2, §14 K10, K11; waits and connections design §3.2; root
 * BRX-RS-MESSAGE-025, MESSAGE-027, MESSAGE-028): it polls on whatever its handlers do, the position committed is that of
 * the first record that is not done, a failed record holds back the later ones of its key until it is done or parked, a
 * partition starts once the host knows what is parked of it, and whatever stops the loop, it starts again.
 */
class KafkaSubscriptionConsumerTest {

    private static final ConsumedSubscription SUBSCRIPTION =
        new ConsumedSubscription("billing", "invoice-on-order.v1", "OrderPlaced", ConsumedSubscription.EVENT);
    private static final String TOPIC = "brix.event.OrderPlaced";
    private static final String PARKING_TOPIC = "brix.parked.billing.invoice-on-order.v1";
    private static final Duration POLL = Duration.ofMillis(10);

    private final MutableClock clock = new MutableClock();
    private final CanonicalEnvelopeCodec envelopes = new CanonicalEnvelopeCodec(JsonMapper.builder()
        .configureForJackson2()
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build());
    private final EventTopic topic = new EventTopic(TOPIC, 2);
    private final ParkingTopics parkingTopics = new ParkingTopics(clock);
    private final KafkaParkingLot parking = parkingLot();

    {
        parking.watch(SUBSCRIPTION);
    }

    private final RecordingMetrics metrics = new RecordingMetrics();
    private final Subscriber subscriber = new Subscriber();
    private KafkaSubscriptionConsumer consumer;

    @AfterEach
    void stopConsumer() {
        subscriber.releaseAll();
        if (consumer != null) {
            consumer.stop(Duration.ofSeconds(10));
        }
        parking.close();
    }

    @Test
    void aRecordsOffsetIsCommittedOnlyOnceTheSubscriberTookIt() {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 in the handler", handler::entered);

        assertThat(topic.commits()).isEmpty();

        handler.release();
        await("evt-1 committed", () -> topic.committed(0).isPresent());
        assertThat(topic.commits()).containsExactly(Map.of(partition(0), 1L));
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1));
    }

    @Test
    void theConsumerStaysInItsGroupHoweverLongAHandlerTakes() {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 in the handler", handler::entered);

        awaitPolls(5);

        assertThat(metrics.lag).isEqualTo(1);
        handler.release();
        await("evt-1 committed", () -> topic.committed(0).isPresent());
    }

    @Test
    void thePositionsAreCommittedOnceASecondAtMost() {
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 committed", () -> topic.committed(0).equals(Optional.of(1L)));
        topic.append(0, envelope("evt-2"));
        await("evt-2 done", () -> subscriber.received().size() == 2);
        topic.append(1, envelope("evt-3"));

        await("both committed", () -> topic.committed(0).equals(Optional.of(2L)) && topic.committed(1).isPresent());

        List<Long> at = List.copyOf(topic.committedAt);
        assertThat(at).as("the last two may share one").hasSizeBetween(2, 3);
        for (int commit = 1; commit < at.size(); commit++) {
            // The reader counts from when it asks, the topic from when it is asked.
            assertThat(Duration.ofNanos(at.get(commit) - at.get(commit - 1))).isGreaterThan(Duration.ofMillis(500));
        }
    }

    @Test
    void aFailedRecordIsDeliveredAgainOnceItsDelayIsOverAndHoldsBackTheLaterOnesOfItsKeyOnly() {
        subscriber.replies("evt-1", retryAfter(Duration.ofSeconds(30)));
        topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        topic.append(0, "order-2", envelope("evt-3"));
        start();
        await("evt-1 held back and evt-3 done", () -> subscriber.received().size() == 2 && isIdle());

        clock.advance(Duration.ofSeconds(29));
        awaitPolls(3);

        assertThat(subscriber.received())
            .containsExactlyInAnyOrder(new Received("evt-1", 1), new Received("evt-3", 1));
        assertThat(topic.commits()).as("the position is that of the first record that is not done").isEmpty();
        assertThat(metrics.stalled).as("how long the first one has been failing").isEqualTo(Duration.ofSeconds(29));
        assertThat(metrics.lag).as("the two of the first order").isEqualTo(2);

        clock.advance(Duration.ofSeconds(1));
        await("all are committed", () -> topic.committed(0).equals(Optional.of(3L)));

        assertThat(subscriber.received().stream().filter(received -> !received.eventId().equals("evt-3")))
            .containsExactly(new Received("evt-1", 1), new Received("evt-1", 2), new Received("evt-2", 1));
        assertThat(subscriber.parked()).isEmpty();
        await("nothing stalled any more", () -> metrics.stalled.isZero());
    }

    @Test
    void aPartitionHeldBackOnAFailedRecordDoesNotHoldBackTheOthers() {
        subscriber.replies("evt-1", retryAfter(Duration.ofSeconds(30)));
        topic.append(0, envelope("evt-1"));
        topic.append(1, envelope("evt-2"));
        topic.append(1, envelope("evt-3"));
        start();

        await("evt-3 committed", () -> topic.committed(1).equals(Optional.of(2L)));

        await("evt-1 held back", this::isIdle);
        assertThat(topic.committed(0)).isEmpty();
        assertThat(subscriber.received())
            .containsExactlyInAnyOrder(new Received("evt-1", 1), new Received("evt-2", 1), new Received("evt-3", 1));
    }

    @Test
    void aSubscriberThatIsNotThereIsWaitedForWithoutSpendingAnAttempt() {
        // Kafka design §14 K11: the record waits in place, as the relay waits for the broker (D21).
        subscriber.replies("evt-1", waitFor(Duration.ofSeconds(1)), waitFor(Duration.ofSeconds(1)));
        topic.append(0, envelope("evt-1"));
        start();
        await("the first wait", () -> subscriber.received().size() == 1 && isIdle());
        awaitPolls(3);
        assertThat(subscriber.received()).hasSize(1);

        clock.advance(Duration.ofSeconds(1));
        await("the second wait", () -> subscriber.received().size() == 2 && isIdle());
        clock.advance(Duration.ofSeconds(1));
        await("evt-1 committed", () -> topic.committed(0).equals(Optional.of(1L)));

        assertThat(subscriber.received())
            .containsExactly(new Received("evt-1", 1), new Received("evt-1", 1), new Received("evt-1", 1));
        assertThat(subscriber.parked()).isEmpty();
        assertThat(parked()).isEmpty();
    }

    @Test
    void theDeliveryIsToldHowLongTheRecordHasWaitedSoItCanEndTheWait() {
        // Root BRX-RS-RESILIENCE-002 (standard-link plan D91): the wait counts from when the record first failed.
        subscriber.replies("evt-1", waitFor(Duration.ofSeconds(1)), waitFor(Duration.ofSeconds(2)));
        topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        start();
        await("the first wait", () -> subscriber.received().size() == 1 && isIdle());

        clock.advance(Duration.ofSeconds(1));
        await("the second wait", () -> subscriber.received().size() == 2 && isIdle());
        clock.advance(Duration.ofSeconds(2));
        await("both are committed", () -> topic.committed(0).equals(Optional.of(2L)));

        assertThat(subscriber.waited()).containsExactly(SubscriptionDelivery.Waited.NOT_YET,
            new SubscriptionDelivery.Waited(1, Duration.ofSeconds(1)),
            new SubscriptionDelivery.Waited(2, Duration.ofSeconds(3)),
            SubscriptionDelivery.Waited.NOT_YET);
    }

    @Test
    void aFailedAttemptIsNoWaitButItsTimeCounts() {
        subscriber.replies("evt-1", retryAfter(Duration.ofSeconds(10)), waitFor(Duration.ofSeconds(1)));
        topic.append(0, envelope("evt-1"));
        start();
        await("the retry", () -> subscriber.received().size() == 1 && isIdle());

        clock.advance(Duration.ofSeconds(10));
        await("the wait", () -> subscriber.received().size() == 2 && isIdle());
        clock.advance(Duration.ofSeconds(1));
        await("evt-1 is committed", () -> topic.committed(0).equals(Optional.of(1L)));

        assertThat(subscriber.waited()).containsExactly(SubscriptionDelivery.Waited.NOT_YET,
            new SubscriptionDelivery.Waited(0, Duration.ofSeconds(10)),
            new SubscriptionDelivery.Waited(1, Duration.ofSeconds(11)));
    }

    @Test
    void aRecordTheSubscriptionParksIsWrittenToItsParkingTopicAndPassed() {
        subscriber.replies("evt-1", retryAfter(Duration.ofSeconds(30)), park(EventDelivery.HANDLER_FAILED));
        ConsumerRecord<String, String> failing = topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        start();
        await("evt-1 held back", () -> subscriber.received().size() == 1 && isIdle());

        clock.advance(Duration.ofSeconds(30));

        await("evt-2 committed", () -> topic.committed(0).equals(Optional.of(2L)));
        assertThat(subscriber.received())
            .containsExactly(new Received("evt-1", 1), new Received("evt-1", 2), new Received("evt-2", 1));
        assertThat(parked()).singleElement().satisfies(parked -> {
            assertThat(parked.key()).isEqualTo("evt-1");
            assertThat(parked.value()).isEqualTo(failing.value());
            assertThat(header(parked, KafkaParkingLot.CODE)).isEqualTo(EventDelivery.HANDLER_FAILED);
            assertThat(header(parked, KafkaParkingLot.ATTEMPTS)).isEqualTo("2");
            assertThat(header(parked, KafkaParkingLot.SOURCE)).isEqualTo(TOPIC + "-0@0");
            assertThat(header(parked, KafkaParkingLot.EVENT_TYPE)).isEqualTo("OrderPlaced");
        });
        assertThat(parking.find(SUBSCRIPTION, "evt-1")).map(ParkedEvent::attempts).contains(2);
        assertThat(subscriber.parked())
            .containsExactly(new ParkReport("OrderPlaced", "evt-1", EventDelivery.HANDLER_FAILED, 2));
    }

    @Test
    void aRecordThatIsNotAnEventEnvelopeIsParkedAtOnceUnderWhereTheBrokerHeldIt() {
        // Kafka design §14 K15: nothing can deliver it, so no attempt is spent on it.
        topic.append(0, "{\"eventId\":\"evt-1\"}");
        topic.append(0, envelope("evt-2"));
        start();

        await("evt-2 committed", () -> topic.committed(0).equals(Optional.of(2L)));

        String source = TOPIC + "-0@0";
        assertThat(subscriber.received()).containsExactly(new Received("evt-2", 1));
        assertThat(parked()).singleElement().satisfies(parked -> {
            assertThat(parked.key()).isEqualTo(source);
            assertThat(parked.value()).isEqualTo("{\"eventId\":\"evt-1\"}");
            assertThat(header(parked, KafkaParkingLot.CODE)).isEqualTo(SubscriptionDelivery.ENVELOPE_INVALID);
            assertThat(header(parked, KafkaParkingLot.ATTEMPTS)).isEqualTo("1");
            assertThat(header(parked, KafkaParkingLot.EVENT_TYPE)).isNull();
        });
        assertThat(parking.find(SUBSCRIPTION, source)).isPresent();
        assertThat(subscriber.parked())
            .containsExactly(new ParkReport(null, source, SubscriptionDelivery.ENVELOPE_INVALID, 1));
    }

    @Test
    void aRecordItsParkingTopicDoesNotTakeHoldsItsKeyBackAndIsParkedOnALaterPass() {
        subscriber.replies("evt-1", park(EventDelivery.SCHEMA_UNSUPPORTED), park(EventDelivery.SCHEMA_UNSUPPORTED));
        topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        parkingTopics.refuse(true);
        start();
        await("the parking has failed", () -> {
            clock.advance(Duration.ofMillis(1));
            return !consumer.state().failingFor().isZero();
        });

        assertThat(topic.commits()).isEmpty();
        assertThat(parking.find(SUBSCRIPTION, "evt-1")).isEmpty();
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1));

        parkingTopics.refuse(false);
        clock.advance(SubscriptionWindow.PARK_RETRY);

        await("evt-2 committed", () -> topic.committed(0).equals(Optional.of(2L)));
        assertThat(subscriber.received()).as("only the parking is tried again")
            .containsExactly(new Received("evt-1", 1), new Received("evt-2", 1));
        assertThat(parked()).extracting(ConsumerRecord::key).containsExactly("evt-1");
        assertThat(parking.find(SUBSCRIPTION, "evt-1")).isPresent();
        assertThat(subscriber.parked())
            .containsExactly(new ParkReport("OrderPlaced", "evt-1", EventDelivery.SCHEMA_UNSUPPORTED, 1));
    }

    @Test
    void aRecordThatWasParkedAfterThePositionKeptIsNotDeliveredAgain() {
        // The host before this one parked it and was gone before the broker had the position after it.
        ConsumerRecord<String, String> parked = topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        parkingLot().park(SUBSCRIPTION, parked, message("evt-1"), EventDelivery.HANDLER_FAILED, 6);

        start();
        await("both are passed", () -> topic.committed(0).equals(Optional.of(2L)));

        assertThat(subscriber.received()).containsExactly(new Received("evt-2", 1));
        assertThat(parked()).as("nor is it parked again").hasSize(1);
        assertThat(subscriber.parked()).isEmpty();
    }

    @Test
    void aParkingTopicThatCannotBeReadHoldsBackOnlyThePartitionsThatCome() {
        topic.given = List.of(partition(0));
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 committed", () -> topic.committed(0).isPresent());

        parkingTopics.unreadable(PARKING_TOPIC, true);
        topic.given = topic.partitions();
        await("the other partition here", () -> topic.members().get(0).assignment().size() == 2);
        topic.append(1, envelope("evt-2"));
        topic.append(0, envelope("evt-3"));

        await("the partition in hand goes on", () -> topic.committed(0).equals(Optional.of(2L)));
        await("the gauge", () -> metrics.parkingUnread.compareTo(Duration.ofMillis(200)) > 0);
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1), new Received("evt-3", 1));
        assertThat(topic.committed(1)).isEmpty();

        parkingTopics.unreadable(PARKING_TOPIC, false);

        await("evt-2 committed", () -> topic.committed(1).equals(Optional.of(1L)));
        await("the gauge", () -> metrics.parkingUnread.isZero());
    }

    @Test
    void aFullPartitionIsReadNoFurtherUntilItsFirstRecordIsDone() {
        Hold first = subscriber.hold("evt-0");
        IntStream.rangeClosed(0, 100).forEach(number -> topic.append(0, envelope("evt-" + number)));
        start();
        await("all but the first are done", () -> subscriber.received().size() == 101 && consumer.state().unfinished() == 1);

        // The subscriber of this test keeps no inbox: a hundred records are read past the first one that is not done.
        await("the partition is paused", () -> topic.members().get(0).paused().equals(Set.of(partition(0))));
        topic.append(0, envelope("evt-101"));
        topic.append(1, envelope("evt-102"));
        await("the other partition is read on", () -> topic.committed(1).isPresent());
        await("the lag", () -> metrics.lag == 2);
        assertThat(subscriber.received()).doesNotContain(new Received("evt-101", 1));
        assertThat(topic.committed(0)).isEmpty();

        first.release();

        await("evt-101 committed", () -> topic.committed(0).equals(Optional.of(102L)));
    }

    @Test
    void aHostThatStoodStillDoesNothingBeforeTheBrokerHasTakenAPositionFromIt() {
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 committed", () -> topic.committed(0).isPresent());

        topic.refusing = new TimeoutException("the group coordinator did not answer in time");
        // The broker counts from the last heartbeat it got, and gives the partitions away 45 seconds after that.
        clock.advance(KafkaSubscriptionConsumer.SESSION_TIMEOUT.minusSeconds(2));
        topic.append(0, envelope("evt-2"));
        await("the broker refused a position", () -> topic.refused.get() > 0);
        awaitPolls(3);
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1));

        topic.refusing = null;

        await("evt-2 committed", () -> topic.committed(0).equals(Optional.of(2L)));
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1), new Received("evt-2", 1));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void whateverEscapesTheDeliveryTheConsumerStartsAgainFromItsCommittedPosition(Throwable failure) {
        // Kafka design §14 K10: the thread survives, closes its consumer and starts a new one after a pause.
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 committed", () -> topic.committed(0).isPresent());
        subscriber.replies("evt-2", throwing(failure));
        topic.append(0, envelope("evt-2"));

        await("evt-2 committed after the restart", () -> topic.committed(0).equals(Optional.of(2L)));

        assertThat(subscriber.received()).extracting(Received::eventId).containsExactly("evt-1", "evt-2", "evt-2");
        assertThat(topic.members()).hasSize(2);
        assertThat(topic.members().get(0).closed()).isTrue();
        assertThat(topic.members().get(1).closed()).isFalse();
        clock.advance(KafkaSubscriptionConsumer.STEADY);
        await("running again", consumer::running);
    }

    @Test
    void aConsumerWaitingToStartAgainIsNotRunning() {
        // A consumer that fails again on every start, say a broker refusing its credentials, must read as stopped: its
        // gauge and health go down as soon as it closes, not only for the moment between two starts.
        topic.append(0, envelope("evt-1"));
        subscriber.replies("evt-1", throwing(new IllegalStateException("the broker refused the consumer")));
        start();
        await("the first consumer closed", () -> !topic.members().isEmpty() && topic.members().get(0).closed());
        long closed = System.nanoTime();

        await("not running", () -> !consumer.running());

        assertThat(Duration.ofNanos(System.nanoTime() - closed))
            .as("down well before the restart").isLessThan(KafkaSubscriptionConsumer.RESTART_DELAY.dividedBy(2));
        assertThat(metrics.running.getAsBoolean()).as("the gauge reads the same").isFalse();
        await("the host's health says why", () -> consumer.failure() != null);
        assertThat(consumer.failure()).hasMessage("the broker refused the consumer");
        await("nothing waits on this host any more", () -> metrics.window == 0);
        assertThat(topic.members()).hasSize(1);
        await("evt-1 committed after the restart", () -> topic.committed(0).isPresent());
        clock.advance(KafkaSubscriptionConsumer.STEADY);
        await("running again", consumer::running);
        assertThat(consumer.failure()).isNull();
    }

    @Test
    void aConsumerThatFailsAgainAfterEveryStartDoesNotLookWellInBetween() {
        // Standard-link plan §11.1, item 1 of the 22: one that may no longer read its topic joins its group each time and
        // fails seconds later. Its alert wants five minutes without a sample in which it runs.
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 committed", () -> topic.committed(0).isPresent());
        topic.unreadable = new TopicAuthorizationException(Set.of(TOPIC));
        await("the first failure", () -> consumer.failure() != null);

        await("two more starts", () -> {
            assertThat(consumer.running()).isFalse();
            assertThat(consumer.failure()).isInstanceOf(TopicAuthorizationException.class);
            return topic.members().size() == 3;
        });

        topic.unreadable = null;
        topic.append(0, envelope("evt-2"));
        await("evt-2 committed", () -> topic.committed(0).equals(Optional.of(2L)));
        assertThat(consumer.running()).as("it may fail again").isFalse();
        clock.advance(KafkaSubscriptionConsumer.STEADY);
        await("running again", consumer::running);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aConsumerThatKeepsFailingTellsNothingOldAndWhereEachKindOfFailureComesFrom(CapturedOutput log) {
        subscriber.replies("evt-1", retryAfter(Duration.ofMinutes(5)), retryAfter(Duration.ofMinutes(5)),
            retryAfter(Duration.ofMinutes(5)));
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 has failed", () -> subscriber.received().size() == 1 && isIdle());
        clock.advance(Duration.ofSeconds(29));
        await("it counts", () -> metrics.stalled.equals(Duration.ofSeconds(29)) && metrics.lag == 1);

        topic.unreadable = new TopicAuthorizationException(Set.of(TOPIC));

        await("no event is failing on this host any more", () -> metrics.stalled.isZero());
        assertThat(metrics.lag).as("it may read again in seconds").isEqualTo(1);

        topic.unreadable = new IllegalStateException("a mistake and no refusal");

        await("what waits is another host's to say, or nobody's", () -> metrics.lag == 0);
        assertThat(log.getOut()).as("with its stack")
            .contains("java.lang.IllegalStateException: a mistake and no refusal" + System.lineSeparator() + "\tat ");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatFailsBecauseTheHostStopsIsNoFailureOfTheSubscription(CapturedOutput log) throws InterruptedException {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch givenUp = new CountDownLatch(1);
        consumer = new KafkaSubscriptionConsumer(SUBSCRIPTION, subscriber.delivery(), () -> {
            asked.countDown();
            await("the broker has not answered in time", () -> givenUp.getCount() == 0);
            throw new IllegalStateException("the broker does not answer");
        }, parking, envelopes, TOPIC, POLL, clock);
        consumer.start();
        assertThat(asked.await(10, TimeUnit.SECONDS)).isTrue();

        consumer.beginStop();
        givenUp.countDown();
        consumer.stop(Duration.ofSeconds(10));

        assertThat(log.getOut())
            .contains("event=event.consumer_cut_short subscription=" + SUBSCRIPTION.name())
            .doesNotContain("event=event.consumer_failed");
    }

    @Test
    void aConsumerStartsAgainAsOftenAsItFailsAlsoWhenTheCausesAreALoop() {
        // Point 2b of the 22: what fails again is compared with what failed before.
        IllegalStateException failure = new IllegalStateException("causes in a loop, which have no end to look for");
        failure.initCause(new IllegalArgumentException("each the other's cause", failure));
        subscriber.replies("evt-1", throwing(failure), throwing(failure));
        topic.append(0, envelope("evt-1"));
        start();

        await("evt-1 committed after two restarts", () -> topic.committed(0).isPresent());

        assertThat(subscriber.received()).extracting(Received::eventId).containsExactly("evt-1", "evt-1", "evt-1");
    }

    static Stream<Throwable> failures() {
        return Stream.of(new IllegalStateException("the subscriber's unit of work could not begin"),
            new AssertionError("an Error, which the delivery does not turn into a failed attempt"));
    }

    @ParameterizedTest
    @MethodSource("refusals")
    void anOffsetTheBrokerDidNotCommitIsCommittedOnTheNextPassWithoutDeliveringTheRecordAgain(RuntimeException refusal) {
        topic.refusing = refusal;
        topic.append(0, envelope("evt-1"));
        start();
        await("the broker refused the position", () -> topic.refused.get() > 0);
        topic.refusing = null;

        await("evt-1 committed", () -> topic.committed(0).isPresent());

        assertThat(topic.commits()).containsExactly(Map.of(partition(0), 1L));
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1));
        assertThat(topic.members()).as("the reader has gone on").hasSize(1);
    }

    static Stream<RuntimeException> refusals() {
        return Stream.of(new TimeoutException("the group coordinator did not answer in time"),
            new RebalanceInProgressException("partitions are changing hands"),
            new CommitFailedException("the member is no longer part of the group"));
    }

    @Test
    void aPartitionThatMovesGoesWithThePositionReachedAndIsReadFromThereWhenItComesBack() {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        topic.append(1, envelope("evt-3"));
        start();
        await("evt-1 in the handler", handler::entered);

        topic.given = List.of(partition(1));
        await("the partition going", KafkaSubscriptionConsumerTest::isHandingOver);
        handler.release();
        await("the partition gone", () -> topic.members().get(0).assignment().equals(Set.of(partition(1))));

        assertThat(topic.committed(0)).as("what was in the handler ended before the partition went").contains(1L);
        await("evt-3 committed", () -> topic.committed(1).equals(Optional.of(1L)));
        assertThat(subscriber.received())
            .containsExactlyInAnyOrder(new Received("evt-1", 1), new Received("evt-3", 1));
        topic.given = topic.partitions();
        await("evt-2 committed", () -> topic.committed(0).equals(Optional.of(2L)));
        assertThat(subscriber.received()).hasSize(3).endsWith(new Received("evt-2", 1));
    }

    @Test
    void whatWasDoneOfAPartitionThatGoesIsReadAgainWhenTheBrokerDidNotTakeItsPosition() {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 in the handler", handler::entered);

        topic.refusing = new CommitFailedException("the member is no longer part of the group");
        topic.moves = false;
        topic.given = List.of(partition(1));
        await("the partition going", () -> topic.moves);
        handler.release();
        await("the broker refused the position", () -> topic.refused.get() > 0);
        topic.refusing = null;
        topic.given = topic.partitions();

        await("evt-1 committed", () -> topic.committed(0).equals(Optional.of(1L)));
        assertThat(subscriber.received()).as("its inbox recognises it")
            .containsExactly(new Received("evt-1", 1), new Received("evt-1", 1));
        assertThat(topic.members()).as("the reader has gone on").hasSize(1);
    }

    @Test
    void whatComesOfARecordWhosePartitionIsLostDoesNotCount() {
        subscriber.replies("evt-1", () -> {
            await("the partition lost", () -> topic.lost && topic.moves);
            awaitPolls(1);
            return new Outcome(Kind.PARK, EventDelivery.HANDLER_FAILED, Duration.ZERO);
        });
        topic.append(0, envelope("evt-1"));
        topic.append(1, envelope("evt-2"));
        start();
        await("evt-1 in the handler", () -> subscriber.received().contains(new Received("evt-1", 1)));

        topic.moves = false;
        topic.lost = true;
        topic.given = List.of(partition(1));
        await("evt-2 committed", () -> topic.committed(1).equals(Optional.of(1L)));

        await("evt-1 out of its handler", () -> consumer.state().handling() == 0);
        assertThat(topic.committed(0)).isEmpty();
        assertThat(parked()).isEmpty();
        topic.given = topic.partitions();
        await("evt-1 committed", () -> topic.committed(0).equals(Optional.of(1L)));
        assertThat(subscriber.received()).containsExactlyInAnyOrder(new Received("evt-1", 1), new Received("evt-2", 1),
            new Received("evt-1", 1));
    }

    @Test
    void aSubscriptionThatPausesSaysSoStaysInItsGroupAndGoesOnByItself() {
        // Waits and connections design §3.2, D394: ten messages of ten keys are not done, one after another.
        for (int number = 1; number <= 10; number++) {
            subscriber.replies("evt-" + number, retryAfter(Duration.ofHours(1)));
            topic.append(0, "order-" + number, envelope("evt-" + number));
        }
        start();
        await("the gauge", () -> metrics.paused);
        topic.append(1, envelope("evt-11"));

        awaitPolls(5);
        assertThat(subscriber.received()).hasSize(10);
        assertThat(topic.members()).singleElement().satisfies(member -> assertThat(member.closed()).isFalse());

        clock.advance(Duration.ofSeconds(5));
        await("evt-11 committed", () -> topic.committed(1).equals(Optional.of(1L)));
        await("the gauge", () -> !metrics.paused);
    }

    @Test
    void aSubscriptionWhoseHandlerDoesNotComeBackLeavesItsGroupUntilItsThreadsAreBack() {
        // Waits and connections design §3.2: one after the other, each thread given up five seconds after its deadline.
        List<Hold> handlers = Stream.of("evt-1", "evt-2", "evt-3", "evt-4").map(subscriber::holdPastItsDeadline).toList();
        topic.unreadable = new TopicAuthorizationException(Set.of(TOPIC));
        start();
        await("a failure shortly before", () -> consumer.failure() != null);
        topic.unreadable = null;
        Stream.of("evt-1", "evt-2", "evt-3", "evt-4").forEach(id -> topic.append(0, "order-1", envelope(id)));

        await("this host out of the group", consumer::away);
        await("the gauge", () -> metrics.lag == 0);
        topic.append(0, envelope("evt-5"));

        assertThat(consumer.running()).isFalse();
        await("the plugin is broken, not the host", () -> consumer.failure() == null);
        assertThat(topic.members()).allSatisfy(member -> assertThat(member.closed()).isTrue());
        assertThat(topic.committed(0)).as("the next one is another host's").contains(4L);
        assertThat(parked()).extracting(ConsumerRecord::key)
            .containsExactlyInAnyOrder("evt-1", "evt-2", "evt-3", "evt-4");
        assertThat(parked()).allSatisfy(parked ->
            assertThat(header(parked, KafkaParkingLot.CODE)).isEqualTo(EventDelivery.HANDLER_STUCK));
        await("the gauge", () -> metrics.timesStuck == 4);

        handlers.forEach(Hold::release);
        clock.advance(Duration.ofHours(1));
        await("evt-5 committed", () -> topic.committed(0).equals(Optional.of(5L)));
        assertThat(consumer.running()).isTrue();
        assertThat(consumer.away()).isFalse();
        await("the gauge", () -> metrics.timesStuck == 0);
    }

    @Test
    void theHandlingAgeIsHowLongTheRecordInTheHandlerHasBeenThere() {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 in the handler", handler::entered);
        assertThat(consumer.handlingFor()).isZero();

        clock.advance(Duration.ofSeconds(42));

        assertThat(consumer.handlingFor()).isEqualTo(Duration.ofSeconds(42));
        assertThat(metrics.handlingFor.get()).as("the gauge reads the same").isEqualTo(Duration.ofSeconds(42));
        handler.release();
        await("evt-1 committed", () -> topic.committed(0).isPresent());
        assertThat(consumer.handlingFor()).isZero();
    }

    @Test
    void anIdleConsumerStopsWithinItsTimeoutAndNoLongerRuns() {
        start();
        await("the consumer running", consumer::running);
        assertThat(metrics.running.getAsBoolean()).isTrue();

        long started = System.nanoTime();
        consumer.stop(Duration.ofSeconds(5));

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        assertThat(consumer.running()).isFalse();
        assertThat(metrics.running.getAsBoolean()).isFalse();
        assertThat(topic.members()).singleElement().satisfies(member -> assertThat(member.closed()).isTrue());
    }

    @Test
    void stopLetsTheRecordInHandFinishCommitsItAndFetchesNoMore() throws InterruptedException {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, "order-1", envelope("evt-1"));
        topic.append(0, "order-1", envelope("evt-2"));
        start();
        await("evt-1 in the handler", handler::entered);

        Thread stopping = new Thread(() -> consumer.stop(Duration.ofSeconds(10)), "stopping");
        stopping.start();
        await("stop waiting for the record in hand", () -> stopping.getState() == Thread.State.TIMED_WAITING);
        handler.release();
        stopping.join(TimeUnit.SECONDS.toMillis(15));

        assertThat(stopping.isAlive()).isFalse();
        assertThat(topic.committed(0)).contains(1L);
        assertThat(subscriber.received()).containsExactly(new Received("evt-1", 1));
        assertThat(consumer.running()).isFalse();
    }

    @Test
    void stopGivesUpAfterItsTimeoutWhenTheHandlerDoesNotReturn() {
        Hold handler = subscriber.hold("evt-1");
        topic.append(0, envelope("evt-1"));
        start();
        await("evt-1 in the handler", handler::entered);

        long started = System.nanoTime();
        consumer.stop(Duration.ofMillis(200));

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofMillis(200), Duration.ofSeconds(5));
        assertThat(consumer.running()).as("the consumer still waits for the handler").isTrue();
        handler.release();
        await("the consumer stopped", () -> !consumer.running());
        assertThat(topic.committed(0)).contains(1L);
    }

    private void start() {
        consumer = new KafkaSubscriptionConsumer(SUBSCRIPTION, subscriber.delivery(), topic::join, parking, envelopes,
            TOPIC, POLL, clock);
        consumer.start();
    }

    /** Another host's parking lot, or this one's before it is watched. */
    private KafkaParkingLot parkingLot() {
        return new KafkaParkingLot(parkingTopics.template(), new KafkaEventTopics(""), parkingTopics::reader,
            parkingTopics::ends, envelopes,
            new KafkaEventSettings(2, (short) 1, (short) 1, Duration.ofDays(7), 10, POLL, Duration.ofSeconds(5),
                Duration.ofSeconds(1), Duration.ofMillis(100)),
            clock);
    }

    /** What the broker holds in the subscription's parking topic. */
    private List<ConsumerRecord<String, String>> parked() {
        return parkingTopics.records(PARKING_TOPIC);
    }

    /** Whether nothing is in a handler, though something is not done. */
    private boolean isIdle() {
        return consumer.state().handling() == 0 && consumer.state().unfinished() > 0;
    }

    /** Whether the consumer waits for what is in a handler before a partition goes; nothing more of it starts then. */
    private static boolean isHandingOver() {
        return Thread.getAllStackTraces().entrySet().stream()
            .filter(each -> each.getKey().getName().equals("brix-event-" + SUBSCRIPTION.name()))
            .filter(each -> Stream.of(each.getValue()).anyMatch(frame -> frame.getMethodName().equals("handOver")))
            .anyMatch(each -> each.getKey().getState() == Thread.State.TIMED_WAITING);
    }

    /** Waits until the consumer has polled this many more times, so it has passed its loop at least once since. */
    private void awaitPolls(int count) {
        long target = topic.polls.get() + count;
        await(count + " more polls", () -> topic.polls.get() >= target);
    }

    private String envelope(String eventId) {
        return envelopes.write(message(eventId));
    }

    private static CanonicalOutboxMessage message(String eventId) {
        return new CanonicalOutboxMessage("msg-" + eventId, eventId, "EVENT", "OrderPlaced", "1.0.0",
            "STANDARD", "orders", "PLATFORM", null, "order-1", OffsetDateTime.parse("2026-10-30T08:59:00Z"),
            "corr-" + eventId, null, null, null, "{\"orderId\":1}", 1);
    }

    private static TopicPartition partition(int partition) {
        return new TopicPartition(TOPIC, partition);
    }

    private static String header(ConsumerRecord<String, String> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static Reply retryAfter(Duration delay) {
        return () -> new Outcome(Kind.RETRY, EventDelivery.HANDLER_FAILED, delay);
    }

    private static Reply waitFor(Duration delay) {
        return () -> new Outcome(Kind.WAIT, SubscriptionDelivery.OWNER_UNAVAILABLE, delay);
    }

    private static Reply park(String errorCode) {
        return () -> new Outcome(Kind.PARK, errorCode, Duration.ZERO);
    }

    private static Reply throwing(Throwable failure) {
        return () -> {
            throw failure;
        };
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting for " + what);
            }
            sleep(Duration.ofMillis(5));
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** A delivery as the subscriber received it. */
    private record Received(String eventId, int attempt) {
    }

    /** A record the consumer reported parked. */
    private record ParkReport(String eventType, String eventId, String errorCode, int attempts) {
    }

    /** What the subscriber does with one delivery. */
    @FunctionalInterface
    private interface Reply {

        Outcome outcome() throws Throwable;
    }

    /** A delivery kept in the handler until it is released. */
    private static final class Hold {

        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        Reply reply() {
            return () -> {
                entered.countDown();
                released.await(30, TimeUnit.SECONDS);
                return Outcome.DELIVERED;
            };
        }

        /** The handler ignores that its time is up, so that the runtime gives its thread up. */
        Reply replyPastItsDeadline() {
            RuntimeInvocation call = new RuntimeInvocation(CallerIdentity.service(SUBSCRIPTION.pluginId()),
                RuntimeInvocation.Kind.EVENT, Set.of(), InvocationScope.platform(), AccessDecision.none(), Optional.empty(),
                Instant.now(), () -> false, 0);
            return () -> RuntimeInvocations.watched(call, SUBSCRIPTION.handlerId(), Duration.ofMillis(100),
                IllegalStateException::new, () -> {
                    while (released.getCount() > 0) {
                        sleep(Duration.ofMillis(20));
                        Thread.interrupted();
                    }
                    return Outcome.DELIVERED;
                });
        }

        boolean entered() {
            return entered.getCount() == 0;
        }

        void release() {
            released.countDown();
        }
    }

    /** The subscriber behind the delivery: it takes every record, unless replies are queued for its event id. */
    private final class Subscriber {

        private final Map<String, Queue<Reply>> replies = new ConcurrentHashMap<>();
        private final List<Received> received = new CopyOnWriteArrayList<>();
        private final List<SubscriptionDelivery.Waited> waited = new CopyOnWriteArrayList<>();
        private final List<ParkReport> parked = new CopyOnWriteArrayList<>();
        private final List<Hold> holds = new CopyOnWriteArrayList<>();

        void replies(String eventId, Reply... next) {
            replies.computeIfAbsent(eventId, id -> new ConcurrentLinkedQueue<>()).addAll(List.of(next));
        }

        Hold hold(String eventId) {
            Hold hold = new Hold();
            holds.add(hold);
            replies(eventId, hold.reply());
            return hold;
        }

        Hold holdPastItsDeadline(String eventId) {
            Hold hold = new Hold();
            holds.add(hold);
            replies(eventId, hold.replyPastItsDeadline());
            return hold;
        }

        void releaseAll() {
            holds.forEach(Hold::release);
        }

        List<Received> received() {
            return List.copyOf(received);
        }

        List<SubscriptionDelivery.Waited> waited() {
            return List.copyOf(waited);
        }

        List<ParkReport> parked() {
            return List.copyOf(parked);
        }

        SubscriptionDelivery delivery() {
            EventDelivery core = new EventDelivery(mock(EventSubscribers.class), mock(OwnerPersistenceProvider.class),
                mock(EventInboxStore.class), clock, Duration.ofSeconds(15), mock(EventDeliveryScopes.class),
                MessageTracing.NOOP, mock(CommandDelivery.class));
            SubscriptionDelivery delivery = spy(new SubscriptionDelivery(SUBSCRIPTION, core, new OutboxRelayPolicy(1, 6,
                Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ZERO, Duration.ofMinutes(5), Duration.ofHours(24)),
                metrics));
            doAnswer(invocation -> {
                waited.add(invocation.getArgument(2));
                return receive(invocation.getArgument(0), invocation.getArgument(1));
            }).when(delivery).receive(any(), anyInt(), any());
            doAnswer(invocation -> {
                parked.add(new ParkReport(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    invocation.getArgument(3)));
                return null;
            }).when(delivery).parked(any(), any(), any(), anyInt());
            return delivery;
        }

        private Outcome receive(CanonicalOutboxMessage message, int attempt) throws Throwable {
            received.add(new Received(message.eventId(), attempt));
            Queue<Reply> queued = replies.get(message.eventId());
            Reply reply = queued == null ? null : queued.poll();
            return reply == null ? Outcome.DELIVERED : reply.outcome();
        }
    }

    /** The subscription's metrics as the consumer last reported them, and the gauges it registered. */
    private static final class RecordingMetrics implements EventSubscriptionMetrics {

        private volatile long lag = -1;
        private volatile int window = -1;
        private volatile Duration stalled = Duration.ZERO;
        private volatile Duration parkingUnread = Duration.ZERO;
        private volatile int timesStuck;
        private volatile boolean paused;
        private volatile Supplier<Duration> handlingFor;
        private volatile BooleanSupplier running;

        @Override
        public void recordLag(long records) {
            lag = records;
        }

        @Override
        public void recordWindow(int handling, int unfinished) {
            window = unfinished;
        }

        @Override
        public void recordStalled(Duration age) {
            stalled = age;
        }

        @Override
        public void recordParkingUnread(Duration age) {
            parkingUnread = age;
        }

        @Override
        public void recordTimesStuck(int times) {
            timesStuck = times;
        }

        @Override
        public void recordPaused(boolean pauses) {
            paused = pauses;
        }

        @Override
        public void watch(Supplier<Duration> handlingFor, BooleanSupplier running) {
            this.handlingFor = handlingFor;
            this.running = running;
        }
    }

    /**
     * The event topic as the broker holds it for the subscription's group: each partition keeps its records, so a
     * consumer that seeks back fetches a record again, and a new member of the group starts at the committed offsets.
     */
    private static final class EventTopic {

        private final String name;
        private final List<List<ConsumerRecord<String, String>>> partitions = new ArrayList<>();
        private final Map<TopicPartition, Long> committed = new ConcurrentHashMap<>();
        private final List<Map<TopicPartition, Long>> commits = new CopyOnWriteArrayList<>();
        private final List<Long> committedAt = new CopyOnWriteArrayList<>();
        private final List<GroupMember> members = new CopyOnWriteArrayList<>();
        private final AtomicLong polls = new AtomicLong();
        /** Why the broker takes no positions, or {@code null} while it does, and how many it did not take. */
        private volatile RuntimeException refusing;
        private final AtomicLong refused = new AtomicLong();
        /** Why the broker gives no records to a member that has its partitions, or {@code null} while it does. */
        private volatile RuntimeException unreadable;
        /** The partitions the group gives its member, and whether some have begun to move. */
        private volatile List<TopicPartition> given;
        private volatile boolean moves;
        /** Whether the partitions that go are another member's already. */
        private volatile boolean lost;

        EventTopic(String name, int partitionCount) {
            this.name = name;
            for (int partition = 0; partition < partitionCount; partition++) {
                partitions.add(new CopyOnWriteArrayList<>());
            }
            given = partitions();
        }

        /** Appends a record that is the only one of its key. */
        synchronized ConsumerRecord<String, String> append(int partition, String value) {
            return append(partition, "key-" + partition + "-" + partitions.get(partition).size(), value);
        }

        synchronized ConsumerRecord<String, String> append(int partition, String key, String value) {
            List<ConsumerRecord<String, String>> records = partitions.get(partition);
            ConsumerRecord<String, String> record = new ConsumerRecord<>(name, partition, records.size(), key, value);
            records.add(record);
            return record;
        }

        Consumer<String, String> join() {
            GroupMember member = new GroupMember(this);
            members.add(member);
            return member;
        }

        List<TopicPartition> partitions() {
            List<TopicPartition> all = new ArrayList<>();
            for (int partition = 0; partition < partitions.size(); partition++) {
                all.add(new TopicPartition(name, partition));
            }
            return all;
        }

        List<ConsumerRecord<String, String>> records(TopicPartition partition) {
            return List.copyOf(partitions.get(partition.partition()));
        }

        Optional<Long> committed(int partition) {
            return Optional.ofNullable(committed.get(new TopicPartition(name, partition)));
        }

        List<Map<TopicPartition, Long>> commits() {
            return List.copyOf(commits);
        }

        List<GroupMember> members() {
            return List.copyOf(members);
        }
    }

    /**
     * A member of the subscription's group: it is given its partitions at the group's committed offsets, fetches what
     * they hold from their positions, and with nothing to fetch waits out its poll timeout, as a real one does.
     */
    private static final class GroupMember extends MockConsumer<String, String> {

        private final EventTopic topic;

        GroupMember(EventTopic topic) {
            super("earliest");
            this.topic = topic;
            Map<TopicPartition, Long> beginnings = new HashMap<>();
            topic.partitions().forEach(partition -> beginnings.put(partition, 0L));
            updateBeginningOffsets(beginnings);
        }

        @Override
        public void subscribe(Collection<String> topics, ConsumerRebalanceListener listener) {
            super.subscribe(topics, new ConsumerRebalanceListener() {
                @Override
                public void onPartitionsRevoked(Collection<TopicPartition> partitions) {
                    if (topic.lost) {
                        listener.onPartitionsLost(partitions);
                    } else {
                        listener.onPartitionsRevoked(partitions);
                    }
                }

                @Override
                public void onPartitionsAssigned(Collection<TopicPartition> partitions) {
                    listener.onPartitionsAssigned(partitions);
                }
            });
        }

        @Override
        public ConsumerRecords<String, String> poll(Duration timeout) {
            topic.polls.incrementAndGet();
            Map<TopicPartition, List<ConsumerRecord<String, String>>> fetched = new HashMap<>();
            synchronized (this) {
                Set<TopicPartition> had = Set.copyOf(assignment());
                RuntimeException unreadable = topic.unreadable;
                if (unreadable != null && !had.isEmpty()) {
                    throw unreadable;
                }
                List<TopicPartition> given = topic.given;
                if (!had.equals(Set.copyOf(given)) && subscription().contains(topic.name)) {
                    topic.moves = true;
                    rebalance(given);
                    given.stream().filter(partition -> !had.contains(partition)).forEach(partition ->
                        topic.committed(partition.partition()).ifPresent(offset -> seek(partition, offset)));
                }
                Map<TopicPartition, Long> ends = new HashMap<>();
                for (TopicPartition partition : assignment()) {
                    List<ConsumerRecord<String, String>> records = topic.records(partition);
                    ends.put(partition, (long) records.size());
                    if (paused().contains(partition)) {
                        continue;
                    }
                    long position = position(partition);
                    List<ConsumerRecord<String, String>> next = records.stream()
                        .filter(record -> record.offset() >= position)
                        .toList();
                    if (!next.isEmpty()) {
                        fetched.put(partition, next);
                        seek(partition, next.get(next.size() - 1).offset() + 1);
                    }
                }
                updateEndOffsets(ends);
            }
            if (fetched.isEmpty()) {
                sleep(timeout);
            }
            return new ConsumerRecords<>(fetched, Map.of());
        }

        @Override
        public void commitSync(Map<TopicPartition, OffsetAndMetadata> offsets, Duration timeout) {
            RuntimeException refusing = topic.refusing;
            if (refusing != null) {
                topic.refused.incrementAndGet();
                throw refusing;
            }
            super.commitSync(offsets, timeout);
            Map<TopicPartition, Long> committed = new HashMap<>();
            offsets.forEach((partition, offset) -> committed.put(partition, offset.offset()));
            // In this order: a test waits for committed and then reads commits.
            topic.commits.add(Map.copyOf(committed));
            topic.committedAt.add(System.nanoTime());
            topic.committed.putAll(committed);
        }
    }

    /** A clock that moves only when the test moves it. */
    private static final class MutableClock extends Clock {

        private volatile Instant now = Instant.parse("2026-10-30T09:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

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
}
