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
package io.brix.platform.admin.handler;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Writes platform-admin's own writes to the platform audit once the target owner has returned
 * (super-admin §5, multi-tenant §6.4 row 4 and T-3; platform audit design §14.2 D7), and each look at tenants
 * or at the messages of all of them before anything of it is given away ({@link #look}; multi-tenant T-3, root
 * BRX-RS-HOST-025).
 *
 * <p>The target owner commits in its own transaction and the record commits in the platform audit
 * owner's; the runtime never lets the two share one (root HOST-020, DATA-029). A failed operation is
 * recorded as a failure with its stable code and its own error is returned. When the record itself
 * cannot be written the request fails with {@code platform-admin.audit_write_failed}, 503 by its category
 * (standard-link queue item 39, 39d, D263), while the owner's change stays; the persistence adapter counts
 * that failure for the platform audit owner. Nothing is swallowed.</p>
 */
final class PlatformOperationAudit {

    /** Execution identity of every record platform-admin writes. */
    static final String EXECUTION_IDENTITY = "platform-admin";

    /** Stable reason: what a platform administrator does or reads through an owner's contract (multi-tenant §11.5). */
    static final String REASON = "platform-operation";

    /** Stable reason: a platform administrator's look at messages, by its name in the register (multi-tenant §6.4). */
    static final String MESSAGE_LOOK = "platform-message-view";

    private static final String OPERATION_FAILED = "platform.operation_failed";
    private static final Logger log = LoggerFactory.getLogger(PlatformOperationAudit.class);

    private final PlatformAuditAdministration audit;

    PlatformOperationAudit(OperationalContext context) {
        this(context.requireInternalContract(PlatformAuditAdministration.class));
    }

    PlatformOperationAudit(PlatformAuditAdministration audit) {
        this.audit = Objects.requireNonNull(audit, "audit must not be null");
    }

    /**
     * What an operation acts on, or a look sees.
     *
     * @param type audit target type, such as {@code TENANT} or {@code INVITATION}
     * @param id target id, or {@code null} while it does not exist yet and for a list
     * @param tenants the tenants the operation reaches or the look sees; empty while the tenant does not exist yet
     */
    record Target(String type, Object id, List<Long> tenants) {

        /** What an operation of one tenant acts on. */
        Target(String type, Object id, Long tenantId) {
            this(type, id, tenantId == null ? List.of() : List.of(tenantId));
        }

        /**
         * What an operation on a platform administrator acts on: their grant, which belongs to no tenant.
         *
         * @param grantId id of the grant, or {@code null} while there is none yet
         */
        static Target administrator(Long grantId) {
            String targetType = "PLATFORM_ADMIN";
            return new Target(targetType, grantId, List.of());
        }

        /**
         * What a look at a list of tenants sees.
         *
         * @param tenants the tenants it saw
         */
        static Target tenants(Stream<Long> tenants) {
            return new Target("TENANT", null, tenants.distinct().sorted().toList());
        }

        /**
         * What a look at messages sees. A message of the platform has no tenant, and one that another program left at the
         * broker may name any number: the platform audit takes ids of tenants only.
         *
         * @param messageId the message, or {@code null} for a list
         * @param tenants the tenants of the messages it saw
         */
        static Target message(String messageId, Stream<Long> tenants) {
            return new Target("MESSAGE", messageId,
                tenants.filter(tenant -> tenant != null && tenant > 0).distinct().sorted().toList());
        }
    }

    /**
     * Runs one operation and records it.
     *
     * @param invocation the request, for its trace id
     * @param actorId platform administrator who asked for it
     * @param action audit action id
     * @param before target as known before the operation, recorded when it fails
     * @param after target as the result shows it, recorded when it succeeds
     * @param operation the call to the target owner
     * @param <T> result type
     * @return the operation's result
     */
    <T> T run(
            EndpointInvocation<?> invocation,
            Long actorId,
            String action,
            Target before,
            Function<? super T, Target> after,
            Supplier<T> operation) {
        return run(invocation, actorId, action, REASON, before, after, operation);
    }

    /**
     * Runs one operation and records it with a reason code of its own, which tells apart what its action does not.
     *
     * @see #run(EndpointInvocation, Long, String, Target, Function, Supplier)
     */
    <T> T run(
            EndpointInvocation<?> invocation,
            Long actorId,
            String action,
            String reason,
            Target before,
            Function<? super T, Target> after,
            Supplier<T> operation) {
        String traceId = invocation.trace().traceId();
        T result = attempt(traceId, actorId, action, reason, before, operation);
        try {
            audit.record(command(action, actorId, after.apply(result), reason, null, traceId));
        } catch (RuntimeException auditFailure) {
            log.error("event=platform.audit.operation_write_failed action={} outcome=success trace={}",
                action, traceId, auditFailure);
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.AUDIT_WRITE_FAILED,
                auditFailure);
        }
        return result;
    }

    /**
     * Runs one operation that the target owner records itself, in the transaction in which it does it: what one platform
     * administrator does to another (identity-auth BRX-IA-RECOVERY-001). A refusal changes nothing there and is
     * recorded here, as that of any other operation.
     *
     * @param invocation the request, for its trace id
     * @param actorId platform administrator who asked for it
     * @param action audit action id
     * @param target what it acts on
     * @param operation the call to the target owner
     */
    void runRecordedByItsOwner(EndpointInvocation<?> invocation, Long actorId, String action, Target target,
                               Runnable operation) {
        attempt(invocation.trace().traceId(), actorId, action, REASON, target, () -> {
            operation.run();
            return null;
        });
    }

    /** Runs an operation; when it fails it is recorded and answered with its own error, recorded or not. */
    private <T> T attempt(String traceId, Long actorId, String action, String reason, Target target,
                          Supplier<T> operation) {
        try {
            return operation.get();
        } catch (RuntimeException failure) {
            try {
                audit.record(command(action, actorId, target, reason, errorCode(failure), traceId));
            } catch (RuntimeException auditFailure) {
                log.error("event=platform.audit.operation_write_failed action={} outcome=failure trace={}",
                    action, traceId, auditFailure);
                failure.addSuppressed(auditFailure);
            }
            throw failure;
        }
    }

    /**
     * Looks at tenants or at messages and records the look, whatever came of it, before the caller gets anything
     * (multi-tenant T-3; root BRX-RS-HOST-025 item 4, super-admin BRX-SA-OWNER-006). An operation that failed answers
     * with its own error even when it could not be recorded; a look that cannot be recorded answers nothing but that,
     * since its error says something too, such as that there is no such message.
     *
     * @param invocation the request, for its trace id
     * @param actorId platform administrator who looks
     * @param action audit action id
     * @param reason {@link #REASON} for a look at tenants, {@link #MESSAGE_LOOK} for one at messages
     * @param before what is looked at, recorded when the look fails
     * @param after what was seen, recorded when it succeeds
     * @param reading the call that reads it
     * @param <T> what is read
     * @return what was read
     */
    <T> T look(
            EndpointInvocation<?> invocation,
            Long actorId,
            String action,
            String reason,
            Target before,
            Function<? super T, Target> after,
            Supplier<T> reading) {
        String traceId = invocation.trace().traceId();
        T seen;
        try {
            seen = reading.get();
        } catch (RuntimeException | Error failure) {
            try {
                recordLook(command(action, actorId, before, reason, errorCode(failure), traceId));
            } catch (PlatformAdminEndpointException unrecorded) {
                unrecorded.addSuppressed(failure);
                throw unrecorded;
            }
            throw failure;
        }
        recordLook(command(action, actorId, after.apply(seen), reason, null, traceId));
        return seen;
    }

    private void recordLook(RecordPlatformAuditCommand look) {
        try {
            audit.record(look);
        } catch (RuntimeException unwritten) {
            log.error("event=platform.audit.look_write_failed action={} outcome={} trace={}", look.action(),
                look.success() ? "success" : "failure", look.traceId(), unwritten);
            throw new PlatformAdminEndpointException(PlatformAdminEndpointException.Code.AUDIT_WRITE_FAILED, unwritten);
        }
    }

    private static RecordPlatformAuditCommand command(
            String action, Long actorId, Target target, String reason, String errorCode, String traceId) {
        return new RecordPlatformAuditCommand(
            action,
            actorId,
            EXECUTION_IDENTITY,
            target.type(),
            target.id() == null ? null : String.valueOf(target.id()),
            target.tenants(),
            errorCode == null,
            reason,
            errorCode,
            traceId,
            null,
            null);
    }

    /**
     * The stable code of a failed operation, in the form the audit catalog keeps. The owners and the runtime's write
     * contract fail with {@link BrixException}s (standard-link queue item 39, 39b, 39c); anything else is recorded as
     * {@code platform.operation_failed}.
     */
    static String errorCode(Throwable failure) {
        String code = null;
        if (failure instanceof BrixException brix && brix.errorCode() != null) {
            code = brix.errorCode().wireCode();
        }
        if (code == null || code.isBlank()) {
            return OPERATION_FAILED;
        }
        String lower = code.toLowerCase(Locale.ROOT);
        return lower.matches("[a-z][a-z0-9_.-]{0,63}") ? lower : OPERATION_FAILED;
    }
}
