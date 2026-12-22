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
package io.runtime.sdk.event;

import java.time.Instant;
import java.util.UUID;

/**
 * A fact a plugin tells other plugins (root §6.1, BRX-RS-MESSAGE-021).
 *
 * <p>The publishing plugin declares the event type under {@code events.publishes} in its manifest, with a JSON schema
 * for the payload and a reliability; subscribers declare it under {@code events.subscribes}, and the runtime routes on
 * those declarations. The event says what only its plugin knows: {@link #eventTypeId()} names the type,
 * {@link #getRoutingKey()} is the partition key whose order subscribers see within the type, {@link #payload()} is what
 * is sent, and the constructor takes the tenant it belongs to, or {@link EventScope#PLATFORM}. The rest of the envelope
 * is not the event's to say: the runtime takes the producer and the schema version from the plugin and its manifest,
 * and the trace from the current call.</p>
 *
 * <h3>Usage Example</h3>
 * <pre>{@code
 * public final class OrderPlaced extends IntegrationEvent {
 *     private final Payload payload;
 *
 *     public OrderPlaced(long tenantId, String orderId, long version) {
 *         super(tenantId);
 *         this.payload = new Payload(tenantId, orderId, version);
 *     }
 *
 *     @Override
 *     public String eventTypeId() {
 *         return "SampleOrderPlaced";   // events.publishes[].eventType
 *     }
 *
 *     @Override
 *     public String getRoutingKey() {
 *         return "order." + payload.orderId();   // order per order, within this event type
 *     }
 *
 *     @Override
 *     public Object payload() {
 *         return payload;   // must match the declared schema
 *     }
 *
 *     public record Payload(long tenantId, String orderId, long version) {
 *     }
 * }
 * }</pre>
 *
 * @author Runtime SDK Team
 * @since 3.0.0
 */
public abstract class IntegrationEvent {

    private final String eventId = UUID.randomUUID().toString();
    private final Instant timestamp = Instant.now();
    private final String tenantId;

    /**
     * Creates a TENANT event. The runtime publishes it only for a tenant the publisher's unit of work reaches (root
     * BRX-RS-MESSAGE-021), and hands it to subscribers in that tenant.
     *
     * @param tenantId the tenant the event belongs to
     * @since 3.3.0
     */
    protected IntegrationEvent(long tenantId) {
        this.tenantId = Long.toString(tenantId);
    }

    /**
     * Creates a PLATFORM event, which belongs to no tenant. The scope is written out, so an event is never the
     * platform's because its author forgot its tenant.
     *
     * @param scope {@link EventScope#PLATFORM}
     * @throws IllegalArgumentException when the scope is another: a TENANT event is made with its tenant
     * @since 3.3.0
     */
    protected IntegrationEvent(EventScope scope) {
        if (scope != EventScope.PLATFORM) {
            throw new IllegalArgumentException("a TENANT event is made with its tenant: super(tenantId)");
        }
        this.tenantId = null;
    }

    /**
     * Returns the partition key: subscribers see the events of one type and one key in the order they were published.
     * Recommended format: {@code {aggregateType}.{aggregateId}}, such as {@code order.12345}.
     *
     * @return the partition key, neither null nor blank: the runtime refuses an event without one with
     *     {@code event.invalid} and does not take the event id instead (convergence list point 45n-1)
     */
    public abstract String getRoutingKey();

    /**
     * Returns the event type the publishing plugin declares under {@code events.publishes}.
     *
     * @return the manifest event type
     * @since 3.2.0
     */
    public abstract String eventTypeId();

    /**
     * Returns what is sent. The runtime writes it as JSON and checks it against the schema the manifest declares for
     * the event type; subscribers decode it into the payload type their handlers declare.
     *
     * @return the payload, not null: the runtime refuses an event without one with {@code event.payload_invalid}
     * @since 3.2.0
     */
    public abstract Object payload();

    /**
     * Returns whether the event belongs to one tenant or to the platform (root BRX-RS-MESSAGE-021): what the
     * constructor made it.
     *
     * @return {@link EventScope#TENANT} for an event of a tenant, otherwise {@link EventScope#PLATFORM}
     * @since 3.2.0
     */
    public final EventScope scope() {
        return tenantId == null ? EventScope.PLATFORM : EventScope.TENANT;
    }

    /**
     * Returns the tenant the event belongs to.
     *
     * @return the tenant's id, or {@code null} for a PLATFORM event
     * @since 3.2.0
     */
    public final String getTenantId() {
        return tenantId;
    }

    /**
     * Returns the event's id: subscribers get it again when the runtime delivers the event again.
     *
     * @return the event id
     */
    public final String getEventId() {
        return eventId;
    }

    /**
     * Returns when the event occurred: when it was created.
     *
     * @return the time
     */
    public final Instant getTimestamp() {
        return timestamp;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "[eventId=" + eventId + ", tenantId=" + tenantId
            + ", timestamp=" + timestamp + "]";
    }
}
