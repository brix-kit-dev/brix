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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;

import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandRecord;
import io.runtime.orchestrator.event.conformance.InMemoryOutboxStore;
import io.runtime.orchestrator.event.conformance.TestStores;
import io.runtime.orchestrator.operational.OperationalRuntimeException;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.operational.RuntimeMessageView.Backlog;
import io.runtime.orchestrator.operational.RuntimeMessageView.Content;
import io.runtime.orchestrator.operational.RuntimeMessageView.Handling;
import io.runtime.orchestrator.operational.RuntimeMessageView.Kind;
import io.runtime.orchestrator.operational.RuntimeMessageView.Message;
import io.runtime.orchestrator.operational.RuntimeMessageView.Overview;
import io.runtime.orchestrator.operational.RuntimeMessageView.Part;
import io.runtime.orchestrator.operational.RuntimeMessageView.Place;
import io.runtime.orchestrator.operational.RuntimeMessageView.Search;
import io.runtime.orchestrator.operational.RuntimeMessageView.Status;
import io.runtime.orchestrator.operational.RuntimeMessageView.Stopped;
import io.runtime.orchestrator.operational.RuntimeMessageView.Subscriber;
import io.runtime.orchestrator.operational.RuntimeMessageView.Subscription;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxMessageStore;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.TestPluginRuntimes;
import io.runtime.orchestrator.plugin.TestRanges;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.command.CommandStatus;
import io.runtime.sdk.event.EventReliability;
import io.runtime.sdk.event.IntegrationEvent;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.CommandHandler;
import io.runtime.sdk.plugin.CommandInvocation;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;
import io.runtime.sdk.query.ContractSchema;

/**
 * What an operational module sees of a host's messages (root BRX-RS-HOST-025; message page design §1 to §4), with the
 * stores and the broker in memory: a shop publishes events, a warehouse takes them and carries out commands, and an
 * archive takes the events too. The databases and Kafka have tests of their own, and sample-e2e has a whole host.
 */
class HostMessageViewTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-30T12:00:00Z");
    private static final String PLACED = "OrderPlaced";
    private static final String RESERVE = "ReserveStock";
    /** A command the warehouse sends, which no module here carries out. */
    private static final String PRINT = "PrintLabel";
    private static final String SCHEMAS = "brix://schemas/test-payloads/";
    /** A command the loyalty module carries out where it runs. */
    private static final String GRANT = "GrantPoints";
    /** What no answer may hold but a payload, and there only behind a gap. */
    private static final String SECRET = "Hanako Yamada";
    private static final String PARTITION_KEY = "order-4711";
    private static final String PAYLOAD = "{\"orderId\":9223372036854775807,\"customer\":\"" + SECRET + "\"}";

    private final InMemoryOutboxStore shop = new InMemoryOutboxStore("shop");
    private final InMemoryOutboxStore warehouse = new InMemoryOutboxStore("warehouse");
    private final Owners owners = new Owners();
    private final Records records = new Records();
    private final Broker broker = new Broker();
    private PluginRuntimeManager plugins = plugins(false);
    private EventSubscriptionTransport asked = broker;
    /** The outboxes whose messages were looked through, in this order. */
    private final List<String> searched = new ArrayList<>();
    /** The outboxes this host takes. */
    private final Map<String, OutboxMessageStore> outboxes =
        new HashMap<>(Map.of("shop_outbox", noting(shop), "warehouse_outbox", noting(warehouse)));

    private final HostMessageView view = new HostMessageView(() -> plugins, () -> owners, () -> () -> outboxes,
        () -> records, () -> records.commands, () -> asked, Clock.fixed(NOW.toInstant(), ZoneOffset.UTC));

    @Test
    @DisplayName("The latest messages of all modules come together, the last written first")
    void theLatestMessagesOfAllModulesComeTogether() {
        String first = event(shop, NOW.minusMinutes(3), 42L);
        String second = command(warehouse, NOW.minusMinutes(2), null);
        String third = event(shop, NOW.minusMinutes(1), 9_007_199_254_740_993L);
        published(shop, first, NOW.minusMinutes(2));

        Overview overview = view.overview(Search.LATEST);

        assertEquals(List.of(
            new Message(third, Kind.EVENT, PLACED, "shop", 9_007_199_254_740_993L, at(1), Status.WAITING, null, null, 0,
                null, "0af7651916cd43dd8448eb211c80319c"),
            new Message(second, Kind.COMMAND, RESERVE, "warehouse", null, at(2), Status.WAITING, null, null, 0, null,
                "0af7651916cd43dd8448eb211c80319c"),
            new Message(first, Kind.EVENT, PLACED, "shop", 42L, at(3), Status.SENT, at(2), null, 1, null,
                "0af7651916cd43dd8448eb211c80319c")), overview.messages());
        assertNull(overview.older());
        assertEquals(NOW.toInstant(), overview.readAt());
        assertEquals(List.of(PLACED, PRINT, RESERVE), overview.messageTypes());
        assertEquals(List.of(), overview.unread());
    }

    @Test
    @DisplayName("Neither the overview nor the way of a message holds a payload or a partition key")
    void theOverviewAndTheWayHoldNoPayloadAndNoPartitionKey() {
        String sent = event(shop, NOW.minusMinutes(3), 42L);
        parked(shop, sent, "EVENT_BROKER_REFUSED", NOW.minusMinutes(1));
        broker.park("warehouse", PLACED, sent, "EVENT_HANDLER_FAILED", 5, NOW);

        String told = view.overview(Search.LATEST).toString() + view.way(sent).orElseThrow();

        assertTrue(told.contains(sent), told);
        for (String hidden : List.of(SECRET, "9223372036854775807", PARTITION_KEY, "customer")) {
            assertFalse(told.contains(hidden), hidden + " in " + told);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"all of one moment", "numbers and times the other way round", "times at random"})
    @DisplayName("Going back page by page meets every message once, whatever their times are")
    void goingBackMeetsEveryMessageOnce(String times) {
        Random random = new Random(20261230);
        List<String> written = new ArrayList<>();
        for (int each = 0; each < 470; each++) {
            OffsetDateTime at = switch (times) {
                case "all of one moment" -> NOW.minusHours(1);
                // Two transactions that wrote at the same moment, over and over.
                case "numbers and times the other way round" -> NOW.minusHours(1).plusSeconds(each ^ 1);
                default -> NOW.minusSeconds(random.nextInt(100));
            };
            written.add(event(each % 4 == 0 ? warehouse : shop, at, 42L));
        }

        List<List<Message>> pages = new ArrayList<>();
        Overview page = view.overview(Search.LATEST);
        pages.add(page.messages());
        // What is written meanwhile belongs before the first page, and moves none of the others.
        event(shop, NOW, 42L);
        while (page.older() != null) {
            page = view.overview(new Search(null, null, null, null, page.older()));
            pages.add(page.messages());
        }

        List<String> met = pages.stream().flatMap(List::stream).map(Message::messageId).toList();
        assertEquals(List.of(100, 100, 100, 100, 70), pages.stream().map(List::size).toList());
        assertEquals(470, Set.copyOf(met).size(), "none comes twice");
        assertEquals(Set.copyOf(written), Set.copyOf(met), "none is left out");
        for (List<Message> each : pages) {
            assertEquals(each.stream().sorted(Comparator.comparing(Message::writtenAt)
                .thenComparing(Message::messageId).reversed()).toList(), each, "the latest first, then by number");
        }
    }

    @Test
    void aFullPageThatIsAlsoTheLastSaysSo() {
        IntStream.range(0, 100).forEach(each -> event(shop, NOW.minusMinutes(each), 42L));

        assertNull(view.overview(Search.LATEST).older());

        event(warehouse, NOW.minusDays(1), 42L);
        Overview first = view.overview(Search.LATEST);
        assertEquals(100, first.messages().size());
        assertEquals(1, view.overview(new Search(null, null, null, null, first.older())).messages().size());
    }

    @Test
    void aSearchFindsByTypeStatusNumberAndTime() {
        String old = event(shop, NOW.minusDays(2), 42L);
        String recent = event(shop, NOW.minusMinutes(5), 42L);
        String asked = command(warehouse, NOW.minusMinutes(4), 42L);
        published(shop, old, NOW.minusDays(1));
        parked(warehouse, asked, "EVENT_BROKER_REFUSED", NOW.minusMinutes(1));

        assertEquals(List.of(recent, old), found(new Search(PLACED, null, null, null, null)));
        assertEquals(List.of(asked), found(new Search(RESERVE, null, null, null, null)));
        assertEquals(List.of(recent), found(new Search(null, Status.WAITING, null, null, null)));
        assertEquals(List.of(old), found(new Search(null, Status.SENT, null, null, null)));
        assertEquals(List.of(asked), found(new Search(null, Status.PARKED, null, null, null)));
        assertEquals(List.of(), found(new Search(null, Status.DISCARDED, null, null, null)));
        assertEquals(List.of(recent), found(new Search(null, null, recent, null, null)));
        assertEquals(List.of(), found(new Search(null, null, "no-such-message", null, null)));
        assertEquals(List.of(old), found(new Search(null, null, null, NOW.minusDays(1).toInstant(), null)));
        assertEquals(List.of(old), found(new Search(PLACED, Status.SENT, old, NOW.toInstant(), null)));
    }

    @Test
    @DisplayName("A search by type looks only through the outboxes of those who send it: the others have none of it")
    void aSearchByTypeLooksOnlyWhereTheTypeCanBe() {
        String placed = event(shop, NOW, 42L);
        String printed = write(warehouse, "COMMAND", PRINT, "1.0.0", "warehouse", NOW, 42L, PAYLOAD);
        String unheard = write(warehouse, "EVENT", "Unheard", "1.0.0", "warehouse", NOW, 42L, PAYLOAD);

        assertEquals(List.of(placed), found(new Search(PLACED, null, null, null, null)));
        assertEquals(List.of("shop"), searched);
        searched.clear();
        assertEquals(List.of(printed), found(new Search(PRINT, null, null, null, null)));
        assertEquals(List.of("warehouse"), searched);
        searched.clear();
        assertEquals(List.of(unheard), found(new Search("Unheard", null, null, null, null)));
        assertEquals(List.of("shop", "warehouse"), searched, "nobody here says who sends it");
        assertEquals(3, view.overview(new Search(PLACED, null, null, null, null)).backlog().waiting(),
            "the numbers are about all outboxes whatever is searched");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"REPOSITORY_REJECTED, a module this host refused for its persistence",
        "FAILURE, a table this host may not read"})
    @DisplayName("When one module's tables cannot be read, it is named, and what the others have is told")
    void aModuleWhoseTablesCannotBeReadIsNamed(PersistenceCapabilityException.Code code, String what) {
        String sent = event(shop, NOW.minusMinutes(3), 42L);
        String hidden = event(warehouse, NOW.minusMinutes(9), 42L);
        broker.unfinished.putAll(Map.of("warehouse", 7L, "archive", 0L, RESERVE, 2L));
        owners.failing.put("warehouse", new PersistenceCapabilityException(code, Map.of("owner", "warehouse"),
            new IllegalStateException("SELECT seq FROM warehouse_outbox")));

        Overview overview = view.overview(Search.LATEST);

        assertEquals(List.of("warehouse"), overview.unread());
        assertEquals(List.of(sent), overview.messages().stream().map(Message::messageId).toList());
        assertEquals(new Backlog(null, null, 9L, null, 0L), overview.backlog(), "the shop's alone would look like all");
        assertEquals(List.of(new Subscriber("archive", Handling.NONE, null, null, 0),
            new Subscriber("warehouse", Handling.UNKNOWN, null, null, 0)), view.way(sent).orElseThrow().subscribers());
        // Whether there is such a message is not known, which is not the same as none.
        for (String messageId : List.of(hidden, "no-such-message")) {
            for (Executable asks : List.<Executable>of(() -> view.way(messageId), () -> view.content(messageId))) {
                PersistenceCapabilityException refused = assertThrows(PersistenceCapabilityException.class, asks);
                assertEquals(code, refused.code());
                assertEquals(Map.of("owner", "warehouse"), refused.safeParameters());
                assertNull(refused.getCause(), "the statement names tables, which are no business of the module's");
            }
        }

        owners.failing.clear();
        owners.failing.put("shop", new IllegalStateException("SELECT seq FROM shop_outbox"));
        assertEquals(hidden, view.way(hidden).orElseThrow().message().messageId(), "the next outbox is asked all the same");
        assertEquals(List.of("shop"), view.overview(Search.LATEST).unread());
    }

    @Test
    @DisplayName("A module whose outbox this host does not take, as one without an index it needs, is named as well")
    void aModuleWhoseOutboxThisHostDoesNotTakeIsNamed() {
        event(shop, NOW.minusMinutes(3), 42L);
        String printed = write(warehouse, "COMMAND", PRINT, "1.0.0", "warehouse", NOW, 42L, PAYLOAD);
        outboxes.remove("shop_outbox");

        Overview overview = view.overview(Search.LATEST);

        assertEquals(List.of("shop"), overview.unread());
        assertEquals(List.of(printed), overview.messages().stream().map(Message::messageId).toList());
        assertEquals(new Backlog(null, null, null, null, 0L), overview.backlog(), "the warehouse's would look like all");
        assertEquals(printed, view.way(printed).orElseThrow().message().messageId());
        for (Executable asks : List.<Executable>of(() -> view.way("no-such-message"), () -> view.content("no-such-message"))) {
            PersistenceCapabilityException notKnown = assertThrows(PersistenceCapabilityException.class, asks);
            assertEquals(PersistenceCapabilityException.Code.REPOSITORY_REJECTED, notKnown.code());
            assertEquals(Map.of("owner", "shop"), notKnown.safeParameters());
        }
    }

    @ParameterizedTest(name = "page {0}")
    @ValueSource(ints = {1, 2})
    @DisplayName("A module that cannot be read for one page comes with the next ones, from where it was")
    void aModuleThatCannotBeReadOnceComesWithTheNextPages(int without) {
        Set<String> written = IntStream.range(0, 360)
            .mapToObj(each -> event(each % 2 == 0 ? shop : warehouse, NOW.minusMinutes(360 - each), 42L))
            .collect(Collectors.toSet());

        List<String> met = new ArrayList<>();
        String older = null;
        int page = 0;
        do {
            page++;
            owners.failing.clear();
            if (page == without) {
                owners.failing.put("warehouse", new IllegalStateException("its tables are being changed"));
            }
            Overview overview = view.overview(new Search(null, null, null, null, older));
            assertEquals(page == without ? List.of("warehouse") : List.of(), overview.unread());
            overview.messages().forEach(message -> met.add(message.messageId()));
            older = overview.older();
        } while (older != null);

        assertEquals(360, met.size(), "none comes twice");
        assertEquals(written, Set.copyOf(met), "none is left out");
    }

    @Test
    void aModuleThatIsNeverReadDoesNotKeepThePagesComing() {
        IntStream.range(0, 101).forEach(each -> event(shop, NOW.minusMinutes(101 - each), 42L));
        owners.failing.put("warehouse", new IllegalStateException("this host may not read its tables"));

        Overview last = view.overview(new Search(null, null, null, null, view.overview(Search.LATEST).older()));

        assertEquals(1, last.messages().size());
        assertEquals(List.of("warehouse"), last.unread(), "each page names it");
        assertNull(last.older());
    }

    @ParameterizedTest
    @EnumSource(value = PersistenceCapabilityException.Code.class, names = {"TIMEOUT", "UNAVAILABLE", "LOCK_TIMEOUT"})
    @DisplayName("A database that is out of reach or too slow is so for all, and fails the look")
    void aDatabaseOutOfReachFailsTheLook(PersistenceCapabilityException.Code code) {
        String sent = event(shop, NOW, 42L);
        owners.failing.put("warehouse", new PersistenceCapabilityException(code, Map.of("owner", "warehouse"),
            new IllegalStateException("SELECT seq FROM warehouse_outbox")));

        for (Executable asks : List.<Executable>of(() -> view.overview(Search.LATEST), () -> view.way("no-such-message"),
                () -> view.way(sent), () -> view.content("no-such-message"))) {
            PersistenceCapabilityException failed = assertThrows(PersistenceCapabilityException.class, asks);
            assertEquals(code, failed.code());
            assertNull(failed.getCause());
        }
    }

    @Test
    @DisplayName("A module this host left out has its messages waiting all the same, and its records still tell")
    void aModuleThisHostLeftOutIsToldOf() {
        plugins = plugins(true);
        String sent = event(shop, NOW.minusMinutes(3), 42L);
        String granted = write(shop, "COMMAND", GRANT, "1.0.0", "shop", NOW.minusMinutes(2), 42L, PAYLOAD);
        String unseen = write(shop, "COMMAND", GRANT, "1.0.0", "shop", NOW.minusMinutes(2), 42L, PAYLOAD);
        broker.unfinished.putAll(Map.of("warehouse", 0L, "archive", 0L, RESERVE, 0L, "loyalty", 500L, GRANT, 3L));
        records.found.put(granted, new CommandRecord(granted, CommandStatus.State.SUCCEEDED, "scope", "key", 42L, null, null,
            NOW.minusMinutes(1)));

        Overview overview = view.overview(Search.LATEST);

        assertEquals(List.of(
            new Subscription("archive", Kind.EVENT, PLACED, 0L, 0L),
            new Subscription("loyalty", Kind.COMMAND, GRANT, 3L, null),
            new Subscription("loyalty", Kind.EVENT, PLACED, 500L, null),
            new Subscription("warehouse", Kind.EVENT, PLACED, 0L, 0L),
            new Subscription("warehouse", Kind.COMMAND, RESERVE, 0L, 0L)), overview.subscriptions());
        assertEquals(new Backlog(3L, at(3), 503L, 0L, null), overview.backlog());
        assertTrue(overview.messageTypes().contains(GRANT));
        assertEquals(List.of(Handling.NONE, Handling.UNKNOWN, Handling.NONE),
            view.way(sent).orElseThrow().subscribers().stream().map(Subscriber::handling).toList());
        assertEquals(List.of(new Subscriber("loyalty", Handling.SUCCEEDED, at(1), null, 0)),
            view.way(granted).orElseThrow().subscribers());
        assertEquals(List.of(new Subscriber("loyalty", Handling.UNKNOWN, null, null, 0)),
            view.way(unseen).orElseThrow().subscribers());
    }

    @Test
    @DisplayName("A message counts as waiting also while it is being sent, and the numbers are about all messages")
    void theNumbersAreAboutAllMessages() {
        String oldest = event(shop, NOW.minusMinutes(9), 42L);
        event(shop, NOW.minusMinutes(5), 42L);
        String stuck = event(warehouse, NOW.minusMinutes(20), 42L);
        parked(warehouse, stuck, "EVENT_BROKER_REFUSED", NOW.minusMinutes(1));
        shop.claimDue("relay", NOW, Duration.ofMinutes(1), 1, Set.of());
        broker.unfinished.putAll(Map.of("warehouse", 7L, "archive", 0L, RESERVE, 2L));
        broker.park("archive", PLACED, "m-1", "EVENT_HANDLER_FAILED", 5, NOW.minusMinutes(30));

        Overview overview = view.overview(new Search(null, null, oldest, null, null));

        assertEquals(new Backlog(2L, at(9), 9L, 1L, 1L), overview.backlog(), "the oldest is being sent");
        assertEquals(List.of(
            new Subscription("archive", Kind.EVENT, PLACED, 0L, 1L),
            new Subscription("warehouse", Kind.EVENT, PLACED, 7L, 0L),
            new Subscription("warehouse", Kind.COMMAND, RESERVE, 2L, 0L)), overview.subscriptions());
        assertEquals(List.of(
            new Stopped(Place.SUBSCRIPTION, "archive", "m-1", PLACED, 42L, "EVENT_HANDLER_FAILED", 5, at(30)),
            new Stopped(Place.OUTBOX, "warehouse", stuck, PLACED, 42L, "EVENT_BROKER_REFUSED", 1, at(1))),
            overview.stopped(), "the one that has waited longest first");
        assertEquals(1, overview.messages().size(), "only the page follows the search");
    }

    @Test
    void aRecordThatIsNoMessageIsNamedByNothing() {
        broker.parkUnreadable("archive", PLACED, "brix.event.OrderPlaced-3@17", NOW.minusMinutes(2));

        assertEquals(List.of(new Stopped(Place.SUBSCRIPTION, "archive", null, null, null, "EVENT_ENVELOPE_INVALID", 1,
            at(2))), view.overview(Search.LATEST).stopped());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "a tenant nobody can be, OrderPlaced, m-1, -1",
        "tenant 0, OrderPlaced, m-1, 0",
        "a type its subscription does not take, OrderForged, m-1, 42",
        "a number no outbox takes, OrderPlaced, 12345678901234567890123456789012345678901234567890123456789012345, 42",
        "a number that is a text, OrderPlaced, 'for Hanako Yamada', 42"})
    @DisplayName("Another program may write anything to the broker: what no message can have is not told")
    void ofARecordThatCannotBeAMessageOnlyItsPlaceIsTold(String what, String type, String id, long tenantId) {
        broker.park("archive", new ParkedEvent("", id, type, "EVENT_PUBLISHER_REJECTED", 1, NOW.minusMinutes(2),
            "conformance", "a-stranger", tenantId));

        assertEquals(List.of(new Stopped(Place.SUBSCRIPTION, "archive", null, null, null, "EVENT_PUBLISHER_REJECTED", 1,
            at(2))), view.overview(Search.LATEST).stopped());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "without a reason, , 1, 2026-12-30T11:58:00Z, , 1, 2026-12-30T11:58:00Z",
        "a reason that is a text, for Hanako Yamada, 1, 2026-12-30T11:58:00Z, , 1, 2026-12-30T11:58:00Z",
        "tried less than never, A_CODE, -3, 2026-12-30T11:58:00Z, A_CODE, 0, 2026-12-30T11:58:00Z",
        "in the future, A_CODE, 1, +999999999-12-31T23:59:59-18:00, A_CODE, 1, 2026-12-30T12:00:00Z",
        "before all times, A_CODE, 1, -999999999-01-01T00:00:00+18:00, A_CODE, 1, 1970-01-01T00:00:00Z"})
    @DisplayName("What another program wrote to a parking place is told as far as the runtime could have written it")
    void whatNoRuntimeWritesAboutAParkedMessageIsNotTold(String what, String code, int attempts, OffsetDateTime at,
            String toldCode, int toldAttempts, Instant toldAt) {
        String sent = event(shop, NOW.minusMinutes(3), 42L);
        broker.park("archive", new ParkedEvent("", sent, PLACED, code, attempts, at, "conformance", "shop", 42L));

        assertEquals(List.of(new Stopped(Place.SUBSCRIPTION, "archive", sent, PLACED, 42L, toldCode, toldAttempts, toldAt)),
            view.overview(Search.LATEST).stopped());
        assertEquals(new Subscriber("archive", Handling.PARKED, toldAt, toldCode, toldAttempts),
            view.way(sent).orElseThrow().subscribers().get(0));
    }

    @Test
    void ofWhatHasStoppedEachPlaceListsAHundredAndCountsAll() {
        IntStream.range(0, 130).forEach(each -> {
            broker.park("archive", PLACED, "m-" + each, "EVENT_HANDLER_FAILED", 5, NOW.minusMinutes(130 - each));
            parked(shop, event(shop, NOW.minusHours(5), 42L), "EVENT_BROKER_REFUSED", NOW);
        });

        Overview overview = view.overview(Search.LATEST);

        assertEquals(130, overview.backlog().parkedAtSubscriptions());
        assertEquals(130, overview.backlog().parkedInOutboxes());
        assertEquals(Map.of(Place.SUBSCRIPTION, 100L, Place.OUTBOX, 100L),
            overview.stopped().stream().collect(Collectors.groupingBy(Stopped::place, Collectors.counting())));
        assertEquals("m-0", overview.stopped().get(0).messageId());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"it fails", "it refuses to be asked", "it never answers", "there is none"})
    @DisplayName("Without Kafka its numbers are not known, and everything else is told")
    void withoutTheBrokerEverythingElseIsTold(String broken) {
        String sent = event(shop, NOW.minusMinutes(3), 42L);
        broker.notYetRead = true;
        broker.answer = () -> switch (broken) {
            case "it fails" -> CompletableFuture.failedFuture(new IllegalStateException("no broker"));
            case "it refuses to be asked" -> throw new IllegalStateException("closed");
            default -> new CompletableFuture<>();
        };
        asked = broken.equals("there is none") ? null : broker;

        long began = System.nanoTime();
        Overview overview = view.overview(Search.LATEST);

        assertTrue(Duration.ofNanos(System.nanoTime() - began).compareTo(HostMessageView.COUNTING.plusSeconds(2)) < 0);
        assertEquals(new Backlog(1L, at(3), null, 0L, null), overview.backlog(), "not 0, which would be good news");
        assertEquals(3, overview.subscriptions().size());
        overview.subscriptions().forEach(each -> {
            assertNull(each.unfinished());
            assertNull(each.parked());
        });
        assertEquals(List.of(sent), overview.messages().stream().map(Message::messageId).toList());
        assertEquals(List.of(new Subscriber("archive", Handling.UNKNOWN, null, null, 0),
            new Subscriber("warehouse", Handling.UNKNOWN, null, null, 0)), view.way(sent).orElseThrow().subscribers());
    }

    @Test
    @DisplayName("When one subscription is not known, its number is not, nor is the sum")
    void aSumOverWhatIsNotKnownIsNotKnown() {
        broker.unfinished.putAll(Map.of("warehouse", 7L, RESERVE, 2L));

        Overview overview = view.overview(Search.LATEST);

        assertNull(overview.backlog().unfinished());
        assertEquals(0L, overview.backlog().parkedAtSubscriptions());
        assertEquals(Arrays.asList(null, 7L, 2L),
            overview.subscriptions().stream().map(Subscription::unfinished).toList());
    }

    @Test
    void theWayOfAnEventTellsOfEachModuleThatTakesIt() {
        String sent = event(shop, NOW.minusMinutes(3), 42L);
        published(shop, sent, NOW.minusMinutes(2));
        records.processed.put("warehouse/" + sent, NOW.minusMinutes(1));
        broker.park("archive", PLACED, sent, "EVENT_HANDLER_FAILED", 5, NOW);

        assertEquals(List.of(new Subscriber("archive", Handling.PARKED, NOW.toInstant(), "EVENT_HANDLER_FAILED", 5),
            new Subscriber("warehouse", Handling.RECORDED, at(1), null, 0)), view.way(sent).orElseThrow().subscribers());

        String waiting = event(shop, NOW.minusMinutes(3), 42L);
        assertEquals(List.of(Handling.NONE, Handling.NONE),
            view.way(waiting).orElseThrow().subscribers().stream().map(Subscriber::handling).toList());
        assertEquals(Status.WAITING, view.way(waiting).orElseThrow().message().status());
    }

    @ParameterizedTest
    @EnumSource(value = CommandStatus.State.class, names = {"SUCCEEDED", "DUPLICATE", "CONFLICT", "REJECTED", "DISCARDED"})
    void theWayOfACommandTellsWhatBecameOfIt(CommandStatus.State state) {
        String sent = command(shop, NOW.minusMinutes(3), 42L);
        records.found.put(sent, new CommandRecord(sent, state, "scope", "key", 42L,
            state == CommandStatus.State.REJECTED ? "stock.none-left" : null, null, NOW.minusMinutes(1)));

        assertEquals(List.of(new Subscriber("warehouse", Handling.valueOf(state.name()), at(1),
            state == CommandStatus.State.REJECTED ? "stock.none-left" : null, 0)),
            view.way(sent).orElseThrow().subscribers());
    }

    @Test
    void aCommandWithoutARecordIsParkedOrWaits() {
        String stuck = command(shop, NOW.minusMinutes(3), 42L);
        String waiting = command(shop, NOW.minusMinutes(2), 42L);
        broker.park("warehouse", RESERVE, stuck, "COMMAND_HANDLER_FAILED", 3, NOW);

        assertEquals(List.of(new Subscriber("warehouse", Handling.PARKED, NOW.toInstant(), "COMMAND_HANDLER_FAILED", 3)),
            view.way(stuck).orElseThrow().subscribers());
        assertEquals(List.of(new Subscriber("warehouse", Handling.NONE, null, null, 0)),
            view.way(waiting).orElseThrow().subscribers());
    }

    @Test
    void aMessageNobodyOnThisHostTakesHasNoSubscribers() {
        String event = write(shop, "EVENT", "Unheard", "1.0.0", "shop", NOW, 42L, PAYLOAD);
        String command = write(shop, "COMMAND", "Unheard", "1.0.0", "shop", NOW, 42L, PAYLOAD);

        assertEquals(List.of(), view.way(event).orElseThrow().subscribers());
        assertEquals(List.of(), view.way(command).orElseThrow().subscribers());
        assertEquals(Optional.empty(), view.way("no-such-message"));
        assertEquals(Optional.empty(), view.content("no-such-message"));
    }

    @Test
    void theContentShowsWhatItsOwnVersionsSchemaClassesAsFit() {
        String first = event(shop, NOW, 42L);
        String second = write(shop, "EVENT", PLACED, "1.1.0", "shop", NOW, 42L, "{\"orderId\":7,\"customer\":\"a-1\"}");

        assertEquals("""
            {
              "orderId": 9223372036854775807,
              "customer": <personal>
            }""", shown(view.content(first)));
        assertEquals("""
            {
              "orderId": 7,
              "customer": "a-1"
            }""", shown(view.content(second)), "version 1.1.0 has the customer's number there");
        assertEquals(first, view.content(first).orElseThrow().message().messageId());
    }

    @Test
    @DisplayName("Of a command only the request is shown: its key and who sent it are no part of it, and unclassified")
    void ofACommandOnlyTheRequestIsShown() {
        String sent = command(shop, NOW, 42L);

        assertEquals("""
            {
              "orderId": 9223372036854775807,
              "customer": <personal>
            }""", shown(view.content(sent)));
    }

    @ParameterizedTest(name = "{0} of {1}")
    @CsvSource({
        "OrderPlaced, 1.2.0, shop, a version this host does not have",
        "OrderPlaced, 1.0, shop, no version",
        "OrderPlaced, ../../other/1.0.0, shop, a way out of its place",
        "OrderPlaced, 1.3.0, shop, a file that names another schema",
        "OrderPlaced, 1.4.0, shop, a file that is no JSON",
        "OrderPlaced, 1.0.0, warehouse, a sender that does not publish it",
        "Unheard, 1.0.0, shop, a type nobody here publishes"})
    @DisplayName("Without the schema of a payload nothing of it is shown")
    void withoutItsSchemaNothingOfAPayloadIsShown(String type, String version, String producer, String why) {
        String sent = write(shop, "EVENT", type, version, producer, NOW, 42L, PAYLOAD);

        assertEquals(List.of(new Part(null, "schema-unknown")), view.content(sent).orElseThrow().parts(), why);
    }

    @Test
    void aCommandOnlyItsProviderDescribesIsShownWhoeverSentIt() {
        String sent = write(warehouse, "COMMAND", RESERVE, "1.0.0", "billing", NOW, 42L,
            "{\"payload\":{\"orderId\":7},\"idempotencyKey\":\"k\"}");

        assertEquals("""
            {
              "orderId": 7
            }""", shown(view.content(sent)));
    }

    @Test
    @DisplayName("Each owner's tables are read alone, read-only, and all of them within one time")
    void eachOwnersTablesAreReadAloneAndReadOnly() {
        String sent = event(warehouse, NOW, 42L);

        view.overview(Search.LATEST);
        assertEquals(List.of("shop", "warehouse"), owners.read);
        view.way(sent);
        assertEquals(List.of("shop", "warehouse", "shop", "warehouse", "archive", "warehouse"), owners.read,
            "the outboxes until one has it, then the inboxes of those that take it");

        assertTrue(owners.given.stream().allMatch(given -> given.compareTo(HostMessageView.READING) <= 0),
            owners.given.toString());
        assertTrue(owners.given.get(1).compareTo(owners.given.get(0)) < 0, owners.given.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "shop", "shop:", "shop:-1", "shop:1;warehouse:2", "shop:1,", ",shop:1",
        "shop:99999999999999999999", "shop:1 or 1=1", " shop:1"})
    void whatIsNotTheEndOfAPageIsRefused(String older) {
        assertRefused(() -> view.overview(new Search(null, null, null, null, older)));
    }

    @ParameterizedTest(name = "{index}")
    @ValueSource(strings = {"", " ", "m-1\u0000", "m-1\n", "\u0085"})
    void aNumberOrATypeThatNoMessageHasIsRefused(String text) {
        assertRefused(() -> view.overview(new Search(null, null, text, null, null)));
        assertRefused(() -> view.overview(new Search(text, null, null, null, null)));
        assertRefused(() -> view.way(text));
        assertRefused(() -> view.content(text));
    }

    @Test
    void aTimeTheDatabaseCannotCompareWithIsRefused() {
        for (Instant before : List.of(Instant.MIN, Instant.EPOCH.minusNanos(1), Instant.parse("9999-12-31T23:59:59.1Z"),
                Instant.MAX)) {
            assertRefused(() -> view.overview(new Search(null, null, null, before, null)));
        }
        assertEquals(List.of(), found(new Search(null, null, null, Instant.EPOCH, null)));
    }

    private void assertRefused(Executable asks) {
        assertEquals(RuntimeMessageView.SEARCH_INVALID,
            assertThrows(OperationalRuntimeException.class, asks).diagnosticCode());
        assertEquals(List.of(), owners.read, "nothing is read for it");
    }

    @Test
    @DisplayName("Nothing of a payload and no partition key reaches the log, whatever fails")
    void nothingOfAPayloadReachesTheLog() {
        List<String> sent = List.of(event(shop, NOW, 42L), command(shop, NOW, 42L),
            write(shop, "EVENT", PLACED, "1.4.0", "shop", NOW, 42L, PAYLOAD),
            write(shop, "EVENT", PLACED, "1.0.0", "shop", NOW, 42L, "{\"customer\":\"" + SECRET + "\""));
        broker.notYetRead = true;
        broker.answer = () -> CompletableFuture.failedFuture(new IllegalStateException("no broker"));
        Logger logger = (Logger) LoggerFactory.getLogger("io.runtime.orchestrator");
        Level before = logger.getLevel();
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.setLevel(Level.TRACE);
        logger.addAppender(logged);
        try {
            view.overview(Search.LATEST);
            sent.forEach(view::way);
            sent.forEach(view::content);
            owners.failing.put("shop", new IllegalStateException("SELECT payload FROM shop_outbox"));
            assertThrows(PersistenceCapabilityException.class, () -> view.content(sent.get(0)));
        } finally {
            logger.detachAppender(logged);
            logger.setLevel(before);
        }

        String lines = logged.list.stream().map(each -> each.getFormattedMessage() + " "
            + (each.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(each.getThrowableProxy())))
            .collect(Collectors.joining("\n"));
        for (String expected : List.of("message_view.unfinished_not_known", "message_view.parked_not_known",
                "message_view.schema_unreadable", "message_view.not_read owner=shop")) {
            assertTrue(lines.contains(expected), expected + " in " + lines);
        }
        for (String hidden : List.of(SECRET, "Hanako", "9223372036854775807", PARTITION_KEY)) {
            assertFalse(lines.contains(hidden), hidden + " in " + lines);
        }
    }

    @Test
    void theEndOfAPageReadsOnlyTheModulesItNames() {
        event(shop, NOW, 42L);
        event(warehouse, NOW, 42L);

        assertEquals(List.of(), found(new Search(null, null, null, null, "no-such-module:999")));
        assertEquals(1, found(new Search(null, null, null, null, "shop:999")).size());
        assertEquals(List.of(), found(new Search(null, null, null, null, "shop:1")));
    }

    @Test
    void aHostThatSendsNoMessagesHasNone() {
        PluginRuntimeManager none = TestPluginRuntimes.manager(List::of, plugin -> Optional.empty(),
            new DefaultCapabilityRegistry(), List.of());
        HostMessageView empty = new HostMessageView(() -> none, OwnerPersistenceProvider::none, () -> null, () -> null,
            () -> null, () -> null, Clock.fixed(NOW.toInstant(), ZoneOffset.UTC));

        assertEquals(new Overview(NOW.toInstant(), new Backlog(0L, null, 0L, 0L, 0L), List.of(), List.of(), List.of(), null,
            List.of(), List.of()), empty.overview(Search.LATEST));
        assertEquals(Optional.empty(), empty.way("m-1"));
        assertEquals(Optional.empty(), empty.content("m-1"));
    }

    private List<String> found(Search search) {
        return view.overview(search).messages().stream().map(Message::messageId).toList();
    }

    private static String shown(Optional<Content> content) {
        return content.orElseThrow().parts().stream()
            .map(part -> part.masked() == null ? part.text() : "<" + part.masked() + ">").collect(Collectors.joining());
    }

    private static Instant at(int minutesAgo) {
        return NOW.minusMinutes(minutesAgo).toInstant();
    }

    private static String event(InMemoryOutboxStore outbox, OffsetDateTime at, Long tenantId) {
        return write(outbox, "EVENT", PLACED, "1.0.0", "shop", at, tenantId, PAYLOAD);
    }

    private static String command(InMemoryOutboxStore outbox, OffsetDateTime at, Long tenantId) {
        return write(outbox, "COMMAND", RESERVE, "1.0.0", outbox.ownerId(), at, tenantId,
            "{\"payload\":" + PAYLOAD + ",\"idempotencyKey\":\"" + SECRET + "\",\"actorId\":\"" + SECRET + "\"}");
    }

    private static String write(InMemoryOutboxStore outbox, String kind, String type, String version, String producer,
            OffsetDateTime at, Long tenantId, String payload) {
        String id = UUID.randomUUID().toString();
        outbox.append(new CanonicalOutboxMessage(id, id, kind, type, version, "STANDARD", producer,
            tenantId == null ? "PLATFORM" : "TENANT", tenantId, PARTITION_KEY, at, id, null,
            "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01", null, payload, 0));
        return id;
    }

    private static void published(InMemoryOutboxStore outbox, String id, OffsetDateTime at) {
        claim(outbox, id);
        outbox.markPublished("relay", id, at);
    }

    private static void parked(InMemoryOutboxStore outbox, String id, String code, OffsetDateTime at) {
        claim(outbox, id);
        outbox.park("relay", id, code, at);
    }

    /** Claims one message and gives the others back untried. */
    private static void claim(InMemoryOutboxStore outbox, String id) {
        outbox.claimDue("relay", NOW, Duration.ofMinutes(1), Integer.MAX_VALUE, Set.of()).stream()
            .map(CanonicalOutboxMessage::messageId).filter(each -> !each.equals(id))
            .forEach(each -> outbox.releaseUntried("relay", each));
    }

    /** The outbox, noting when its messages are looked through. */
    private OutboxMessageStore noting(InMemoryOutboxStore outbox) {
        return (OutboxMessageStore) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] {OutboxMessageStore.class}, (proxy, method, arguments) -> {
                if (method.getName().equals("latest")) {
                    searched.add(outbox.ownerId());
                }
                return method.invoke(outbox, arguments);
            });
    }

    /**
     * The shop publishes OrderPlaced; the warehouse and the archive take it, and the warehouse carries out ReserveStock. A
     * loyalty module, which would take the orders too and carry out a command, may be there and not start.
     */
    private static PluginRuntimeManager plugins(boolean loyaltyLeftOut) {
        Map<BrixPlugin, PluginRuntimeDescriptor> installed = new LinkedHashMap<>();
        if (loyaltyLeftOut) {
            PluginRuntimeDescriptor loyalty = taking("loyalty").providedCommand(new PluginRuntimeDescriptor.ProvidedCommand(
                GRANT, "grant-points.v1", "command-transient-retry", "command-standard", "partition-serial",
                "command-envelope", "declared-consumers", "command-key", SCHEMAS + "viewed-order/1.0.0")).build();
            installed.put(new Module(loyalty) {
                @Override
                public void onStart(PluginContext context) {
                    throw new IllegalStateException("cannot start");
                }
            }, loyalty);
        }
        for (PluginRuntimeDescriptor.Builder each : List.of(
                PluginRuntimeDescriptor.builder("shop", "1.0.0", TestRanges.RUNTIME).data("shop", "shop_outbox", "")
                    .requiredCapabilities(List.of(EventBusCapability.class.getName()))
                    .eventPublication(new PluginRuntimeDescriptor.EventPublication(PLACED, "1.1.0",
                        EventReliability.STANDARD, SCHEMAS + "viewed-order/1.1.0")),
                taking("archive"),
                taking("warehouse").providedCommand(new PluginRuntimeDescriptor.ProvidedCommand(RESERVE,
                    "reserve-stock.v1", "command-transient-retry", "command-standard", "partition-serial",
                    "command-envelope", "declared-consumers", "command-key", SCHEMAS + "viewed-order/1.0.0"))
                    .consumedCommand(new PluginRuntimeDescriptor.ConsumedCommand(PRINT, TestRanges.V1, false)))) {
            PluginRuntimeDescriptor descriptor = each.build();
            installed.put(new Module(descriptor), descriptor);
        }
        PluginRuntimeManager manager = TestPluginRuntimes.manager(() -> List.copyOf(installed.keySet()),
            plugin -> Optional.of(installed.get(plugin)), new DefaultCapabilityRegistry(),
            List.of("shop", "archive", "warehouse"), List::of, null, new OwnersWithABus());
        TestPluginRuntimes.start(manager);
        return manager;
    }

    private static PluginRuntimeDescriptor.Builder taking(String pluginId) {
        return PluginRuntimeDescriptor.builder(pluginId, "1.0.0", TestRanges.RUNTIME)
            .data(pluginId, "", pluginId + "_inbox")
            .eventSubscription(new PluginRuntimeDescriptor.EventSubscription("orders", PLACED, TestRanges.V1,
                "order-placed.v1", "event-standard", "persistent-inbox", "event-envelope", "event-standard",
                "partition-serial", "shop-owner"));
    }

    private static class Module implements BrixPlugin {

        private final PluginRuntimeDescriptor descriptor;

        Module(PluginRuntimeDescriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        public void configure(PluginBootstrapContext bootstrap) {
            descriptor.eventSubscriptions().keySet().forEach(handlerId ->
                bootstrap.bindEventHandlerFactory(handlerId, context -> new PlacedHandler()));
            descriptor.providedCommands().values().forEach(command ->
                bootstrap.bindCommandHandlerFactory(command.handlerId(), context -> new ReserveHandler()));
        }

        @Override
        public void onStart(PluginContext context) {
        }

        @Override
        public void onStop() {
        }

        @Override
        public BrixHealth health() {
            return BrixHealth.up();
        }
    }

    private static final class PlacedHandler implements EventHandler<PlacedHandler.OrderPlaced> {

        record OrderPlaced(long orderId) {
        }

        @Override
        public CompletionStage<Void> handle(EventInvocation<OrderPlaced> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final class ReserveHandler implements CommandHandler<ReserveHandler.ReserveStock> {

        @ContractSchema(SCHEMAS + "viewed-order/1.0.0")
        record ReserveStock(long orderId) {
        }

        @Override
        public CompletionStage<Void> handle(CommandInvocation<ReserveStock> invocation) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Gives every plugin an event bus, as the host's persistence adapter does. */
    private static final class OwnersWithABus implements OwnerPersistenceProvider, EventBusCapability {

        @Override
        public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
            return Optional.empty();
        }

        @Override
        public Optional<EventBusCapability> eventBusFor(String ownerModuleId) {
            return Optional.of(this);
        }

        @Override
        public void publishIntegration(IntegrationEvent event) {
        }
    }

    /** Remembers whose tables were read, and how long the reading could take, and lets nobody read two owners' at once. */
    private static final class Owners implements OwnerPersistenceProvider {

        /** Why an owner's tables cannot be read. */
        private final Map<String, RuntimeException> failing = new HashMap<>();
        private final List<String> read = new ArrayList<>();
        private final List<Duration> given = new ArrayList<>();
        private boolean reading;

        @Override
        public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
            throw new AssertionError("a view of the messages takes no unit of work that can write");
        }

        @Override
        public <T> T readOnly(String ownerModuleId, Duration timeout, Supplier<T> work) {
            assertFalse(reading, "the tables of two owners at once");
            read.add(ownerModuleId);
            given.add(timeout);
            if (failing.containsKey(ownerModuleId)) {
                throw failing.get(ownerModuleId);
            }
            reading = true;
            try {
                return work.get();
            } finally {
                reading = false;
            }
        }
    }

    /** The inboxes, and the records of commands. */
    private static final class Records implements TestStores.Inbox {

        private final Map<String, OffsetDateTime> processed = new HashMap<>();
        private final Map<String, CommandRecord> found = new HashMap<>();
        private final TestStores.Commands commands = new TestStores.Commands() {
            @Override
            public Optional<CommandRecord> find(String ownerId, String handlerId, String commandId) {
                assertTrue(Set.of("warehouse/reserve-stock.v1", "loyalty/grant-points.v1")
                    .contains(ownerId + "/" + handlerId));
                return Optional.ofNullable(found.get(commandId));
            }
        };

        @Override
        public boolean insertProcessed(String ownerId, String handlerId, CanonicalOutboxMessage message) {
            throw new AssertionError("a view of the messages records nothing");
        }

        @Override
        public Optional<OffsetDateTime> processedAt(String ownerId, String handlerId, String eventId) {
            assertEquals("order-placed.v1", handlerId);
            return Optional.ofNullable(processed.get(ownerId + "/" + eventId));
        }
    }

    /** Tells what is parked and not finished, and does nothing else. */
    private static final class Broker implements EventSubscriptionTransport {

        /** By module for events, by type for commands. */
        private final Map<String, Long> unfinished = new HashMap<>();
        private final Map<String, List<ParkedEvent>> parked = new HashMap<>();
        private Supplier<CompletionStage<Map<String, Long>>> answer;
        private boolean notYetRead;

        void park(String module, String type, String id, String code, int attempts, OffsetDateTime at) {
            ConsumedSubscription subscription = subscription(module, type);
            parked.computeIfAbsent(subscription.name(), name -> new ArrayList<>()).add(new ParkedEvent(
                subscription.name(), id, type, code, attempts, at, "conformance", "shop", 42L));
        }

        void parkUnreadable(String module, String type, String place, OffsetDateTime at) {
            ConsumedSubscription subscription = subscription(module, type);
            parked.computeIfAbsent(subscription.name(), name -> new ArrayList<>()).add(new ParkedEvent(
                subscription.name(), place, null, "EVENT_ENVELOPE_INVALID", 1, at, place, null, null));
        }

        /** Parks what is given at a module's subscription to the orders. */
        void park(String module, ParkedEvent event) {
            parked.computeIfAbsent(subscription(module, PLACED).name(), name -> new ArrayList<>()).add(event);
        }

        private static ConsumedSubscription subscription(String module, String type) {
            return PLACED.equals(type) ? new ConsumedSubscription(module, "order-placed.v1", type, ConsumedSubscription.EVENT)
                : new ConsumedSubscription(module, "reserve-stock.v1", type, ConsumedSubscription.COMMAND);
        }

        @Override
        public CompletionStage<Map<String, Long>> unfinished(Collection<ConsumedSubscription> subscriptions) {
            if (answer != null) {
                return answer.get();
            }
            Map<String, Long> counts = new HashMap<>();
            for (ConsumedSubscription each : subscriptions) {
                Long count = unfinished.get(each.command() ? each.eventType() : each.pluginId());
                if (count != null) {
                    counts.put(each.name(), count);
                }
            }
            return CompletableFuture.completedFuture(counts);
        }

        @Override
        public Map<String, List<ParkedEvent>> parked(int limit) {
            Map<String, List<ParkedEvent>> known = new HashMap<>();
            if (!notYetRead) {
                for (ConsumedSubscription each : List.of(subscription("archive", PLACED),
                        subscription("warehouse", PLACED), subscription("warehouse", RESERVE))) {
                    known.put(each.name(), parked.getOrDefault(each.name(), List.of()).stream().limit(limit).toList());
                }
            }
            return known;
        }

        @Override
        public Optional<ParkedEvent> parkedEvent(ConsumedSubscription subscription, String eventId) {
            if (notYetRead || subscription.pluginId().equals("loyalty")) {
                throw new IllegalStateException("this host has not read the parking topics yet");
            }
            return parked.getOrDefault(subscription.name(), List.of()).stream()
                .filter(each -> each.eventId().equals(eventId)).findFirst();
        }

        @Override
        public Optional<CanonicalOutboxMessage> parkedMessage(ConsumedSubscription subscription, String eventId) {
            throw new AssertionError("what is parked is shown without its record");
        }

        @Override
        public boolean ready() {
            throw new AssertionError("a probe of the broker waits for it");
        }

        @Override
        public void prepare(Set<String> eventTypes) {
            throw new AssertionError("a view of the messages prepares nothing");
        }

        @Override
        public Consumption consume(ConsumedSubscription subscription, SubscriptionDelivery delivery) {
            throw new AssertionError("a view of the messages consumes none");
        }

        @Override
        public void release(ConsumedSubscription subscription, String eventId) {
            throw new AssertionError("a view of the messages releases none");
        }
    }
}
