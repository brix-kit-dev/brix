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
 * is sent, and the constructor takes the tenant it belongs to, or {@link EventScope#PLATFORM}. The producer and the
 * schema version are not the event's to say: the runtime takes them from the plugin and its manifest.</p>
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
    private String correlationId;
    private String causationId;
    private String traceId;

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
     * <p>An owner outbox records this id rather than the Java class name (root BRX-RS-MESSAGE-021). The
     * default is the simple class name without a trailing {@code Event}; override it when the manifest
     * uses another id.</p>
     *
     * @return the manifest event type
     * @since 3.2.0
     */
    public String eventTypeId() {
        String name = getClass().getSimpleName();
        return name.endsWith("Event") && name.length() > "Event".length()
            ? name.substring(0, name.length() - "Event".length())
            : name;
    }

    /**
     * Returns the payload an owner outbox records for this event.
     *
     * <p>Subscribers decode it into the payload type their handlers declare, so an event published through
     * an owner's outbox returns its typed payload. The default has none, and such a publish fails.</p>
     *
     * @return the payload
     * @throws UnsupportedOperationException when the event does not define its payload
     * @since 3.2.0
     */
    public Object payload() {
        throw new UnsupportedOperationException(getClass().getName() + " does not define the payload its outbox records");
    }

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
    public String getEventId() {
        return eventId;
    }

    /**
     * Returns when the event occurred: when it was created.
     *
     * @return the time
     */
    public Instant getTimestamp() {
        return timestamp;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    /**
     * Set correlation ID
     *
     * <p>Usually set automatically by Runtime Shell, modules can also set manually to correlate with specific requests</p>
     *
     * @param correlationId correlation ID
     * @return current event instance (supports method chaining)
     */
    public IntegrationEvent withCorrelationId(String correlationId) {
        this.correlationId = correlationId;
        return this;
    }

    public String getCausationId() {
        return causationId;
    }

    /**
     * Set causation ID
     *
     * @param causationId event ID that triggered this event
     * @return current event instance
     */
    public IntegrationEvent withCausationId(String causationId) {
        this.causationId = causationId;
        return this;
    }

    /**
     * Get distributed trace ID.
     *
     * @return trace identifier for OpenTelemetry correlation
     * @since 3.2.0
     */
    public String getTraceId() {
        return traceId;
    }

    /**
     * Set distributed trace ID.
     *
     * <p>Typically called by the EventBus adapter to auto-populate from the
     * current OpenTelemetry span context or MDC at publish time.</p>
     *
     * @param traceId distributed trace identifier
     * @since 3.2.0
     */
    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    /**
     * Set distributed trace ID (fluent API).
     *
     * @param traceId distributed trace identifier
     * @return current event instance (supports method chaining)
     * @since 3.2.0
     */
    public IntegrationEvent withTraceId(String traceId) {
        this.traceId = traceId;
        return this;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "[eventId=" + eventId + ", tenantId=" + tenantId
            + ", timestamp=" + timestamp + "]";
    }
}
