/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.event.ConsumedSubscription;
import io.runtime.orchestrator.event.EventDelivery;
import io.runtime.orchestrator.event.ParkedEvent;
import io.runtime.orchestrator.event.SubscriptionDelivery;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;

/**
 * The subscriptions' parking topics (Kafka design D20; root BRX-RS-MESSAGE-028): a record is parked as it was received,
 * keyed by its event id, with why, after how many attempts, when and from where; every host reads the parking topics
 * back and lists the same, and releasing writes a tombstone.
 */
class KafkaParkingLotTest {

    private static final ConsumedSubscription INVOICES =
        new ConsumedSubscription("billing", "invoice-on-order.v1", "OrderPlaced", ConsumedSubscription.EVENT);
    private static final ConsumedSubscription RECEIPTS =
        new ConsumedSubscription("mailing", "receipt-on-order.v1", "OrderPlaced", ConsumedSubscription.EVENT);
    private static final String INVOICES_PARKED = "brix.parked.billing.invoice-on-order.v1";
    private static final String RECEIPTS_PARKED = "brix.parked.mailing.receipt-on-order.v1";
    private static final String EVENTS = "brix.event.OrderPlaced";
    private static final KafkaEventSettings SETTINGS = new KafkaEventSettings(3, (short) 1, (short) 1,
        Duration.ofDays(7), 10, Duration.ofMillis(10), Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofMillis(100));

    private final MutableClock clock = new MutableClock();
    private final CanonicalEnvelopeCodec envelopes = new CanonicalEnvelopeCodec(JsonMapper.builder()
        .configureForJackson2()
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build());
    private final ParkingTopics kafka = new ParkingTopics(clock);
    private Function<String, CompletionStage<Map<TopicPartition, Long>>> ends = kafka::ends;
    private final AtomicLong offsets = new AtomicLong(40);
    private final List<KafkaParkingLot> lots = new ArrayList<>();

    @AfterEach
    void closeLots() {
        lots.forEach(KafkaParkingLot::close);
    }

    @Test
    void parkingWritesTheRecordAsReceivedKeyedByItsEventIdWithWhyWhenAndWhereItWas() {
        KafkaParkingLot lot = host();
        CanonicalOutboxMessage message = message("evt-7");
        ConsumerRecord<String, String> received = new ConsumerRecord<>(EVENTS, 2, 41, "order-7", envelopes.write(message));

        String parkedAs = lot.park(INVOICES, received, message, EventDelivery.HANDLER_FAILED, 6);

        assertThat(parkedAs).isEqualTo("evt-7");
        assertThat(kafka.records(INVOICES_PARKED)).singleElement().satisfies(parked -> {
            assertThat(parked.key()).isEqualTo("evt-7");
            assertThat(parked.value()).isEqualTo(received.value());
            assertThat(header(parked, KafkaParkingLot.CODE)).isEqualTo(EventDelivery.HANDLER_FAILED);
            assertThat(header(parked, KafkaParkingLot.ATTEMPTS)).isEqualTo("6");
            assertThat(OffsetDateTime.parse(header(parked, KafkaParkingLot.PARKED_AT))).isEqualTo(now());
            assertThat(header(parked, KafkaParkingLot.SOURCE)).isEqualTo(EVENTS + "-2@41");
            assertThat(header(parked, KafkaParkingLot.EVENT_TYPE)).isEqualTo("OrderPlaced");
        });
        ParkedEvent expected = new ParkedEvent(INVOICES.name(), "evt-7", "OrderPlaced", EventDelivery.HANDLER_FAILED, 6,
            now(), EVENTS + "-2@41", "orders", null);
        assertThat(lot.find(INVOICES, "evt-7")).contains(expected);
        assertThat(lot.list(10)).isEqualTo(Map.of(INVOICES.name(), List.of(expected), RECEIPTS.name(), List.of()));
        assertThat(lot.message(INVOICES, "evt-7")).as("the event as it was received, to deliver it again")
            .contains(message);
        assertThat(lot.find(RECEIPTS, "evt-7")).as("each subscription has its own parking topic").isEmpty();
    }

