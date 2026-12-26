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
package io.runtime.sdk.capability;

import io.runtime.sdk.event.IntegrationEvent;

import io.runtime.sdk.annotation.Since;

/**
 * Event Bus Capability Contract
 *
 * <p>Publishes a plugin's integration events without the plugin knowing the transport (outbox and relay, Kafka or
 * in-process delivery). The plugin declares each event type it publishes in {@code META-INF/brix/plugin-manifest.yaml}
 * under {@code events.publishes}, with its schema and its reliability; the runtime chooses the path from that
 * declaration, binds the producer, and refuses an event the manifest does not declare or whose tenant the calling
 * unit of work does not reach (root BRX-RS-MESSAGE-017 to MESSAGE-022; Kafka design §14 K20, K21).</p>
 *
 * <h3>Reliability</h3>
 * <table border="1">
 *   <tr><th>Manifest {@code reliability}</th><th>Path</th><th>Promise</th></tr>
 *   <tr><td>CRITICAL, STANDARD</td><td>The plugin's own outbox, written in its current unit of work</td>
 *       <td>Sent once the business change commits, at least once; never sent when it rolls back</td></tr>
 *   <tr><td>BEST_EFFORT</td><td>Put in a queue of the host's after the unit of work commits (at once outside one) and
 *       sent from there; the call does not wait for it</td>
 *       <td>No retry, no promise of delivery: what the broker does not take, or the queue cannot hold, is dropped</td>
 *       </tr>
 * </table>
 *
 * <h3>Ordering</h3>
 * <p>Subscribers see the events of one event type with the same partition key in the order they were published, one at a
 * time. Nothing else is ordered: not across event types, not across keys, which a host handles at the same time, and
 * BEST_EFFORT events only among those one host publishes. Two units of work that run at the same time have no order
 * between them: either one's events may come first. Two that read one versioned aggregate before they publish, and change
 * it, cannot both commit then, so theirs are in order. A subscriber that needs the order of one aggregate across several
 * event types compares an aggregate version the payloads carry (Kafka design D31).</p>
 *
 * <h3>Usage Example</h3>
 * <pre>{@code
 * // In the plugin's configure(...): the factory runs once the runtime has started the plugin.
 * bootstrap.bindEndpointHandlerFactory("orders.place.v1", context -> new PlaceOrder(
 *     context.require(PersistenceCapability.class), context.require(EventBusCapability.class)));
 *
 * // In the handler: the order and its event commit together.
 * persistence.unitOfWork().required(() -> {
 *     orders.save(order);
 *     eventBus.publishIntegration(new OrderPlaced(order.id(), order.tenantId(), order.version()));
 *     return order;
 * });
 * }</pre>
 *
 * <h3>Refusals</h3>
 * <p>The runtime refuses an event in the publish call, before it writes or sends anything, with an
 * {@link EventPublishException} and a stable code of {@link EventPublishException.Code}: an undeclared type
 * ({@code event.undeclared}), a CRITICAL or STANDARD event outside a writable unit of work of the plugin
 * ({@code event.no_active_transaction}), a tenant the unit of work does not reach ({@code event.tenant_unreached}), an
 * event without its partition key ({@code event.invalid}), a payload that is missing, does not write or read
 * back, or breaks the JSON Schema the manifest declares for the event type ({@code event.payload_invalid}), or a
 * payload over 262,144 UTF-8 bytes ({@code event.payload_too_large}): the runtime measures every payload, as it
 * writes it and as the transports carry it, and then checks it against that schema (standard-link plan D239, D240,
 * D242). A large content goes to {@link FileStorageCapability}, and the payload carries its reference. Each is the
 * plugin's own defect: nothing of the event is written or sent, an endpoint answers it 500 with its code, the
 * exception rolls the plugin's unit of work back unless the plugin catches it, and a command or event handler that
 * runs into it is retried and then parked. The runtime logs why in one WARN line, {@code event=event.publish_refused},
 * which gives a payload's size and the limit, and names a schema's violations by path and rule, never by value
 * (standard-link plan queue item 37, D241, D242).</p>
 *
 * <p>One refusal is no defect: a call whose time is up publishes nothing any more. A unit of work ends with
 * {@code persistence.timeout} by then. A BEST_EFFORT event outside one, and an event whose payload is still checked
 * against its schema, are refused with {@code event.deadline_exceeded}, which an endpoint answers 504 (waits and
 * connections design D390).</p>
 *
 * <p>Subscriptions are not made through this interface: a subscriber declares them under
 * {@code events.subscribes} and binds a {@link io.runtime.sdk.plugin.EventHandler} factory.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.0
 * @see IntegrationEvent
 */
@Since("3.0.0")
public interface EventBusCapability {

    /**
     * Publish integration event
     *
     * <p>Integration events are used for cross-module, cross-system communication,
     * the core mechanism for module decoupling. The Runtime Shell routes events
     * to corresponding modules based on subscription declarations in manifests.</p>
     *
     * <h4>Delivery Guarantees</h4>
     * <ul>
     *   <li>CRITICAL and STANDARD events require transactional outbox and persistent inbox</li>
     *   <li>BEST_EFFORT events may be delivered without an at-least-once promise</li>
     *   <li>Runtime Shell must fail fast when the manifest declaration and publish path disagree</li>
     * </ul>
     *
     * <h4>Ordering Guarantees</h4>
     * <p>Events of one event type with the same partition key reach each subscriber in publish order, BEST_EFFORT ones
     * among those one host publishes; there is no ordering across event types or keys (root BRX-RS-MESSAGE-027; Kafka
     * design D31).</p>
     *
     * @param event The integration event to publish, must not be null
     * @throws NullPointerException if event is null
     * @throws EventPublishException with a stable code of {@link EventPublishException.Code} when the runtime
     *     refuses the event (see Refusals above)
     */
    void publishIntegration(IntegrationEvent event);
}
