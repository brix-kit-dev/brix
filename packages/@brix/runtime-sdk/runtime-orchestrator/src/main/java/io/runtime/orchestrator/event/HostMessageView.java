/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.manifest.version.SemVer;
import io.runtime.orchestrator.command.CommandMessages;
import io.runtime.orchestrator.command.CommandRecord;
import io.runtime.orchestrator.command.OwnerCommandIdempotency;
import io.runtime.orchestrator.operational.OperationalRuntimeException;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.outbox.OutboxBacklogSnapshot;
import io.runtime.orchestrator.outbox.OutboxMessageStore;
import io.runtime.orchestrator.outbox.OutboxSearch;
import io.runtime.orchestrator.outbox.OutboxStoreRegistry;
import io.runtime.orchestrator.outbox.ParkedOutboxMessage;
import io.runtime.orchestrator.outbox.StoredOutboxMessage;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.error.ErrorCategory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * This host's messages, put together from where they are kept (root BRX-RS-HOST-025, DATA-006; message page design §2):
 * each owner's outbox and inbox, the providers' records of commands, and the broker's parked records and positions.
 *
 * <p>Each owner's tables are read in a read-only unit of work of that owner, one after the other, so that a statement
 * cannot write and nothing is read that two owners share. All of them together have {@link #READING}; then the call fails
 * as any other that takes too long. An owner whose tables alone cannot be read, such as a module this host refused, or
 * whose outbox this host does not take, is left out and named. The broker is asked beside that, and has
 * {@link #COUNTING}.</p>
 *
 * <p>A module this host left out counts too: its messages wait all the same, and another host may run it. This host does
 * not follow what it has parked, so that is not known.</p>
 *
 * <p>A page goes on where the one before it stopped in each outbox, by the numbers the database gives the messages. A time
 * would not do: messages of one moment share it, and it has no index. An outbox is read from its end, and the page takes
 * the latest of what stands first in each, so no message is left out between two pages and none comes twice. An outbox
 * that could not be read for one page keeps its place for the next.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class HostMessageView implements RuntimeMessageView {

    /** What the databases may take of one look: it is an endpoint's, which has ten seconds and records the look after it. */
    static final Duration READING = Duration.ofSeconds(5);
    /** How long the broker has to say what the subscriptions have before them. */
    static final Duration COUNTING = Duration.ofSeconds(3);

    private static final Logger log = LoggerFactory.getLogger(HostMessageView.class);

    private static final String COMMAND = "COMMAND";
    private static final Map<Status, Set<String>> STATUSES = Map.of(
        Status.WAITING, Set.of("PENDING", "IN_FLIGHT"),
        Status.SENT, Set.of("PUBLISHED"),
        Status.PARKED, Set.of("PARKED"),
        Status.DISCARDED, Set.of("DISCARDED"));

    /** Where a page stopped in one outbox: its owner, and the number that what is left of it stays below. */
    private static final Pattern PLACE = Pattern.compile("([A-Za-z0-9][A-Za-z0-9._-]{0,127}):([0-9]{1,18})");
    /** The place before the first page: above every number an outbox comes to. */
    private static final long START = 999_999_999_999_999_999L;
    private static final Pattern TRACEPARENT = Pattern.compile("[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}.*");

    /** What a parked record can be numbered with and stopped for, when this platform wrote it. */
    private static final Pattern MESSAGE_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern REASON = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    /** The latest time a search takes: a database cannot compare with every one after it. */
    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59Z");

    /** The latest first, and those of one moment by their numbers. */
    private static final Comparator<StoredOutboxMessage> LATEST_FIRST =
        Comparator.comparing(StoredOutboxMessage::createdAt).thenComparing(StoredOutboxMessage::eventId).reversed();

    private final Supplier<PluginRuntimeManager> plugins;
    private final Supplier<OwnerPersistenceProvider> owners;
    private final Supplier<OutboxStoreRegistry> outboxes;
    private final Supplier<EventInboxStore> inboxes;
    private final Supplier<OwnerCommandIdempotency> commands;
    private final Supplier<EventSubscriptionTransport> brokers;
    private final Clock clock;

    /**
     * Creates the view. Each source is looked up when somebody looks; a host that sends no messages has none of them, and
     * the view of its messages is empty.
     *
     * @param plugins supplies the plugins, whose manifests say who publishes and takes which messages
     * @param owners supplies the owners' persistence
     * @param outboxes supplies the owners' outboxes; may supply {@code null}
     * @param inboxes supplies the owners' inboxes; may supply {@code null}
     * @param commands supplies the providers' records of commands; may supply {@code null}
     * @param brokers supplies the adapter that consumes from the broker; may supply {@code null}
     * @param clock the time of a look
     */
    public HostMessageView(
            Supplier<PluginRuntimeManager> plugins,
            Supplier<OwnerPersistenceProvider> owners,
            Supplier<OutboxStoreRegistry> outboxes,
            Supplier<EventInboxStore> inboxes,
            Supplier<OwnerCommandIdempotency> commands,
            Supplier<EventSubscriptionTransport> brokers,
            Clock clock) {
        this.plugins = Objects.requireNonNull(plugins, "plugins must not be null");
        this.owners = Objects.requireNonNull(owners, "owners must not be null");
        this.outboxes = Objects.requireNonNull(outboxes, "outboxes must not be null");
        this.inboxes = Objects.requireNonNull(inboxes, "inboxes must not be null");
        this.commands = Objects.requireNonNull(commands, "commands must not be null");
        this.brokers = Objects.requireNonNull(brokers, "brokers must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public Overview overview(Search search) {
        Objects.requireNonNull(search, "search must not be null");
        requireSearchable(search);
        Map<String, Long> places = search.olderThan() == null ? null : places(search.olderThan());
        List<PluginRuntimeDescriptor> modules = plugins.get().descriptors();
        List<ConsumedSubscription> consumed =
            modules.stream().flatMap(HostMessageView::taken).map(Taken::subscription).toList();
        Set<String> senders = search.messageType() == null ? Set.of() : senders(modules, search.messageType());
        long asked = System.nanoTime();
        CompletableFuture<Map<String, Long>> counting = counting(consumed);

        Reading reading = new Reading();
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Map<String, Outbox> read = new TreeMap<>();
        Map<String, Long> kept = new TreeMap<>();
        List<OutboxMessageStore> stores = stores();
        Set<String> unread = notTaken(modules, stores);
        for (OutboxMessageStore store : stores) {
            String owner = store.ownerId();
            // An outbox the page before this one does not name was at its end, and one whose owner does not send the type
            // would be read to its end for nothing.
            boolean none = places != null && !places.containsKey(owner) || !senders.isEmpty() && !senders.contains(owner);
            OutboxSearch wanted = search(search, places == null ? null : places.get(owner));
            reading.of(owner, () -> new Outbox(store.readBacklog(now), store.listParked(PAGE_SIZE),
                    none ? List.of() : store.latest(wanted, PAGE_SIZE + 1)))
                .ifPresentOrElse(outbox -> read.put(owner, outbox), () -> {
                    unread.add(owner);
                    if (!none) {
                        kept.put(owner, places == null ? START : places.get(owner));
                    }
                });
        }
        Map<String, List<ParkedEvent>> parked = parked();
        Map<String, Long> unfinished = answered(counting, asked);

        List<Subscription> subscriptions = consumed.stream()
            .map(each -> new Subscription(each.pluginId(), each.command() ? Kind.COMMAND : Kind.EVENT, each.eventType(),
                unfinished.get(each.name()), parked.containsKey(each.name()) ? (long) parked.get(each.name()).size() : null))
            .sorted(Comparator.comparing(Subscription::moduleId).thenComparing(Subscription::messageType))
            .toList();
        Page page = page(read, kept);
        return new Overview(now.toInstant(), backlog(read, unread.isEmpty(), subscriptions, now), subscriptions,
            stopped(read, consumed, parked), page.messages(), page.older(), messageTypes(modules), List.copyOf(unread));
    }

    @Override
    public Optional<Way> way(String messageId) {
        Reading reading = new Reading();
        return find(messageId, reading, store -> stored(store, messageId))
            .map(found -> new Way(message(found), subscribers(found, reading)));
    }

    @Override
    public Optional<Content> content(String messageId) {
        return find(messageId, new Reading(), store -> stored(store, messageId)
                .flatMap(message -> store.payload(messageId).map(payload -> new Written(message, payload))))
            .map(found -> new Content(message(found.message()), parts(found.message(), found.payload())));
    }

    /** Asks one outbox after the other for a message. That none has it is known only once each has said so. */
    private <T> Optional<T> find(String messageId, Reading reading, Function<OutboxMessageStore, Optional<T>> read) {
        Objects.requireNonNull(messageId, "messageId must not be null");
        requireText(messageId, "messageId");
        List<OutboxMessageStore> stores = stores();
        for (OutboxMessageStore store : stores) {
            Optional<T> found = reading.of(store.ownerId(), () -> read.apply(store)).flatMap(Function.identity());
            if (found.isPresent()) {
                return found;
            }
        }
        if (reading.unread != null) {
            throw reading.unread;
        }
        notTaken(plugins.get().descriptors(), stores).stream().findFirst().ifPresent(owner -> {
            throw new PersistenceCapabilityException(PersistenceCapabilityException.Code.REPOSITORY_REJECTED,
                Map.of("owner", owner));
        });
        return Optional.empty();
    }

    /** The owners' outboxes, in the order of their owners. */
    private List<OutboxMessageStore> stores() {
        OutboxStoreRegistry registry = outboxes.get();
        return registry == null ? List.of()
            : registry.stores().values().stream().sorted(Comparator.comparing(OutboxMessageStore::ownerId)).toList();
    }

    /** The modules that have an outbox which this host does not take, as one without an index that the relay needs. */
    private static Set<String> notTaken(List<PluginRuntimeDescriptor> modules, List<OutboxMessageStore> stores) {
        Set<String> owners = modules.stream().filter(module -> !module.data().outbox().isBlank())
            .map(module -> module.identity().pluginId()).collect(Collectors.toCollection(TreeSet::new));
        stores.forEach(store -> owners.remove(store.ownerId()));
        return owners;
    }

    private static Optional<StoredOutboxMessage> stored(OutboxMessageStore store, String messageId) {
        return store.latest(OutboxSearch.forId(messageId), 1).stream().findFirst();
    }

    /** What a module takes: events, and the commands it carries out. */
    private static Stream<Taken> taken(PluginRuntimeDescriptor module) {
        String moduleId = module.identity().pluginId();
        return Stream.concat(
            module.eventSubscriptions().values().stream().map(each -> new Taken(new ConsumedSubscription(moduleId,
                each.handlerId(), each.eventType(), ConsumedSubscription.EVENT), each.persistentInbox())),
            module.providedCommands().values().stream().map(each -> new Taken(new ConsumedSubscription(moduleId,
                each.handlerId(), each.commandType(), ConsumedSubscription.COMMAND), true)));
    }

    /** The modules that say they send a type, which no other outbox holds; none, when no module of this host says so. */
    private static Set<String> senders(List<PluginRuntimeDescriptor> modules, String messageType) {
        return modules.stream()
            .filter(module -> module.eventPublications().containsKey(messageType)
                || module.consumedCommands().containsKey(messageType))
            .map(module -> module.identity().pluginId())
            .collect(Collectors.toSet());
    }

    private static List<String> messageTypes(List<PluginRuntimeDescriptor> modules) {
        Set<String> types = new TreeSet<>();
        modules.forEach(module -> {
            types.addAll(module.eventPublications().keySet());
            types.addAll(module.consumedCommands().keySet());
            types.addAll(module.providedCommands().keySet());
        });
        return List.copyOf(types);
    }

    /** Refuses a search that no message can meet and the database cannot be asked for. */
    private static void requireSearchable(Search search) {
        if (search.messageType() != null) {
            requireText(search.messageType(), "messageType");
        }
        if (search.messageId() != null) {
            requireText(search.messageId(), "messageId");
        }
        Instant before = search.writtenBefore();
        if (before != null && (before.isBefore(Instant.EPOCH) || before.isAfter(LATEST))) {
            throw invalid("writtenBefore is a time that no message has");
        }
    }

    /** A number or a type is one line of text. PostgreSQL does not even take every control character. */
    private static void requireText(String text, String field) {
        if (text.isBlank() || text.chars().anyMatch(Character::isISOControl)) {
            throw invalid(field + " is one that no message has");
        }
    }

    private static OperationalRuntimeException invalid(String message) {
        return new OperationalRuntimeException(SEARCH_INVALID, message);
    }

    private static OutboxSearch search(Search search, Long place) {
        return new OutboxSearch(search.messageType(), search.status() == null ? null : STATUSES.get(search.status()),
            search.messageId(),
            search.writtenBefore() == null ? null : OffsetDateTime.ofInstant(search.writtenBefore(), ZoneOffset.UTC), place);
    }

    /** Reads where the page before this one stopped, as {@link #page} wrote it. */
    private static Map<String, Long> places(String older) {
        Map<String, Long> places = new HashMap<>();
        for (String each : older.split(",", -1)) {
            Matcher place = PLACE.matcher(each);
            if (!place.matches()) {
                throw invalid("olderThan is not the end of a page");
            }
            places.put(place.group(1), Long.valueOf(place.group(2)));
        }
        return places;
    }

    /**
     * Takes the latest messages of all outboxes, always the later one of what stands first in each: what is left of an
     * outbox has lower numbers than what the page took of it, so the next page goes on there.
     *
     * @param kept the places of the outboxes that could not be read; the next page tries them, if there is one
     */
    private static Page page(Map<String, Outbox> read, Map<String, Long> kept) {
        Map<String, Integer> taken = new HashMap<>();
        List<StoredOutboxMessage> page = new ArrayList<>();
        while (page.size() < PAGE_SIZE) {
            String from = null;
            StoredOutboxMessage latest = null;
            for (Map.Entry<String, Outbox> each : read.entrySet()) {
                int next = taken.getOrDefault(each.getKey(), 0);
                List<StoredOutboxMessage> messages = each.getValue().messages();
                if (next < messages.size()
                        && (latest == null || LATEST_FIRST.compare(messages.get(next), latest) < 0)) {
                    from = each.getKey();
                    latest = messages.get(next);
                }
            }
            if (latest == null) {
                break;
            }
            page.add(latest);
            taken.merge(from, 1, Integer::sum);
        }
        List<String> places = new ArrayList<>();
        read.forEach((owner, outbox) -> {
            int next = taken.getOrDefault(owner, 0);
            if (next < outbox.messages().size()) {
                places.add(owner + ":" + (next > 0 ? outbox.messages().get(next - 1).seq()
                    : outbox.messages().get(0).seq() + 1));
            }
        });
        if (!places.isEmpty()) {
            kept.forEach((owner, place) -> places.add(owner + ":" + place));
        }
        // Two transactions that write at the same moment may get their numbers the other way round than their times.
        page.sort(LATEST_FIRST);
        return new Page(page.stream().map(HostMessageView::message).toList(),
            places.isEmpty() ? null : String.join(",", places));
    }

    private static Backlog backlog(Map<String, Outbox> read, boolean all, List<Subscription> subscriptions,
            OffsetDateTime now) {
        List<OutboxBacklogSnapshot> backlogs = read.values().stream().map(Outbox::backlog).toList();
        long waiting = backlogs.stream().mapToLong(each -> each.pendingCount() + each.inFlightCount()).sum();
        long parked = backlogs.stream().mapToLong(OutboxBacklogSnapshot::parkedCount).sum();
        Instant since = !all || waiting == 0 ? null : now.toInstant()
            .minus(backlogs.stream().map(OutboxBacklogSnapshot::oldestWaitingAge).max(Duration::compareTo).orElseThrow());
        return new Backlog(all ? waiting : null, since, sum(subscriptions.stream().map(Subscription::unfinished).toList()),
            all ? parked : null, sum(subscriptions.stream().map(Subscription::parked).toList()));
    }

    /** The sum, or {@code null} when one of them is not known: the others alone would look like all. */
    private static Long sum(List<Long> counts) {
        long sum = 0;
        for (Long count : counts) {
            if (count == null) {
                return null;
            }
            sum += count;
        }
        return sum;
    }

    private List<Stopped> stopped(Map<String, Outbox> read, List<ConsumedSubscription> consumed,
            Map<String, List<ParkedEvent>> parked) {
        List<Stopped> stopped = new ArrayList<>();
        read.forEach((owner, outbox) -> outbox.parked().forEach(each -> stopped.add(new Stopped(Place.OUTBOX, owner,
            each.eventId(), each.messageType(), each.tenantId(), each.errorCode(), each.attemptCount(),
            each.parkedAt().toInstant()))));
        for (ConsumedSubscription subscription : consumed) {
            parked.getOrDefault(subscription.name(), List.of()).stream().limit(PAGE_SIZE)
                .forEach(each -> stopped.add(stopped(subscription, each)));
        }
        stopped.sort(Comparator.comparing(Stopped::since));
        return stopped;
    }

    /**
     * What a subscription has parked. Whoever can write to the broker can write anything there: a record that cannot be a
     * message of the subscription is told without a name, as one is that is no message at all.
     */
    private Stopped stopped(ConsumedSubscription subscription, ParkedEvent parked) {
        boolean message = subscription.eventType().equals(parked.eventType())
            && MESSAGE_ID.matcher(parked.eventId()).matches()
            && (parked.tenantId() == null || parked.tenantId() > 0);
        return new Stopped(Place.SUBSCRIPTION, subscription.pluginId(), message ? parked.eventId() : null,
            message ? parked.eventType() : null, message ? parked.tenantId() : null, reason(parked), attempts(parked),
            since(parked));
    }

    private static String reason(ParkedEvent parked) {
        return parked.errorCode() != null && REASON.matcher(parked.errorCode()).matches() ? parked.errorCode() : null;
    }

    private static int attempts(ParkedEvent parked) {
        return Math.max(0, parked.attempts());
    }

    /** When it was parked, as its record says, or the nearest moment that can be true: not after now, not before 1970. */
    private Instant since(ParkedEvent parked) {
        Instant now = clock.instant();
        Instant since = parked.parkedAt().toInstant();
        return since.isAfter(now) ? now : since.isBefore(Instant.EPOCH) ? Instant.EPOCH : since;
    }

    /** What each subscription has parked, without those of which this host cannot tell now. */
    private Map<String, List<ParkedEvent>> parked() {
        EventSubscriptionTransport broker = brokers.get();
        try {
            return broker == null ? Map.of() : broker.parked(Integer.MAX_VALUE);
        } catch (RuntimeException notKnown) {
            log.debug("event=message_view.parked_not_known", notKnown);
            return Map.of();
        }
    }

    /** Asks the broker, which answers while the outboxes are read. */
    private CompletableFuture<Map<String, Long>> counting(List<ConsumedSubscription> subscriptions) {
        EventSubscriptionTransport broker = brokers.get();
        if (broker == null || subscriptions.isEmpty()) {
            return CompletableFuture.completedFuture(Map.of());
        }
        try {
            return broker.unfinished(subscriptions).toCompletableFuture();
        } catch (RuntimeException notAsked) {
            return CompletableFuture.failedFuture(notAsked);
        }
    }

    /** What the broker has told by the time it has; nothing when it did not answer. */
    private static Map<String, Long> answered(CompletableFuture<Map<String, Long>> counting, long asked) {
        try {
            return counting.get(Math.max(0, COUNTING.toNanos() - (System.nanoTime() - asked)), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Map.of();
        } catch (ExecutionException | TimeoutException notTold) {
            log.debug("event=message_view.unfinished_not_known", notTold);
            return Map.of();
        }
    }

    private List<Subscriber> subscribers(StoredOutboxMessage message, Reading reading) {
        return plugins.get().descriptors().stream().flatMap(HostMessageView::taken)
            .filter(each -> each.subscription().eventType().equals(message.messageType())
                && each.subscription().command() == COMMAND.equals(message.messageKind()))
            .map(each -> each.subscription().command() ? provider(each.subscription(), message.eventId(), reading)
                : subscriber(each.subscription(), each.keepsRecords(), message.eventId(), reading))
            .sorted(Comparator.comparing(Subscriber::moduleId))
            .toList();
    }

    private Subscriber subscriber(ConsumedSubscription subscription, boolean keepsInbox, String messageId,
            Reading reading) {
        EventInboxStore inbox = keepsInbox ? inboxes.get() : null;
        Optional<Optional<OffsetDateTime>> read = inbox == null ? Optional.empty() : reading.of(subscription.pluginId(),
            () -> inbox.processedAt(subscription.pluginId(), subscription.handlerId(), messageId));
        return read.flatMap(Function.identity())
            .map(at -> new Subscriber(subscription.pluginId(), Handling.RECORDED, at.toInstant(), null, 0))
            .orElseGet(() -> withoutRecord(subscription, read.isPresent(), messageId));
    }

    private Subscriber provider(ConsumedSubscription subscription, String messageId, Reading reading) {
        OwnerCommandIdempotency records = commands.get();
        Optional<Optional<CommandRecord>> read = records == null ? Optional.empty() : reading.of(subscription.pluginId(),
            () -> records.find(subscription.pluginId(), subscription.handlerId(), messageId));
        return read.flatMap(Function.identity())
            .map(found -> new Subscriber(subscription.pluginId(), switch (found.state()) {
                case SUCCEEDED -> Handling.SUCCEEDED;
                case DUPLICATE -> Handling.DUPLICATE;
                case CONFLICT -> Handling.CONFLICT;
                case REJECTED -> Handling.REJECTED;
                case DISCARDED -> Handling.DISCARDED;
                default -> Handling.UNKNOWN;
            }, found.at().toInstant(), found.errorCode(), 0))
            .orElseGet(() -> withoutRecord(subscription, read.isPresent(), messageId));
    }

    /** A module without a record of a message has parked it, or has done nothing with it yet. */
    private Subscriber withoutRecord(ConsumedSubscription subscription, boolean recordsRead, String messageId) {
        EventSubscriptionTransport broker = brokers.get();
        Handling otherwise = recordsRead && broker != null ? Handling.NONE : Handling.UNKNOWN;
        try {
            return (broker == null ? Optional.<ParkedEvent>empty() : broker.parkedEvent(subscription, messageId))
                .map(parked -> new Subscriber(subscription.pluginId(), Handling.PARKED, since(parked), reason(parked),
                    attempts(parked)))
                .orElseGet(() -> new Subscriber(subscription.pluginId(), otherwise, null, null, 0));
        } catch (RuntimeException notKnown) {
            log.debug("event=message_view.parked_not_known subscription={}", subscription.name(), notKnown);
            return new Subscriber(subscription.pluginId(), Handling.UNKNOWN, null, null, 0);
        }
    }

    /**
     * The payload with a gap for each value that must not be shown; one gap for a payload that this host cannot tell the
     * schema of.
     */
    private List<Part> parts(StoredOutboxMessage message, String payload) {
        List<Part> nothing = List.of(new Part(null, SCHEMA_UNKNOWN));
        boolean command = COMMAND.equals(message.messageKind());
        Optional<PluginRuntimeManager.DeclaredSchema> declared =
            plugins.get().declaredSchema(message.messageType(), command)
                .filter(schema -> command || schema.pluginId().equals(message.producerPluginId()));
        if (declared.isEmpty() || !SemVer.isVersion(message.schemaVersion())) {
            return nothing;
        }
        String latest = declared.get().schemaRef();
        String reference = latest.substring(0, latest.lastIndexOf('/') + 1) + message.schemaVersion();
        ClassLoader classes = declared.get().classes();
        try {
            Optional<JsonNode> schema = PayloadSchemas.document(classes, reference);
            JsonNode written = MessagePayloads.tree(payload);
            // A command's row holds its key and who sent it beside the request, which is all the schema describes.
            JsonNode value = command ? written.get(CommandMessages.PAYLOAD) : written;
            Map<String, Optional<JsonNode>> referred = new HashMap<>();
            return schema.isEmpty() || value == null ? nothing : MaskedPayload.of(value, schema.get(),
                other -> referred.computeIfAbsent(other, name -> PayloadSchemas.document(classes, name)));
        } catch (JacksonException | IllegalArgumentException | UncheckedIOException unreadable) {
            log.warn("event=message_view.schema_unreadable type={} version={} failure={}", message.messageType(),
                message.schemaVersion(), unreadable.getClass().getSimpleName());
            return nothing;
        }
    }

    private static Message message(StoredOutboxMessage stored) {
        Status status = STATUSES.entrySet().stream().filter(each -> each.getValue().contains(stored.status()))
            .map(Map.Entry::getKey).findFirst().orElseThrow();
        boolean stopped = status == Status.PARKED || status == Status.DISCARDED;
        return new Message(stored.eventId(), COMMAND.equals(stored.messageKind()) ? Kind.COMMAND : Kind.EVENT,
            stored.messageType(), stored.producerPluginId(), stored.tenantId(), stored.createdAt().toInstant(), status,
            stored.publishedAt() == null ? null : stored.publishedAt().toInstant(),
            stopped ? stored.availableAt().toInstant() : null, stored.attemptCount(), stored.errorCode(),
            traceId(stored.traceparent()));
    }

    private static String traceId(String traceparent) {
        Matcher trace = TRACEPARENT.matcher(traceparent == null ? "" : traceparent);
        return trace.matches() ? trace.group(1) : null;
    }

    /** What one look reads of the owners' tables: each in a read-only unit of work of its owner, within one time for all. */
    private final class Reading {

        private final long until = System.nanoTime() + READING.toNanos();
        /** Why the tables of an owner could not be read, the last one of several; {@code null} while all could. */
        private PersistenceCapabilityException unread;

        /**
         * Reads an owner's tables.
         *
         * @return what was read, or empty when the tables of this owner cannot be read, whatever the time
         * @throws PersistenceCapabilityException when the database is out of reach or too slow. One table that is locked
         *     while it is changed is enough: it uses up the time the others would have
         */
        <T> Optional<T> of(String ownerId, Supplier<T> work) {
            try {
                Duration left = Duration.ofNanos(until - System.nanoTime());
                if (left.isZero() || left.isNegative()) {
                    throw new PersistenceCapabilityException(PersistenceCapabilityException.Code.TIMEOUT,
                        Map.of("owner", ownerId));
                }
                return Optional.of(owners.get().readOnly(ownerId, left, work));
            } catch (RuntimeException failure) {
                PersistenceCapabilityException.Code code = failure instanceof PersistenceCapabilityException known
                    ? known.code() : PersistenceCapabilityException.Code.FAILURE;
                // The statement, which names tables, stays in the log; the module gets the code and the owner.
                log.warn("event=message_view.not_read owner={} code={}", ownerId, code.wireCode(), failure);
                PersistenceCapabilityException told =
                    new PersistenceCapabilityException(code, Map.of("owner", ownerId));
                if (code.category() != ErrorCategory.INTERNAL) {
                    throw told;
                }
                unread = told;
                return Optional.empty();
            }
        }
    }

    /**
     * What a module takes.
     *
     * @param subscription the subscription, or the command it carries out
     * @param keepsRecords whether it records what it did with each message
     */
    private record Taken(ConsumedSubscription subscription, boolean keepsRecords) {
    }

    /** A message with its payload, as its outbox holds them. */
    private record Written(StoredOutboxMessage message, String payload) {

        /** Names no value: a payload is written to no log (root BRX-RS-HOST-025). */
        @Override
        public String toString() {
            return "Written[" + message.eventId() + "]";
        }
    }

    /** What an outbox holds. */
    private record Outbox(OutboxBacklogSnapshot backlog, List<ParkedOutboxMessage> parked,
            List<StoredOutboxMessage> messages) {
    }

    /** A page of messages, and where the next one goes on. */
    private record Page(List<Message> messages, String older) {
    }
}