    @Test
    void aRecordThatIsNotAnEventEnvelopeIsParkedUnderWhereTheBrokerHeldIt() {
        KafkaParkingLot lot = host();
        ConsumerRecord<String, String> received = new ConsumerRecord<>(EVENTS, 0, 3, "order-3", "not an envelope");

        String parkedAs = lot.park(INVOICES, received, null, SubscriptionDelivery.ENVELOPE_INVALID, 1);

        assertThat(parkedAs).isEqualTo(EVENTS + "-0@3");
        assertThat(kafka.records(INVOICES_PARKED)).singleElement().satisfies(parked -> {
            assertThat(parked.key()).isEqualTo(EVENTS + "-0@3");
            assertThat(parked.value()).isEqualTo("not an envelope");
            assertThat(header(parked, KafkaParkingLot.CODE)).isEqualTo(SubscriptionDelivery.ENVELOPE_INVALID);
            assertThat(header(parked, KafkaParkingLot.EVENT_TYPE)).isNull();
        });
        assertThat(lot.find(INVOICES, EVENTS + "-0@3")).contains(new ParkedEvent(INVOICES.name(), EVENTS + "-0@3", null,
            SubscriptionDelivery.ENVELOPE_INVALID, 1, now(), EVENTS + "-0@3", null, null));
        assertThat(lot.list(10).get(INVOICES.name())).extracting(ParkedEvent::eventId).containsExactly(EVENTS + "-0@3");
        assertThat(lot.message(INVOICES, EVENTS + "-0@3")).as("there is no event to deliver again").isEmpty();
    }

    @Test
    void aRecordWithoutAValueIsParkedWithAnEmptyOneSoNoHostTakesItForARelease() {
        // A null value on the compacted parking topic is a tombstone: written as is, every other host, and this one
        // after a restart, would read the record as released while its offset is already committed.
        KafkaParkingLot parkedHere = host();
        ConsumerRecord<String, String> received = received(null);
        String parkedAs = parkedHere.park(INVOICES, received, null, SubscriptionDelivery.ENVELOPE_INVALID, 1);
        KafkaParkingLot anotherHost = lot();

        anotherHost.watch(INVOICES);

        assertThat(kafka.records(INVOICES_PARKED)).singleElement()
            .satisfies(parked -> assertThat(parked.value()).isEmpty());
        await("the parked record read back", () -> anotherHost.find(INVOICES, parkedAs).isPresent());
        assertThat(anotherHost.list(10).get(INVOICES.name())).isEqualTo(parkedHere.list(10).get(INVOICES.name()));
        assertThat(anotherHost.message(INVOICES, parkedAs)).as("there is no event to deliver again").isEmpty();
    }

    @Test
    void everyHostReadsTheParkingTopicsBackAndListsTheSameParkedEvents() {
        KafkaParkingLot parkedHere = host();
        CanonicalOutboxMessage first = message("evt-1");
        parkedHere.park(INVOICES, received(envelopes.write(first)), first, EventDelivery.HANDLER_FAILED, 6);
        clock.advance(Duration.ofMinutes(1));
        ConsumerRecord<String, String> notAnEnvelope = received("not an envelope");
        String notAnEnvelopeId = parkedHere.park(INVOICES, notAnEnvelope, null, SubscriptionDelivery.ENVELOPE_INVALID, 1);
        clock.advance(Duration.ofMinutes(1));
        CanonicalOutboxMessage second = message("evt-2");
        parkedHere.park(RECEIPTS, received(envelopes.write(second)), second, EventDelivery.SCHEMA_UNSUPPORTED, 1);
        KafkaParkingLot anotherHost = lot();

        anotherHost.watch(INVOICES);
        anotherHost.watch(RECEIPTS);

        await("the parked events read back", () -> anotherHost.list(10).equals(parkedHere.list(10)));
        assertThat(anotherHost.list(10).get(INVOICES.name())).extracting(ParkedEvent::eventId)
            .containsExactly("evt-1", notAnEnvelopeId);
        assertThat(anotherHost.find(INVOICES, notAnEnvelopeId)).hasValueSatisfying(parked -> {
            assertThat(parked.eventType()).isNull();
            assertThat(parked.errorCode()).isEqualTo(SubscriptionDelivery.ENVELOPE_INVALID);
            assertThat(parked.source()).isEqualTo(notAnEnvelopeId);
        });
        assertThat(anotherHost.message(INVOICES, "evt-1")).contains(first);
        assertThat(anotherHost.message(INVOICES, notAnEnvelopeId)).isEmpty();
        assertThat(anotherHost.message(RECEIPTS, "evt-2")).contains(second);
    }

