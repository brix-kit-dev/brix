/*
 * Copyright 2026 Brix Authors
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
package io.infra.adapter.kafka;

/**
 * Event serialization exception.
 *
 * @deprecated for removal in 4.0.0; nothing throws it any more. The Owner bus refuses an event whose payload does not
 *     write with {@link io.runtime.sdk.capability.EventPublishException} and the code {@code event.payload_invalid}
 *     (standard-link plan queue item 37, D241), and the canonical Kafka transport reports an envelope it cannot write
 *     as {@code KAFKA_PAYLOAD_INVALID}.
 *
 * <p>Thrown when an event object cannot be serialized to JSON.
 * The direct bus, deleted in 3.3.0 (standard-link plan D249), and the canonical
 * Kafka Outbox transport used it during event publishing to wrap underlying Jackson
 * serialization errors, providing unified serialization failure semantics.</p>
 *
 * <p>Possible causes include:</p>
 * <ul>
 *   <li>Event object contains non-serializable fields (e.g., circular references)</li>
 *   <li>Missing no-arg constructor or getter methods</li>
 *   <li>Incorrect Jackson serialization configuration</li>
 * </ul>
 *
 * <p>Former usage locations:</p>
 * <ul>
 *   <li>the direct bus's event serialization, deleted in 3.3.0 with the bus</li>
 *   <li>{@code CanonicalKafkaOutboxTransport#send} - canonical Outbox envelope serialization</li>
 * </ul>
 *
 * @author Brix Platform Team
 * @since 3.0.0
 * @see io.runtime.sdk.capability.EventPublishException
 */
@Deprecated(since = "3.3.0", forRemoval = true)
public class EventSerializationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor.
     * 
     * @param message the error message
     */
    public EventSerializationException(String message) {
        super(message);
    }

    /**
     * Constructor with cause.
     * 
     * @param message the error message
     * @param cause   the original exception
     */
    public EventSerializationException(String message, Throwable cause) {
        super(message, cause);
    }
}
