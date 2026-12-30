/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.orchestrator.event.conformance;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.runtime.orchestrator.command.CommandDelivery;
import io.runtime.orchestrator.command.CommandMetrics;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.command.CommandRecord;
import io.runtime.orchestrator.command.CommandStatuses;
import io.runtime.orchestrator.command.OwnerCommandIdempotency;
import io.runtime.orchestrator.event.EventInboxStore;
import io.runtime.orchestrator.outbox.CanonicalOutboxMessage;
import io.runtime.orchestrator.outbox.OutboxBacklogSnapshot;
import io.runtime.orchestrator.outbox.OutboxMessageState;
import io.runtime.orchestrator.outbox.OutboxMessageStore;
import io.runtime.orchestrator.outbox.OutboxSearch;
import io.runtime.orchestrator.outbox.ParkedOutboxMessage;
import io.runtime.orchestrator.outbox.StoredOutboxMessage;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.tracing.MessageTracing;

/**
 * The runtime's stores as a test writes them: it overrides what it uses, and every other call fails it, so that nothing
 * passes on a store that silently does nothing (convergence list 45x-7).
 */
public final class TestStores {

    private TestStores() {
    }

    private static UnsupportedOperationException unused() {
        return new UnsupportedOperationException("the test's store does not do this");
    }

    /** An owner's outbox. */
    public interface Outbox extends OutboxMessageStore {

        @Override
        default List<CanonicalOutboxMessage> claimDue(String relayOwner, OffsetDateTime now, Duration leaseDuration,
                int batchSize, Set<String> leftOutTypes) {
            throw unused();
        }

        @Override
        default List<CanonicalOutboxMessage> claimDueOf(String relayOwner, OffsetDateTime now, Duration leaseDuration,
                int batchSize, String messageType) {
            throw unused();
        }

        @Override
        default void markPublished(String relayOwner, String messageId, OffsetDateTime publishedAt) {
            throw unused();
        }

        @Override
        default void releaseForRetry(String relayOwner, String messageId, OffsetDateTime availableAt,
            String errorCode) {
            throw unused();
        }

        @Override
        default void releaseUntried(String relayOwner, String messageId) {
            throw unused();
        }

        @Override
        default void releaseWaiting(String relayOwner, String messageId, OffsetDateTime availableAt, String errorCode) {
            throw unused();
        }

        @Override
        default void park(String relayOwner, String messageId, String errorCode, OffsetDateTime parkedAt) {
            throw unused();
        }

        @Override
        default OutboxBacklogSnapshot readBacklog(OffsetDateTime now) {
            throw unused();
        }

        @Override
        default List<ParkedOutboxMessage> listParked(int limit) {
            throw unused();
        }

        @Override
        default boolean replayParked(String eventId, OffsetDateTime now) {
            throw unused();
        }

        @Override
        default Optional<OutboxMessageState> find(String eventId) {
            throw unused();
        }

        @Override
        default String ownerId() {
            throw unused();
        }

        @Override
        default List<StoredOutboxMessage> latest(OutboxSearch search, int limit) {
            throw unused();
        }

        @Override
        default Optional<String> payload(String eventId) {
            throw unused();
        }

        @Override
        default boolean discardParked(String eventId, OffsetDateTime now) {
            throw unused();
        }

        @Override
        default boolean republish(String eventId, OffsetDateTime now, OffsetDateTime publishedSince) {
            throw unused();
        }

        @Override
        default int purge(OffsetDateTime before, int limit) {
            throw unused();
        }
    }

    /** The owners' inboxes, of which the retention cleans none. */
    @FunctionalInterface
    public interface Inbox extends EventInboxStore {

        @Override
        default Optional<OffsetDateTime> processedAt(String ownerId, String handlerId, String eventId) {
            throw unused();
        }

        @Override
        default List<String> tables() {
            throw unused();
        }

        @Override
        default int purge(String table, OffsetDateTime processedBefore, int limit) {
            throw unused();
        }
    }

    /** The providers' command records. */
    public interface Commands extends OwnerCommandIdempotency {

        @Override
        default boolean reserve(String ownerId, String handlerId, CanonicalOutboxMessage message,
            String idempotencyScope,
                String idempotencyKey, String fingerprint) {
            throw unused();
        }

        @Override
        default Optional<Holder> holder(String ownerId, String handlerId, String idempotencyScope,
                String idempotencyKey) {
            throw unused();
        }

        @Override
        default void recordOutcome(String ownerId, String handlerId, CommandRecord outcome) {
            throw unused();
        }

        @Override
        default Optional<CommandRecord> find(String ownerId, String handlerId, String commandId) {
            throw unused();
        }

        @Override
        default List<String> tables() {
            throw unused();
        }

        @Override
        default int purge(String table, OffsetDateTime createdBefore, int limit) {
            throw unused();
        }
    }

    /** The command side of a delivery core on a host whose plugins provide no command. */
    public static CommandDelivery noCommands() {
        Providers none = new Providers() {
            @Override
            public boolean ready() {
                return true;
            }

            @Override
            public Optional<PluginRuntimeManager.CommandProvider> providerOf(String commandType) {
                return Optional.empty();
            }

            @Override
            public List<PluginRuntimeManager.CommandProvider> providers() {
                return List.of();
            }

            @Override
            public Optional<PluginRuntimeDescriptor.ConsumedCommand> consumed(String pluginId, String commandType) {
                return Optional.empty();
            }
        };
        return new CommandDelivery(none, OwnerPersistenceProvider.none(), (Inbox) (owner, handlerId, message) -> {
            throw unused();
        }, new Commands() {
        }, Clock.systemUTC(), Duration.ofSeconds(15), MessageTracing.NOOP, CommandMetrics.NOOP);
    }

    /** The command providers of a host that left no plugin out, so a command's provider also has its records. */
    public interface Providers extends CommandProviders {

        @Override
        default Optional<PluginRuntimeManager.CommandProvider> ownerOf(String commandType) {
            return providerOf(commandType);
        }

        @Override
        default CommandStatuses statuses() {
            throw unused();
        }
    }
}
