/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.kafka;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.CreateTopicsOptions;
import org.apache.kafka.clients.admin.CreateTopicsResult;
import org.apache.kafka.clients.admin.DescribeAclsOptions;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.apache.kafka.clients.admin.ListConsumerGroupOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.ListTopicsOptions;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.acl.AccessControlEntryFilter;
import org.apache.kafka.common.acl.AclBindingFilter;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.SecurityDisabledException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.errors.UnknownMemberIdException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePatternFilter;
import org.apache.kafka.common.resource.ResourceType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.runtime.orchestrator.event.ConsumedSubscription;

/**
 * The broker as the event bus sees it: whether it can be reached, and the topics the declared events need
 * (Kafka design §4.3, §4.4, D18, D21).
 * <p>Reachability is probed with the cluster metadata and trusted for a few seconds, so the relays that ask
 * on every pass do not each go to the broker. Topics are created from the manifests: an event topic per
 * event type with the configured partitions and retention, and a compacted parking topic per subscription,
 * so a parked event stays until it is released. The broker's own automatic topic creation stays off, so a
 * misspelt topic never appears by itself.</p>
 * <p>An event or command topic that already exists keeps its partitions: raising them moves keys to other
 * partitions. Under the production profile one with fewer than {@link KafkaClientSettings#PRODUCTION_PARTITIONS} is
 * refused ({@link KafkaTopicPartitionsException}) until it has more; elsewhere one with fewer than the configured
 * partitions is only reported (standard-link plan point 5).</p>
 * <p>Under the production profile the brokers also have to control access to their topics, which they do with an
 * authorizer. Without one nothing is prepared, and so nothing is sent or consumed, until they have one (standard-link
 * plan item 8 of 22).</p>
 */
public final class KafkaEventBroker implements AutoCloseable {