    @Test
    void releasingWritesATombstoneSoTheEventIsListedNeitherHereNorOnAnotherHost() {
        KafkaParkingLot lot = hostWhoseReaderLags();
        park(lot, INVOICES, "evt-1");
        clock.advance(Duration.ofMinutes(1));
        park(lot, INVOICES, "evt-2");
        KafkaParkingLot anotherHost = lot();
        anotherHost.watch(INVOICES);
        await("both parked events read back", () -> anotherHost.find(INVOICES, "evt-2").isPresent());

        lot.release(INVOICES, "evt-1");

        assertThat(kafka.records(INVOICES_PARKED)).last().satisfies(tombstone -> {
            assertThat(tombstone.key()).isEqualTo("evt-1");
            assertThat(tombstone.value()).isNull();
        });
        assertThat(lot.find(INVOICES, "evt-1")).isEmpty();
        assertThat(lot.list(10).get(INVOICES.name())).extracting(ParkedEvent::eventId).containsExactly("evt-2");
        await("the tombstone read on the other host", () -> anotherHost.find(INVOICES, "evt-1").isEmpty());
        assertThat(anotherHost.list(10).get(INVOICES.name())).isEqualTo(lot.list(10).get(INVOICES.name()));
    }

    @Test
    void theEarliestParkedEventsAreListedFirstUpToTheLimitAndASubscriptionWithNoneHasAnEmptyList() {
        KafkaParkingLot lot = hostWhoseReaderLags();
        Instant start = clock.instant();
        clock.set(start.plus(Duration.ofMinutes(2)));
        park(lot, INVOICES, "evt-3");
        clock.set(start);
        park(lot, INVOICES, "evt-1");
        clock.set(start.plus(Duration.ofMinutes(1)));
        park(lot, INVOICES, "evt-2");
        park(lot, RECEIPTS, "evt-4");
        lot.release(RECEIPTS, "evt-4");

        assertThat(lot.list(2).get(RECEIPTS.name())).as("known to have none, unlike one that is not listed").isEmpty();
        assertThat(lot.list(2).get(INVOICES.name())).extracting(ParkedEvent::eventId).containsExactly("evt-1", "evt-2");
        assertThat(lot.list(10).get(INVOICES.name())).extracting(ParkedEvent::eventId)
            .containsExactly("evt-1", "evt-2", "evt-3");
    }

    @Test
    void aParkingRecordTheBrokerDoesNotTakeFailsAndIsNotListed() {
        KafkaParkingLot lot = host();
        CanonicalOutboxMessage message = message("evt-1");
        kafka.refuse(true);

        assertThatThrownBy(() -> lot.park(INVOICES, received(envelopes.write(message)), message,
            EventDelivery.HANDLER_FAILED, 6))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(INVOICES_PARKED);
        assertThat(lot.find(INVOICES, "evt-1")).isEmpty();
        assertThat(lot.list(10).get(INVOICES.name())).isEmpty();
    }

