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
package io.runtime.sdk.capability;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * Stable unchecked exception for an event the bus refuses.
 *
 * <p>The bus refuses an event in the publish call with a stable code (root BRX-RS-ERROR-007; standard-link plan queue
 * item 37, D241): a plugin's bus refuses it before it writes or sends anything. Each code declares its category,
 * which sets the status an endpoint answers when the handler lets
 * the failure out and what a command or event handler that runs into it does (root BRX-RS-MANIFEST-022, MESSAGE-030).
 * Every code but {@code event.send_failed} is a defect of the publishing plugin, which the end caller cannot fix:
 * {@link ErrorCategory#INTERNAL}, answered 500, and a handler that runs into it is retried and then parked.
 * {@code event.send_failed} came only from the host's direct bus, gone since 3.3.0 (standard-link plan D249), so no
 * bus raises it: {@link ErrorCategory#UNAVAILABLE}, answered 503.</p>
 *
 * <p>The exception carries its code, the event type as a safe parameter ({@code eventType}) and the cause (root
 * BRX-RS-ERROR-013); {@code event.payload_too_large} also carries the payload's size and the limit, in bytes
 * ({@code size}, {@code limit}). The bus says why it refused the event in one WARN line,
 * {@code event=event.publish_refused}, with the code, the publishing owner, the event type, the event id and a
 * reason.</p>
 *
 * @author Brix Platform Authors
 * @since 3.0.0
 * @see EventBusCapability
 */
public class EventPublishException extends BrixException {

    /**
     * Stable event publish codes, each with its category.
     */
    public enum Code implements ErrorCode {
        /**
         * The event cannot be published this way: a domain event, a scope that is neither TENANT nor PLATFORM, a
         * PLATFORM event that names a tenant, a TENANT event whose tenant is not a number, or an event without its
         * partition key (a routing key that is null or blank) or its time; on the host's direct bus,
         * gone since 3.3.0, also an event without a tenant, one that made no valid envelope, or one whose record the
         * broker could never take ({@link ErrorCategory#INTERNAL}).
         */
        INVALID_EVENT("event.invalid", ErrorCategory.INTERNAL),

        /**
         * The publisher's manifest does not declare the event type under {@code events.publishes}, declares it
         * without a valid reliability, or declares a CRITICAL or STANDARD event without a {@code data.outbox}; on the
         * host's direct bus, gone since 3.3.0, also a type a plugin manifest declared ({@link ErrorCategory#INTERNAL}).
         */
        UNDECLARED_EVENT("event.undeclared", ErrorCategory.INTERNAL),

        /**
         * A CRITICAL or STANDARD event published outside a writable unit of work of its publisher, or a TENANT
         * BEST_EFFORT event published outside a unit of work of its publisher ({@link ErrorCategory#INTERNAL}).
         */
        NO_ACTIVE_TRANSACTION("event.no_active_transaction", ErrorCategory.INTERNAL),

        /**
         * A TENANT event names a tenant the publisher's unit of work does not reach ({@link ErrorCategory#INTERNAL}).
         */
        TENANT_UNREACHED("event.tenant_unreached", ErrorCategory.INTERNAL),

        /**
         * The event has no payload, its payload does not write or does not read back (such as a number of more than
         * 1,000 digits), or it breaks the schema the manifest declares for the event type
         * ({@link ErrorCategory#INTERNAL}).
         */
        PAYLOAD_INVALID("event.payload_invalid", ErrorCategory.INTERNAL),

        /**
         * The event's payload takes more than 262,144 UTF-8 bytes (256 KiB), as the platform's codec writes it or as
         * the transports carry it, with every number in plain notation ({@link ErrorCategory#INTERNAL}). The limit is
         * the same on every host and transport and cannot be configured (standard-link plan D242): a large content,
         * such as a file, goes to {@link FileStorageCapability}, and the payload carries its reference.
         */
        PAYLOAD_TOO_LARGE("event.payload_too_large", ErrorCategory.INTERNAL),

        /**
         * On the host's direct bus only, gone since 3.3.0 (standard-link plan D249), so no bus raises it: the broker
         * did not take a BEST_EFFORT event, or its topic could not be prepared ({@link ErrorCategory#UNAVAILABLE}).
         */
        SEND_FAILED("event.send_failed", ErrorCategory.UNAVAILABLE),

        /**
         * The code of the deprecated constructors that take a text ({@link ErrorCategory#INTERNAL}). No bus of the
         * platform uses it.
         */
        PUBLISH_FAILED("event.publish_failed", ErrorCategory.INTERNAL);

        private final String wireCode;
        private final ErrorCategory category;

        Code(String wireCode, ErrorCategory category) {
            this.wireCode = wireCode;
            this.category = category;
        }

        @Override
        public String wireCode() {
            return wireCode;
        }

        @Override
        public ErrorCategory category() {
            return category;
        }
    }

    /** The event id the deprecated three-argument constructor was given; {@code null} for a coded refusal. */
    private final String eventId;

    /**
     * Creates an event publish exception.
     *
     * @param errorCode stable error code
     * @param safeParameters non-sensitive safe parameters: the event type, as {@code eventType}; for
     *     {@code event.payload_too_large} also the payload's size and the limit in bytes, as {@code size} and
     *     {@code limit}
     * @param cause internal cause, kept for logs only
     */
    public EventPublishException(Code errorCode, Map<String, String> safeParameters, Throwable cause) {
        super(errorCode, safeParameters, cause);
        this.eventId = null;
    }

    /**
     * Creates an exception with the code {@code event.publish_failed}.
     *
     * @param message not kept: the exception carries only its code, safe parameters and cause (root BRX-RS-ERROR-013)
     * @deprecated for removal in 4.0.0; the buses of the platform refuse an event with a code of {@link Code}.
     */
    @Deprecated(since = "3.3.0", forRemoval = true)
    public EventPublishException(String message) {
        this(null, message, null);
    }

    /**
     * Creates an exception with the code {@code event.publish_failed}.
     *
     * @param message not kept: the exception carries only its code, safe parameters and cause (root BRX-RS-ERROR-013)
     * @param cause internal cause
     * @deprecated for removal in 4.0.0; the buses of the platform refuse an event with a code of {@link Code}.
     */
    @Deprecated(since = "3.3.0", forRemoval = true)
    public EventPublishException(String message, Throwable cause) {
        this(null, message, cause);
    }

    /**
     * Creates an exception with the code {@code event.publish_failed}.
     *
     * @param eventId the ID of the failed event, returned by {@link #getEventId()}
     * @param message not kept: the exception carries only its code, safe parameters and cause (root BRX-RS-ERROR-013)
     * @param cause internal cause
     * @deprecated for removal in 4.0.0; the buses of the platform refuse an event with a code of {@link Code}.
     */
    @Deprecated(since = "3.3.0", forRemoval = true)
    public EventPublishException(String eventId, String message, Throwable cause) {
        super(Code.PUBLISH_FAILED, Map.of(), cause);
        this.eventId = eventId;
    }

    /**
     * Gets the ID of the failed event.
     *
     * @return the ID given to the deprecated three-argument constructor; {@code null} for a refusal with a code,
     *     which carries only its code, safe parameters and cause (root BRX-RS-ERROR-013): the caller holds the event
     * @deprecated for removal in 4.0.0; read the ID from the event you published. The bus logs it with its refusal.
     */
    @Deprecated(since = "3.3.0", forRemoval = true)
    public String getEventId() {
        return eventId;
    }
}