    /** How long a reachability probe may take. */
    static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);
    /** How long to wait before asking again for a topic that a broker does not know yet. */
    private static final Duration ASK_AGAIN = Duration.ofMillis(100);

    private static final Logger log = LoggerFactory.getLogger(KafkaEventBroker.class);

    private final Admin admin;
    private final KafkaEventTopics topics;
    private final KafkaEventSettings settings;
    private final Clock clock;
    private final boolean production;
    private final Set<String> ensured = ConcurrentHashMap.newKeySet();
    private final Set<String> reported = ConcurrentHashMap.newKeySet();
    private volatile boolean accessControlled;
    private Instant probedAt;
    private Boolean reachable;

    /**
     * Creates the broker view.
     *
     * @param admin the broker's admin client; closed with this view
     * @param topics resource names
     * @param settings partitions, replicas, retention and timeouts
     * @param clock probe clock
     */
    public KafkaEventBroker(Admin admin, KafkaEventTopics topics, KafkaEventSettings settings, Clock clock) {
        this(admin, topics, settings, false, clock);
    }

    /**
     * Creates the broker view of a host that may run the production profile.
     *
     * @param admin the broker's admin client; closed with this view
     * @param topics resource names
     * @param settings partitions, replicas, retention and timeouts
     * @param production whether the brokers have to meet the production profile's requirements
     * @param clock probe clock
     */
    public KafkaEventBroker(Admin admin, KafkaEventTopics topics, KafkaEventSettings settings, boolean production,
            Clock clock) {
        this.admin = Objects.requireNonNull(admin, "admin must not be null");
        this.topics = Objects.requireNonNull(topics, "topics must not be null");
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.production = production;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Whether the broker answers with its cluster metadata. The answer is trusted for
     * {@link KafkaEventSettings#readyCacheTtl()}.
     *
     * @return reachability
     */
    public synchronized boolean reachable() {
        Instant now = clock.instant();
        if (probedAt != null && now.isBefore(probedAt.plus(settings.readyCacheTtl()))) {
            return reachable;
        }
        boolean answered;
        try {
            answered = !admin.describeCluster(new DescribeClusterOptions().timeoutMs((int) PROBE_TIMEOUT.toMillis()))
                .nodes().get(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).isEmpty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            answered = false;
        } catch (ExecutionException | TimeoutException | KafkaException unreachable) {
            answered = false;
        }
        if (reachable == null || reachable != answered) {
            log.info("event=kafka.broker_reachability reachable={}", answered);
        }
        reachable = answered;
        probedAt = now;
        if (answered && production && !accessControlled) {
            lookForAccessControl();
        }
        return answered;
    }

    /**
     * Whether an outbox may hand its messages over: the brokers can be reached and, under the production profile,
     * control access to their topics. The brokers are asked as often as for {@link #reachable}, which a subscription
     * goes by: that one goes on trying, and says why it is not consumed.
     *
     * @return whether messages may be sent
     */
    public synchronized boolean takesMessages() {
        return reachable() && (!production || accessControlled);
    }

    /**
     * Creates the topics of these event types that do not exist yet.
     *
     * @param eventTypes event types
     * @throws IllegalStateException when the broker cannot create them now
     */
    public void ensureEventTopics(Collection<String> eventTypes) {
        ensureMessageTopics(eventTypes.stream().map(topics::eventTopic).toList());
    }

    /**
     * Makes sure every command type has its topic (Kafka design §14 K22), as event types have theirs.
     *
     * @param commandTypes the command types
     */
    public void ensureCommandTopics(Collection<String> commandTypes) {
        ensureMessageTopics(commandTypes.stream().map(topics::commandTopic).toList());
    }

    private void ensureMessageTopics(Collection<String> names) {
        Map<String, NewTopic> wanted = new TreeMap<>();
        for (String name : names) {
            wanted.put(name, new NewTopic(name, settings.partitions(), settings.replicationFactor())
                .configs(Map.of(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(settings.retention().toMillis()),
                    TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, String.valueOf(settings.minInsyncReplicas()))));
        }
        ensure(wanted, true);
    }

    /**
     * Creates the parking topics of these subscriptions that do not exist yet: one partition, compacted.
     *
     * @param subscriptions subscriptions
     * @throws IllegalStateException when the broker cannot create them now
     */
    public void ensureParkingTopics(Collection<ConsumedSubscription> subscriptions) {
        Map<String, NewTopic> wanted = new TreeMap<>();
        for (ConsumedSubscription subscription : subscriptions) {
            String name = topics.parkingTopic(subscription);
            wanted.put(name, new NewTopic(name, 1, settings.replicationFactor())
                .configs(Map.of(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_COMPACT,
                    TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, String.valueOf(settings.minInsyncReplicas()))));
        }
        ensure(wanted, false);
    }

    /**
     * Gives every consumer group that has no committed position its start (Kafka design D32, §14 K15); a group with a
     * position keeps it.
     * <p>A subscription registered for the first time, or renamed, receives what is published from
     * {@code registeredAt} on, not the history the topic still retains. One that was registered before goes on with the
     * oldest record the topic retains, and its inbox skips what it has handled and what an operator discarded: the
     * broker forgets the position of a group that nobody consumed for its {@code offsets.retention.minutes}, seven days
     * by default, and what waited for the subscription meanwhile must not be lost. Its parking topic tells the two
     * apart. It does not expire, so create it after its group has its start.</p>
     *
     * @param subscriptions the subscriptions, whose parking topics exist only if they were registered before
     * @param registeredAt when the new ones were registered
     * @throws IllegalStateException when the broker does not give one its start now, or does not say whether it was
     *     registered before
     */
    public void startGroups(Collection<ConsumedSubscription> subscriptions, Instant registeredAt) {
        long timeout = settings.readyCacheTtl().plusSeconds(10).toMillis();
        try {
            for (ConsumedSubscription subscription : subscriptions) {
                String group = topics.consumerGroup(subscription);
                String name = topics.topicOf(subscription);
                // Before the position: whoever has created the parking topic had given the group its start by then.
                boolean registeredBefore = parkingTopicExists(topics.parkingTopic(subscription), timeout);
                Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata().get(timeout, TimeUnit.MILLISECONDS);
                if (committed.values().stream().anyMatch(Objects::nonNull)) {
                    continue;
                }
                TopicDescription topic = onceKnown(timeout, () -> admin.describeTopics(List.of(name)).allTopicNames())
                    .get(name);
                Map<TopicPartition, OffsetSpec> wanted = new HashMap<>();
                Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
                for (TopicPartitionInfo partition : topic.partitions()) {
                    TopicPartition id = new TopicPartition(name, partition.partition());
                    wanted.put(id, registeredBefore ? OffsetSpec.earliest()
                        : OffsetSpec.forTimestamp(registeredAt.toEpochMilli()));
                    latest.put(id, OffsetSpec.latest());
                }
                // The end first: a partition with no record at or after the time yet starts there, and a record that
                // becomes visible between the two queries is not skipped.
                Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> ends = admin.listOffsets(latest).all()
                    .get(timeout, TimeUnit.MILLISECONDS);
                Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> found = admin.listOffsets(wanted).all()
                    .get(timeout, TimeUnit.MILLISECONDS);
                Map<TopicPartition, OffsetAndMetadata> start = new HashMap<>();
                found.forEach((partition, info) -> start.put(partition, new OffsetAndMetadata(info.offset() >= 0
                    ? Math.min(info.offset(), ends.get(partition).offset())
                    : ends.get(partition).offset())));
                try {
                    onceKnown(timeout, () -> admin.alterConsumerGroupOffsets(group, start).all());
                } catch (ExecutionException failure) {
                    if (failure.getCause() instanceof UnknownMemberIdException) {
                        // The group has members by now: another host was quicker, and gave it its start before it joined.
                        continue;
                    }
                    throw failure;
                }
                List<Long> offsets = start.values().stream().map(OffsetAndMetadata::offset).toList();
                if (registeredBefore) {
                    log.warn("event=kafka.group_position_lost group={} topic={} offsets={}", group, name, offsets);
                } else {
                    log.info("event=kafka.group_started group={} topic={} registered_at={} offsets={}", group, name,
                        registeredAt, offsets);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while placing the new consumer groups", interrupted);
        } catch (ExecutionException | TimeoutException | KafkaException failure) {
            throw new IllegalStateException("The consumer groups " + subscriptions.stream()
                .map(subscription -> topics.consumerGroup(subscription) + " of " + topics.topicOf(subscription)).toList()
                + " could not be placed", failure);
        }
    }

    /**
     * Asks where the partitions of a topic end now. Nobody waits here for the answer, which comes, or fails, within the
     * admin timeout.
     *
     * @param topic the topic
     * @return the offset after each partition's last record
     */
    CompletionStage<Map<TopicPartition, Long>> ends(String topic) {
        return offsets(topic, OffsetSpec.latest(), settings.adminTimeout());
    }

    private CompletionStage<Map<TopicPartition, Long>> offsets(String topic, OffsetSpec where, Duration within) {
        int timeout = (int) within.toMillis();
        return admin.describeTopics(List.of(topic), new DescribeTopicsOptions().timeoutMs(timeout)).allTopicNames()
            .toCompletionStage()
            .thenCompose(described -> {
                Map<TopicPartition, OffsetSpec> wanted = new HashMap<>();
                described.get(topic).partitions().forEach(partition ->
                    wanted.put(new TopicPartition(topic, partition.partition()), where));
                return admin.listOffsets(wanted, new ListOffsetsOptions().timeoutMs(timeout)).all().toCompletionStage();
            })
            .thenApply(found -> {
                Map<TopicPartition, Long> offsets = new HashMap<>();
                found.forEach((partition, info) -> offsets.put(partition, info.offset()));
                return offsets;
            });
    }

    /**
     * Counts what a subscription's consumer group has not finished: from where it stands in each partition to the
     * partition's end. It asks as an operator's tool does, joins no group and moves none. Nobody waits here for the
     * answer.
     * <p>A group stands at the first record it has not finished, so records it finished after that one are counted too.
     * A partition where it has no position yet is read from its oldest record, as a consumer does.</p>
     *
     * @param subscription the subscription
     * @return the number, at most; empty when the group has no position at all, since then nobody knows where it starts
     */
    CompletionStage<Optional<Long>> unfinished(ConsumedSubscription subscription) {
        String topic = topics.topicOf(subscription);
        // The positions first: what is sent and finished between two answers then counts, instead of making up for others.
        return admin.listConsumerGroupOffsets(topics.consumerGroup(subscription),
                new ListConsumerGroupOffsetsOptions().timeoutMs((int) PROBE_TIMEOUT.toMillis()))
            .partitionsToOffsetAndMetadata().toCompletionStage()
            .thenCompose(positions -> positions.values().stream().allMatch(Objects::isNull)
                ? CompletableFuture.completedFuture(Optional.<Long>empty())
                : offsets(topic, OffsetSpec.earliest(), PROBE_TIMEOUT)
                    .thenCombine(offsets(topic, OffsetSpec.latest(), PROBE_TIMEOUT),
                        (oldest, ends) -> Optional.of(ends.entrySet().stream()
                            .mapToLong(end -> {
                                OffsetAndMetadata position = positions.get(end.getKey());
                                long from = Math.max(oldest.getOrDefault(end.getKey(), 0L),
                                    position == null ? 0 : position.offset());
                                return Math.max(0, end.getValue() - from);
                            })
                            .sum())));
    }

    /**
     * Forgets the last reachability answer, so the next {@link #reachable()} asks the broker again; the
     * transport calls it when a send it waits for times out or the connection fails.
     */
    public synchronized void suspect() {
        probedAt = null;
    }

    @Override
    public void close() {
        admin.close(Duration.ofSeconds(5));
    }

    /**
     * Asks for what needs a topic that exists, and asks again while a broker does not know the topic yet: after one is
     * created it can take seconds until all of them do ({@link Admin#createTopics(Collection)}).
     */
    private static <T> T onceKnown(long timeout, Supplier<KafkaFuture<T>> question)
            throws InterruptedException, ExecutionException, TimeoutException {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        while (true) {
            try {
                return question.get().get(timeout, TimeUnit.MILLISECONDS);
            } catch (ExecutionException failure) {
                if (!(failure.getCause() instanceof UnknownTopicOrPartitionException) || System.nanoTime() >= until) {
                    throw failure;
                }
                Thread.sleep(ASK_AGAIN.toMillis());
            }
        }
    }

    /**
     * Whether a parking topic exists. One the host may not see fails here, where a listing leaves it out without a word, and
     * is named: Kafka does not say which topic it refuses.
     */
    private boolean parkingTopicExists(String topic, long timeout) throws InterruptedException {
        try {
            admin.describeTopics(List.of(topic)).allTopicNames().get(timeout, TimeUnit.MILLISECONDS);
            return true;
        } catch (ExecutionException | TimeoutException failure) {
            if (failure.getCause() instanceof UnknownTopicOrPartitionException) {
                return false;
            }
            throw new IllegalStateException("Kafka does not say whether the parking topic " + topic + " exists, and so whether"
                + " its subscription is new", failure);
        }
    }

    private Set<String> topicNames(long timeout) throws InterruptedException, ExecutionException, TimeoutException {
        return admin.listTopics(new ListTopicsOptions().timeoutMs((int) timeout)).names()
            .get(timeout, TimeUnit.MILLISECONDS);
    }

    private void ensure(Map<String, NewTopic> wanted, boolean messageTopics) {
        wanted.keySet().removeIf(ensured::contains);
        if (wanted.isEmpty()) {
            return;
        }
        long timeout = settings.adminTimeout().toMillis();
        try {
            if (production && !accessControlled) {
                requireAccessControl(timeout);
            }
            Set<String> existing = topicNames(timeout);
            if (messageTopics) {
                checkPartitions(wanted.keySet().stream().filter(existing::contains).toList(), timeout);
            }
            List<NewTopic> missing = wanted.values().stream().filter(topic -> !existing.contains(topic.name())).toList();
            if (!missing.isEmpty()) {
                CreateTopicsResult created = admin.createTopics(missing, new CreateTopicsOptions().timeoutMs((int) timeout));
                List<String> madeMeanwhile = new ArrayList<>();
                for (NewTopic topic : missing) {
                    try {
                        created.values().get(topic.name()).get(timeout, TimeUnit.MILLISECONDS);
                    } catch (ExecutionException failure) {
                        if (!(failure.getCause() instanceof TopicExistsException)) {
                            throw new IllegalStateException("Kafka topic " + topic.name() + " could not be created",
                                failure.getCause());
                        }
                        madeMeanwhile.add(topic.name());
                    }
                }
                if (messageTopics) {
                    // Somebody made them after the list was drawn up, or the broker did not list them yet.
                    checkPartitions(madeMeanwhile, timeout);
                }
                log.info("event=kafka.topics_created topics={}", missing.stream().map(NewTopic::name).toList());
            }
            ensured.addAll(wanted.keySet());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while preparing Kafka topics " + wanted.keySet(), interrupted);
        } catch (ExecutionException | TimeoutException | KafkaException failure) {
            Throwable cause = failure instanceof ExecutionException && failure.getCause() != null ? failure.getCause() : failure;
            throw new IllegalStateException("Kafka topics " + wanted.keySet() + " could not be prepared", cause);
        }
    }

    /** Leaves what it finds to the log and to whoever prepares a topic; the next probe looks again. */
    private void lookForAccessControl() {
        try {
            requireAccessControl(PROBE_TIMEOUT.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | IllegalStateException | KafkaException notYet) {
            log.debug("event=kafka.access_control_unknown", notYet);
        }
    }

    /**
     * Refuses brokers without an authorizer: there the client certificates say who somebody is, and everybody may do
     * everything. Brokers that answer the question, or refuse this client the answer, have one.
     */
    private void requireAccessControl(long timeout) throws InterruptedException, ExecutionException, TimeoutException {
        AclBindingFilter clusterRights = new AclBindingFilter(
            new ResourcePatternFilter(ResourceType.CLUSTER, null, PatternType.ANY), AccessControlEntryFilter.ANY);
        try {
            admin.describeAcls(clusterRights, new DescribeAclsOptions().timeoutMs((int) timeout)).values()
                .get(timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof SecurityDisabledException) {
                if (reported.add("no authorizer")) {
                    log.error("event=kafka.access_control_missing");
                }
                throw new IllegalStateException("The production profile needs Kafka brokers that control access to their"
                    + " topics, and these have no authorizer. Nothing is sent or consumed until they have one"
                    + " (authorizer.class.name) and the host's certificate has its rights: see Rights at the Brokers in"
                    + " the deployment guide. The hosts then go on by themselves", failure.getCause());
            }
            if (!(failure.getCause() instanceof AuthorizationException)) {
                throw failure;
            }
        }
        accessControlled = true;
    }

    /**
     * Checks the partitions of event and command topics that already exist: under the production profile one with
     * fewer than the required partitions is refused, and anywhere one with fewer than the configured partitions is
     * reported once.
     */
    private void checkPartitions(List<String> names, long timeout)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (names.isEmpty()) {
            return;
        }
        Map<String, TopicDescription> described = onceKnown(timeout, () -> admin.describeTopics(names).allTopicNames());
        int minimumPartitions = production ? KafkaClientSettings.PRODUCTION_PARTITIONS : 0;
        List<String> tooFew = new ArrayList<>();
        for (String name : names) {
            int partitions = described.get(name).partitions().size();
            if (partitions < minimumPartitions) {
                tooFew.add(name + " (" + partitions + ")");
            } else if (partitions < settings.partitions() && reported.add(name)) {
                log.warn("event=kafka.topic_partitions_below_setting topic={} partitions={} configured={}", name,
                    partitions, settings.partitions());
            }
        }
        if (!tooFew.isEmpty()) {
            String message = "The production profile needs at least " + minimumPartitions + " partitions in each event"
                + " and command topic; these have fewer: " + tooFew + ". Nothing is sent to them or consumed from them"
                + " until they have more. Raising the partitions moves keys to other partitions, so raise them only"
                + " while nothing of the topic is waiting: let the subscriptions consume what it holds first, for"
                + " example with the hosts of the previous version, then raise them (kafka-topics --alter --partitions "
                + minimumPartitions + "). The hosts go on by themselves (standard-link plan point 5).";
            if (reported.add(String.join(",", tooFew))) {
                log.error("event=kafka.topic_partitions_refused topics={} required={}", tooFew, minimumPartitions);
            }
            throw new KafkaTopicPartitionsException(message);
        }
    }
}