    @Test
    void aReleaseTheBrokerDoesNotTakeFailsAndTheEventStaysParked() {
        KafkaParkingLot lot = host();
        park(lot, INVOICES, "evt-1");
        kafka.refuse(true);

        assertThatThrownBy(() -> lot.release(INVOICES, "evt-1"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(INVOICES_PARKED);
        assertThat(lot.find(INVOICES, "evt-1")).isPresent();
        assertThat(kafka.records(INVOICES_PARKED)).extracting(ConsumerRecord::value).doesNotContainNull();
    }

    @Test
    void aParkingRecordWithMissingOrUnreadableHeadersIsStillListedByItsKey() {
        clock.set(Instant.parse("2026-10-30T08:00:00Z"));
        kafka.append(INVOICES_PARKED, null, "a record without a key is no parked event");
        kafka.append(INVOICES_PARKED, "evt-1", "not an envelope");
        kafka.append(INVOICES_PARKED, "evt-2", envelopes.write(message("evt-2")),
            newHeader(KafkaParkingLot.ATTEMPTS, "six"), newHeader(KafkaParkingLot.PARKED_AT, "yesterday"));
        clock.set(Instant.parse("2026-10-30T09:00:00Z"));
        KafkaParkingLot lot = lot();

        lot.watch(INVOICES);

        await("both parked events read back", () -> lot.find(INVOICES, "evt-2").isPresent());
        OffsetDateTime appended = OffsetDateTime.parse("2026-10-30T08:00:00Z");
        assertThat(lot.list(10).get(INVOICES.name())).containsExactlyInAnyOrder(
            new ParkedEvent(INVOICES.name(), "evt-1", null, null, 0, appended, null, null, null),
            new ParkedEvent(INVOICES.name(), "evt-2", null, null, 0, appended, null, "orders", null));
        assertThat(lot.message(INVOICES, "evt-1")).isEmpty();
        assertThat(lot.message(INVOICES, "evt-2")).contains(message("evt-2"));
    }

    @Test
    void aHostKeepsNoPayloadAndReadsItBackFromTheTopicOnlyWhenAsked() {
        AtomicInteger readers = new AtomicInteger();
        KafkaParkingLot lot = read(lot(() -> {
            readers.incrementAndGet();
            return kafka.reader();
        }));
        CanonicalOutboxMessage asReceived = message("evt-1");
        lot.park(INVOICES, received(envelopes.write(asReceived)), asReceived, EventDelivery.HANDLER_FAILED, 6);

        assertThat(lot.find(INVOICES, "evt-1")).isPresent();
        assertThat(lot.list(10)).containsKey(INVOICES.name());
        assertThat(readers).as("listing an event reads no record: this is the host's own reader").hasValue(1);

        CanonicalOutboxMessage inTheTopic = new CanonicalOutboxMessage("msg-evt-1", "evt-1", "EVENT", "OrderPlaced", "1.0.0",
            "STANDARD", "orders", "PLATFORM", null, "order-1", OffsetDateTime.parse("2026-10-30T08:59:00Z"), "corr-evt-1",
            null, null, null, "{\"orderId\":2}", 1);
        kafka.replaceValue(INVOICES_PARKED, 0, envelopes.write(inTheTopic));

        assertThat(lot.message(INVOICES, "evt-1")).as("what the topic holds, not what the host saw").contains(inTheTopic);
        assertThat(readers).hasValue(2);
    }

    @Test
    void aRecordIsReadBackAtWhereItIsAlsoOnAHostThatOnlyReadTheTopic() {
        park(lot(), INVOICES, "evt-1");
        park(lot(), INVOICES, "evt-2");
        KafkaParkingLot anotherHost = lot();

        anotherHost.watch(INVOICES);

        await("both read back", () -> anotherHost.find(INVOICES, "evt-2").isPresent());
        assertThat(anotherHost.message(INVOICES, "evt-2")).contains(message("evt-2"));
        assertThat(anotherHost.message(INVOICES, "evt-1")).contains(message("evt-1"));
    }

    @Test
    void aHostReadsARecordItParkedBackAtItsOffsetBeforeItsReaderHasReachedIt() {
        ParkingTopics.Reader slow = kafka.reader();
        AtomicInteger readers = new AtomicInteger();
        KafkaParkingLot lot = read(lot(() -> readers.getAndIncrement() == 0 ? slow : kafka.reader()));
        slow.holdBack(true);
        park(lot, INVOICES, "evt-1");
        park(lot, INVOICES, "evt-2");

        assertThat(lot.message(INVOICES, "evt-2")).contains(message("evt-2"));
    }

    @Test
    void whoSentAnEventIsListedOnEveryHostWithoutReadingItsRecordAgain() {
        KafkaParkingLot parkedHere = host();
        CanonicalOutboxMessage tenantEvent = new CanonicalOutboxMessage("msg-evt-1", "evt-1", "EVENT", "OrderPlaced", "1.0.0",
            "STANDARD", "orders", "TENANT", 42L, "order-1", OffsetDateTime.parse("2026-10-30T08:59:00Z"), "corr-evt-1", null,
            null, null, "{\"orderId\":1}", 1);
        parkedHere.park(INVOICES, received(envelopes.write(tenantEvent)), tenantEvent, EventDelivery.HANDLER_FAILED, 6);
        KafkaParkingLot anotherHost = lot();

        anotherHost.watch(INVOICES);

        await("the parked event read back", () -> anotherHost.find(INVOICES, "evt-1").isPresent());
        assertThat(parkedHere.find(INVOICES, "evt-1")).hasValueSatisfying(parked -> {
            assertThat(parked.producerPluginId()).isEqualTo("orders");
            assertThat(parked.tenantId()).isEqualTo(42L);
        });
        assertThat(anotherHost.find(INVOICES, "evt-1")).isEqualTo(parkedHere.find(INVOICES, "evt-1"));
    }

    @Test
    void aRecordTheBrokerDoesNotGiveBackFailsAndTheEventStaysParked() {
        AtomicInteger readers = new AtomicInteger();
        KafkaParkingLot lot = read(lot(() -> {
            if (readers.getAndIncrement() > 0) {
                throw new KafkaException("the broker cannot be reached");
            }
            return kafka.reader();
        }));
        park(lot, INVOICES, "evt-1");

        assertThatThrownBy(() -> lot.message(INVOICES, "evt-1")).as("nothing is answered from memory")
            .isInstanceOf(KafkaException.class);

        assertThat(lot.find(INVOICES, "evt-1")).isPresent();
    }

    @Test
    void aReadBackThatFindsNothingEndsWithItsTimeoutAndClosesItsConsumer() {
        ParkingTopics.Reader reader = kafka.reader();
        Queue<Consumer<String, String>> readers = new ConcurrentLinkedQueue<>(List.of(kafka.reader(), reader));
        KafkaParkingLot lot = read(lot(readers::remove));
        park(lot, INVOICES, "evt-1");
        kafka.forget(INVOICES_PARKED);
        long started = System.nanoTime();

        assertThatThrownBy(() -> lot.message(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("did not give back");

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        assertThat(reader.closed()).isTrue();
    }

    @Test
    void anotherEventsRecordAtTheOffsetIsNotTakenForTheEvent() {
        // A parking topic deleted and created again starts its offsets over: delivering what stands there would deliver
        // another event under this one's id, and then release this one.
        KafkaParkingLot lot = host();
        park(lot, INVOICES, "evt-1");
        kafka.forget(INVOICES_PARKED);
        kafka.append(INVOICES_PARKED, "evt-other", envelopes.write(message("evt-other")));

        assertThatThrownBy(() -> lot.message(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("has moved");
    }

    @Test
    void aRecordCompactionReplacedIsNotTakenForTheEventUntilTheHostHasReadWhatReplacedIt() {
        ParkingTopics.Reader slow = kafka.reader();
        AtomicInteger readers = new AtomicInteger();
        KafkaParkingLot behind = read(lot(() -> readers.getAndIncrement() == 0 ? slow : kafka.reader()));
        slow.holdBack(true);
        park(behind, INVOICES, "evt-1");
        park(behind, INVOICES, "evt-2");
        kafka.compactAway(INVOICES_PARKED, 0);
        kafka.append(INVOICES_PARKED, "evt-1", envelopes.write(message("evt-1")));

        assertThatThrownBy(() -> behind.message(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("has moved");

        slow.holdBack(false);
        await("the replacing record read", () -> behind.message(INVOICES, "evt-1").isPresent());
    }

    @Test
    void aHostThatHasNotReadTheTopicsSaysSoInsteadOfAnsweringThatNothingIsParked() {
        park(lot(), INVOICES, "evt-1");
        ParkingTopics.Reader slow = kafka.reader();
        slow.holdBack(true);
        KafkaParkingLot starting = lot(() -> slow);

        assertNotKnown(starting);
        starting.watch(INVOICES);
        sleep(Duration.ofMillis(100));
        assertNotKnown(starting);

        slow.holdBack(false);
        await("the parked event read", () -> starting.find(INVOICES, "evt-1").isPresent());
        assertThat(starting.list(10)).containsOnlyKeys(INVOICES.name());
    }

    @Test
    void aTopicThatIsAddedLaterIsReadAndTheOnesBeforeAreNotReadAgain() {
        // Kafka design §14 K15: each subscription is prepared for itself, some of them long after the others.
        park(lot(), INVOICES, "evt-1");
        park(lot(), RECEIPTS, "evt-2");
        List<String> read = new CopyOnWriteArrayList<>();
        ends = topic -> {
            read.add(topic);
            return kafka.ends(topic);
        };
        KafkaParkingLot lot = lot();
        lot.watch(INVOICES);
        await("the first topic is read", () -> lot.find(INVOICES, "evt-1").isPresent());
        assertThat(lot.list(10)).as("the other one is left out, and does not read as nothing")
            .containsOnlyKeys(INVOICES.name());
        assertThatThrownBy(() -> lot.find(RECEIPTS, "evt-2")).isInstanceOf(IllegalStateException.class);

        lot.watch(RECEIPTS);
        lot.watch(INVOICES);

        await("the second topic is read", () -> lot.find(RECEIPTS, "evt-2").isPresent());
        park(lot(), INVOICES, "evt-3");
        await("the first one is read on", () -> lot.find(INVOICES, "evt-3").isPresent());
        assertThat(read).containsExactly(INVOICES_PARKED, RECEIPTS_PARKED);
    }

    @Test
    void aReaderThatStoppedLeavesTheHostNotKnowingUntilItHasReadTheTopicsAgainWithoutWhatIsGoneFromThem() {
        park(lot(), INVOICES, "evt-1");
        park(lot(), INVOICES, "evt-2");
        ParkingTopics.Reader first = kafka.reader();
        ParkingTopics.Reader second = kafka.reader();
        second.holdBack(true);
        Queue<ParkingTopics.Reader> readers = new ConcurrentLinkedQueue<>(List.of(first, second));
        KafkaParkingLot lot = lot(readers::remove);
        lot.watch(INVOICES);
        await("both read", () -> lot.list(10).get(INVOICES.name()).size() == 2);
        // Released while the reader was away, for longer than the broker keeps a tombstone: nothing says so any more.
        kafka.compactAway(INVOICES_PARKED, 0);

        first.failNextPoll();

        await("the host no longer claims to know", () -> !knows(lot));
        assertNotKnown(lot);
        second.holdBack(false);
        await("the topics read again", () -> knows(lot));
        assertThat(lot.list(10).get(INVOICES.name())).extracting(ParkedEvent::eventId).containsExactly("evt-2");
    }

    @Test
    void onlySoManyRecordsAreReadBackAtOnceAndAFurtherReadGivesUpInTime() throws Exception {
        CountDownLatch reading = new CountDownLatch(KafkaParkingLot.READS_AT_ONCE);
        CountDownLatch released = new CountDownLatch(1);
        AtomicInteger readers = new AtomicInteger();
        KafkaParkingLot lot = read(lot(() -> {
            if (readers.getAndIncrement() > 0 && released.getCount() > 0) {
                reading.countDown();
                try {
                    released.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return kafka.reader();
        }));
        park(lot, INVOICES, "evt-1");
        // Threads of its own: the common pool of a four-core machine has fewer threads than there are places to hold.
        ExecutorService holding = Executors.newFixedThreadPool(KafkaParkingLot.READS_AT_ONCE);
        try {
            List<CompletableFuture<?>> blocked = new ArrayList<>();
            for (int i = 0; i < KafkaParkingLot.READS_AT_ONCE; i++) {
                blocked.add(CompletableFuture.runAsync(() -> lot.message(INVOICES, "evt-1"), holding)
                    .exceptionally(tooLate -> null));
            }
            assertThat(reading.await(10, TimeUnit.SECONDS)).as("every place is taken").isTrue();

            assertThatThrownBy(() -> lot.message(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Too many");

            released.countDown();
            CompletableFuture.allOf(blocked.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
            assertThat(lot.message(INVOICES, "evt-1")).as("the reads gave their places back").contains(message("evt-1"));
        } finally {
            holding.shutdownNow();
        }
    }

    @Test
    void theReaderKeepsTryingUntilItHasReadTheParkingTopicsAndStopsWithTheLot() {
        park(lot(), INVOICES, "evt-1");
        ParkingTopics.Reader disconnected = kafka.reader();
        disconnected.failNextPoll();
        ParkingTopics.Reader connected = kafka.reader();
        Queue<ParkingTopics.Reader> readers = new ConcurrentLinkedQueue<>(List.of(disconnected, connected));
        AtomicInteger asked = new AtomicInteger();
        // A topic created a moment ago, which not every broker knows yet.
        ends = topic -> asked.incrementAndGet() < 3
            ? CompletableFuture.failedStage(new UnknownTopicOrPartitionException("not yet")) : kafka.ends(topic);
        KafkaParkingLot anotherHost = lot(readers::remove);

        anotherHost.watch(INVOICES);

        await("the parked event read back", () -> anotherHost.find(INVOICES, "evt-1").isPresent());
        assertThat(asked).hasValueGreaterThanOrEqualTo(3);
        assertThat(readers).isEmpty();
        assertThat(disconnected.closed()).isTrue();
        anotherHost.close();
        await("the reader closed", connected::closed);
    }

    @Test
    void aTopicThatCannotBeReadAffectsNoOtherSubscription() {
        KafkaParkingLot lot = host();
        park(lot, INVOICES, "evt-1");
        KafkaParkingLot anotherHost = lot();

        kafka.unreadable(INVOICES_PARKED, true);
        await("the host no longer claims to know", () -> !lot.unreadFor(INVOICES).isZero());
        park(anotherHost, RECEIPTS, "evt-2");

        await("the other topic is read on", () -> lot.find(RECEIPTS, "evt-2").isPresent());
        assertThatThrownBy(() -> lot.find(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(INVOICES_PARKED);
        assertThat(lot.list(10)).as("what is not known is left out, and does not read as nothing")
            .containsOnlyKeys(RECEIPTS.name());
        assertThat(lot.unreadFor(RECEIPTS)).isZero();
        assertThat(isParked(lot, INVOICES, "evt-1")).as("the deliveries go on with the list in hand").isTrue();
        assertThat(isParked(lot, INVOICES, "evt-3")).isFalse();
        await("a look at the other one", lot.look(RECEIPTS)::isKnown);

        kafka.unreadable(INVOICES_PARKED, false);

        await("the topic is read again", () -> lot.find(INVOICES, "evt-1").isPresent());
        assertThat(lot.unreadFor(INVOICES)).isZero();
    }

    @Test
    void aFailureIsAboutTheTopicItNamesAndNotAboutOneWithWhoseNameThatBegins() {
        ConsumedSubscription invoice =
            new ConsumedSubscription("billing", "invoice", "OrderPlaced", ConsumedSubscription.EVENT);
        KafkaParkingLot lot = lot();
        lot.watch(invoice);
        lot.watch(INVOICES);
        await("the host read the parking topics", () -> knows(lot) && lot.unreadFor(invoice).isZero());

        kafka.damaged(INVOICES_PARKED);
        await("the host no longer claims to know", () -> !lot.unreadFor(INVOICES).isZero());
        park(lot(), invoice, "evt-1");

        await("the other topic is read on", () -> lot.find(invoice, "evt-1").isPresent());
        assertThat(lot.unreadFor(invoice)).isZero();
        assertThat(lot.list(10)).containsOnlyKeys(invoice.name());
    }

    @Test
    void aHostThatStartsWhileATopicCannotBeReadKnowsWhatTheOthersHold() {
        park(lot(), INVOICES, "evt-1");
        park(lot(), RECEIPTS, "evt-2");
        kafka.unreadable(INVOICES_PARKED, true);
        KafkaParkingLot starting = lot();

        starting.watch(INVOICES);
        starting.watch(RECEIPTS);

        await("the other topic is read", () -> starting.find(RECEIPTS, "evt-2").isPresent());
        assertThat(starting.list(10)).containsOnlyKeys(RECEIPTS.name());
        KafkaParkingReader.Look look = starting.look(INVOICES);
        sleep(Duration.ofMillis(300));
        assertThat(look.isKnown()).isFalse();
        assertThat(look.since()).isGreaterThan(Duration.ofMillis(250));

        kafka.unreadable(INVOICES_PARKED, false);

        await("what is parked is known", look::isKnown);
        assertThat(isParked(starting, INVOICES, "evt-1")).isTrue();
    }

    @Test
    void aLookKnowsOnceTheHostHasReadAllThatWasParkedWhenItBegan() {
        ParkingTopics.Reader slow = kafka.reader();
        KafkaParkingLot lot = read(lot(() -> slow));
        await("a look at topics without records", lot.look(INVOICES)::isKnown);
        slow.holdBack(true);
        park(lot(), INVOICES, "evt-1");

        KafkaParkingReader.Look look = lot.look(INVOICES);
        sleep(Duration.ofMillis(100));

        assertThat(look.isKnown()).isFalse();
        assertThat(isParked(lot, INVOICES, "evt-1")).isFalse();
        slow.holdBack(false);
        await("the record that another host parked is read", look::isKnown);
        assertThat(isParked(lot, INVOICES, "evt-1")).isTrue();
    }

    /** A host that has read the parking topics. */
    private KafkaParkingLot host() {
        return read(lot());
    }

    /** A host whose reader fetches nothing more, so that its view holds only what the host did itself. */
    private KafkaParkingLot hostWhoseReaderLags() {
        ParkingTopics.Reader lagging = kafka.reader();
        KafkaParkingLot lot = read(lot(() -> lagging));
        lagging.holdBack(true);
        return lot;
    }

    private KafkaParkingLot read(KafkaParkingLot lot) {
        lot.watch(INVOICES);
        lot.watch(RECEIPTS);
        await("the host read both parking topics", () -> knows(lot) && lot.unreadFor(RECEIPTS).isZero());
        return lot;
    }

    private static boolean knows(KafkaParkingLot lot) {
        try {
            lot.list(1);
            return lot.unreadFor(INVOICES).isZero();
        } catch (IllegalStateException notYet) {
            return false;
        }
    }

    private static void assertNotKnown(KafkaParkingLot lot) {
        assertThatThrownBy(() -> lot.list(10)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not read the parking topics");
        assertThatThrownBy(() -> lot.find(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> lot.message(INVOICES, "evt-1")).isInstanceOf(IllegalStateException.class);
    }

    private KafkaParkingLot lot() {
        return lot(kafka::reader);
    }

    private KafkaParkingLot lot(Supplier<Consumer<String, String>> readers) {
        KafkaParkingLot lot = new KafkaParkingLot(kafka.template(), new KafkaEventTopics(""), readers, ends, envelopes,
            SETTINGS, clock);
        lots.add(lot);
        return lot;
    }

    private void park(KafkaParkingLot lot, ConsumedSubscription subscription, String eventId) {
        CanonicalOutboxMessage message = message(eventId);
        lot.park(subscription, received(envelopes.write(message)), message, EventDelivery.HANDLER_FAILED, 6);
    }

    private boolean isParked(KafkaParkingLot lot, ConsumedSubscription subscription, String eventId) {
        CanonicalOutboxMessage message = message(eventId);
        return lot.isParked(subscription, received(envelopes.write(message)), message);
    }

    /** A record as the subscription's consumer received it from the event topic. */
    private ConsumerRecord<String, String> received(String value) {
        return new ConsumerRecord<>(EVENTS, 0, offsets.getAndIncrement(), "order-1", value);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static CanonicalOutboxMessage message(String eventId) {
        return new CanonicalOutboxMessage("msg-" + eventId, eventId, "EVENT", "OrderPlaced", "1.0.0", "STANDARD", "orders",
            "PLATFORM", null, "order-1", OffsetDateTime.parse("2026-10-30T08:59:00Z"), "corr-" + eventId, null, null, null,
            "{\"orderId\":1}", 1);
    }

    private static String header(ConsumerRecord<String, String> record, String key) {
        Header header = record.headers().lastHeader(key);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static Header newHeader(String key, String value) {
        return new RecordHeader(key, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!holds(condition)) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting for " + what);
            }
            sleep(Duration.ofMillis(5));
        }
    }

    /** A host still reading the topics answers nothing yet, so a condition about it does not hold yet. */
    private static boolean holds(BooleanSupplier condition) {
        try {
            return condition.getAsBoolean();
        } catch (IllegalStateException notYet) {
            return false;
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** A clock that moves only when the test moves it. */
    private static final class MutableClock extends Clock {

        private volatile Instant now = Instant.parse("2026-10-30T09:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        void set(Instant instant) {
            now = instant;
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
