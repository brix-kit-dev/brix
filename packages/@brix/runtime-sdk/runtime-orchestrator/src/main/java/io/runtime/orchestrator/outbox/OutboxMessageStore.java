/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.outbox;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Broker-neutral L2B port for claiming and finalizing canonical outbox records.
 *
 * <p>Implementations are custodian adapters for Data Owner outbox tables. They
 * must not read Owner business tables and must enforce ownership of an active
 * claim when finalizing, retrying, or parking a message.</p>
 *
 * <p>The {@code relayOwner} argument identifies one claim: the relay passes a token of its own for every
 * claim ({@code <relay>:<uuid>}), so a relay finalizes only what it claimed with it, and several relays
 * may share one outbox.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public interface OutboxMessageStore {

    /**
     * Atomically claims due messages: what has been due longest first, and what came due together in the order the
     * outbox recorded it. A message that waited or is retried goes behind the messages already due, so it does not keep
     * them from their turn (standard-link plan §10.28, D87).
     * <p>A message whose type and partition key have an earlier message that waits for its retry or is in flight is not
     * claimed: it stays behind that message, so the events of one type and key leave in their order (root
     * BRX-RS-MESSAGE-027). The same goes for a message due before an earlier one of its type and key: it follows once
     * that one has left. Other due messages of one type and key are claimed together, in order. This holds when several
     * relays claim from the same outbox at once.</p>
     *
     * <p>No order is promised across types, so a type that cannot be sent holds back no other, not even one of the same
     * key. Messages of a left-out type stay pending and take no place in the batch (standard-link plan §10.28).</p>
     *
     * @param relayOwner the claim token of this claim
     * @param now claim timestamp
     * @param leaseDuration lease duration
     * @param batchSize maximum number of messages
     * @param leftOutTypes message types not to claim
     * @return claimed messages
     */
    List<CanonicalOutboxMessage> claimDue(
            String relayOwner,
            OffsetDateTime now,
            Duration leaseDuration,
            int batchSize,
            Set<String> leftOutTypes);

    /**
     * Claims due messages of one type, by the rules of {@link #claimDue}: the relay tries a type that the transport
     * refused by itself, or its backlog would take the places of the others (point 7a of the 22, §10.341).
     *
     * @param relayOwner the claim token of this claim
     * @param now claim timestamp
     * @param leaseDuration lease duration
     * @param batchSize maximum number of messages
     * @param messageType the only message type to claim
     * @return claimed messages
     */
    List<CanonicalOutboxMessage> claimDueOf(
            String relayOwner,
            OffsetDateTime now,
            Duration leaseDuration,
            int batchSize,
            String messageType);

    /**
     * Marks a claimed message as published.
     *
     * @param relayOwner the claim token the message was claimed under
     * @param messageId canonical message id
     * @param publishedAt publish timestamp
     */
    void markPublished(String relayOwner, String messageId, OffsetDateTime publishedAt);

    /**
     * Releases a claimed message for a future retry.
     *
     * @param relayOwner the claim token the message was claimed under
     * @param messageId canonical message id
     * @param availableAt next retry timestamp
     * @param errorCode stable error code
     */
    void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode);

    /**
     * Hands a claimed message back untried, because an earlier message of its type and partition key failed in the
     * same pass: it waits for that message. The claim's attempt is not counted.
     *
     * @param relayOwner the claim token the message was claimed under
     * @param messageId canonical message id
     */
    void releaseUntried(String relayOwner, String messageId);

    /**
     * Hands a claimed message back without counting the attempt, to be tried again at {@code availableAt}, because
     * the receiving side could not take it now, for example a subscriber whose database is down (Kafka design §14
     * K11). Later messages of its type and partition key wait for it, as for a retry.
     *
     * @param relayOwner the claim token the message was claimed under
     * @param messageId canonical message id
     * @param availableAt when to try again
     * @param errorCode why it waits
     */
    void releaseWaiting(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode);

    /**
     * Parks a claimed message after retry exhaustion or permanent failure.
     *
     * @param relayOwner the claim token the message was claimed under
     * @param messageId canonical message id
     * @param errorCode stable error code
     * @param parkedAt parking timestamp
     */
    void park(String relayOwner, String messageId, String errorCode, OffsetDateTime parkedAt);

    /**
     * Reads low-cardinality backlog state for metrics and readiness.
     *
     * @param now observation timestamp
     * @return backlog snapshot
     */
    OutboxBacklogSnapshot readBacklog(OffsetDateTime now);

    /**
     * Lists parked messages, the earliest parked first, without their payloads.
     *
     * @param limit maximum number of messages
     * @return parked messages
     */
    List<ParkedOutboxMessage> listParked(int limit);

    /**
     * Makes a parked message due again with a fresh attempt budget. Its event id does not change, so a
     * subscriber that had already committed it skips it through its inbox.
     *
     * @param eventId event id of the parked message
     * @param now replay timestamp
     * @return whether a parked message with that event id was found
     */
    boolean replayParked(String eventId, OffsetDateTime now);

    /**
     * Returns where the message with this event id stands (Kafka design §14 K14, K16).
     *
     * @param eventId the event or command id
     * @return its status and publication time, or empty when the outbox does not hold it
     */
    Optional<OutboxMessageState> find(String eventId);

    /**
     * Returns the plugin whose messages the outbox holds.
     *
     * @return the owner's plugin id
     */
    String ownerId();

    /**
     * Lists messages, the last written first, without their payloads and partition keys, for the operational message
     * view (root BRX-RS-HOST-025). It goes by the numbers the database gave them, which are unique and have an index;
     * times are neither, and two transactions that write at the same moment may get theirs in another order.
     *
     * @param search which messages
     * @param limit maximum number of messages
     * @return the messages
     */
    List<StoredOutboxMessage> latest(OutboxSearch search, int limit);

    /**
     * Reads the payload of the message with this event id, for the operational message view, which leaves out what must
     * not be shown (root BRX-RS-HOST-025).
     *
     * @param eventId the event or command id
     * @return its JSON as the outbox holds it, or empty when the outbox does not hold the message
     */
    Optional<String> payload(String eventId);

    /**
     * Discards a parked message: it stays as DISCARDED until the retention removes it, and is never sent (D33).
     *
     * @param eventId the parked message's event id
     * @param now discard time
     * @return whether a parked message was discarded
     */
    boolean discardParked(String eventId, OffsetDateTime now);

    /**
     * Makes a published message due again, with its event id and a fresh attempt budget, for example after the broker
     * lost it or for a subscription that started later (Kafka design §9, D32, D34, §14 K16). The subscribers' inboxes
     * skip it where it already arrived, as long as it was published within the outbox retention.
     *
     * @param eventId the published message's event id
     * @param now republish time
     * @param publishedSince the message must have been published at or after this
     * @return whether a published message was made due again
     */
    boolean republish(String eventId, OffsetDateTime now, OffsetDateTime publishedSince);

    /**
     * Deletes published and discarded messages older than the cutoff (root BRX-RS-MESSAGE-026; Kafka design D34).
     *
     * @param before messages published or discarded before this go
     * @param limit at most this many
     * @return how many were deleted
     */
    int purge(OffsetDateTime before, int limit);
}
