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
package io.brix.platform.identity.service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import io.brix.platform.audit.api.PlatformAuditActions;
import io.brix.platform.identity.entity.PlatformPasskey;
import io.brix.platform.identity.event.IdentityAuditFact;
import io.brix.platform.identity.event.IdentityAuditFactRecordedEvent;
import io.runtime.sdk.capability.EventBusCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.security.RequestMetadataMasking;

/**
 * Publishes the identity owner's platform audit facts (P4 design §4.2, D14).
 *
 * <p>Each fact is an {@code IdentityAuditFactRecorded} event written to {@code platform_identity_outbox}
 * in the identity unit of work that makes the change, so the fact commits or rolls back with the change.
 * The platform audit owner records it after delivery (D15); platform-identity does not write
 * {@code sys_platform_audit_log}. Publishing outside an identity unit of work fails at once (root
 * BRX-RS-MESSAGE-022).</p>
 *
 * <p>Fields are typed (super-admin §5, BRX-SA-AUDIT-001): no description, e-mail address or token. The
 * client address leaves as its masked network prefix. The trace id is the invocation's, as the runtime put
 * it in the logging context; without one the platform audit owner takes the delivery's trace.</p>
 */
public final class IdentityAuditFacts {

    /** Execution identity of every identity audit fact. */
    public static final String EXECUTION_IDENTITY = "platform-identity";

    /** Stable reason: the platform bootstrap with the configured setup code. */
    public static final String REASON_BOOTSTRAP = "bootstrap";

    /** Stable reason: a platform login with a passkey. */
    public static final String REASON_PASSKEY = "passkey";

    /** Stable reason: a setup link of a platform administrator that is not known, so neither is what it was for. */
    public static final String REASON_PLATFORM_SETUP = "platform-setup";

    /** Stable reason: a new platform administrator's setup; the first one's link has {@link #REASON_BOOTSTRAP}. */
    public static final String REASON_INITIAL_SETUP = setupReason(SetupTokenPurposes.INITIAL_SETUP);

    /** Stable reason: a platform administrator recovers with a recovery code. */
    public static final String REASON_RECOVERY_CODE = "recovery-code";

    /** Stable reason: a platform administrator changes their own passkeys or recovery codes. */
    public static final String REASON_PLATFORM_ACCOUNT = "platform-account";

    /** Stable reason: what a platform administrator does to another one (super-admin §8.2). */
    public static final String REASON_PLATFORM_OPERATION = "platform-operation";

    /** Stable error code of the record that stands for the refusals of a minute that have none of their own. */
    public static final String ERROR_FURTHER_REFUSALS = "further-refusals";

    /** So many refusals within a minute have a record of their own. */
    private static final int REFUSALS_ONE_BY_ONE = 60;
    private static final long MINUTE = 60_000;
    private static final Logger log = LoggerFactory.getLogger(IdentityAuditFacts.class);

    private static final String MDC_TRACE_ID = "traceId";
    private static final Pattern TRACE_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");

    private final EventBusCapability outbox;
    private final LongSupplier now;
    /** By what was refused, and whether it was for somebody known. */
    private final Map<List<Object>, Refusals> refusals = new ConcurrentHashMap<>();

    /**
     * Creates the publisher.
     *
     * @param outbox the identity owner's outbox event bus
     */
    public IdentityAuditFacts(EventBusCapability outbox) {
        this(outbox, System::currentTimeMillis);
    }

    IdentityAuditFacts(EventBusCapability outbox, LongSupplier now) {
        this.outbox = Objects.requireNonNull(outbox, "outbox must not be null");
        this.now = Objects.requireNonNull(now, "now must not be null");
    }

    /**
     * The stable reason of a setup step: the setup token's purpose, for example {@code initial-setup}.
     *
     * @param setupPurpose setup token purpose
     * @return the reason code
     */
    public static String setupReason(String setupPurpose) {
        return setupPurpose.toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * Publishes a successful change in the current identity unit of work.
     *
     * @param action audit action id
     * @param actorIdentityId authenticated actor, or {@code null} for an anonymous bootstrap request
     * @param targetType type of the affected resource
     * @param targetId id of the affected resource, or {@code null}
     * @param reasonCode stable reason
     */
    public void record(String action, Long actorIdentityId, String targetType, String targetId, String reasonCode) {
        record(action, actorIdentityId, targetType, targetId, reasonCode, null);
    }

    /**
     * Publishes a successful change in the current identity unit of work, with the client address.
     *
     * @param action audit action id
     * @param actorIdentityId authenticated actor, or {@code null} for an anonymous bootstrap request or a recovery code
     * @param targetType type of the affected resource
     * @param targetId id of the affected resource, or {@code null}
     * @param reasonCode stable reason
     * @param clientAddress client address of the request; only its masked network prefix is published
     */
    public void record(
            String action,
            Long actorIdentityId,
            String targetType,
            String targetId,
            String reasonCode,
            String clientAddress) {
        publish(action, actorIdentityId, targetType, targetId, null, reasonCode, null, clientAddress, null, null);
    }

    /**
     * Publishes what somebody did with a passkey of theirs, in the current identity unit of work. The record has the
     * name that they gave it: once it is removed, nothing else says which one it was.
     *
     * @param action audit action id
     * @param passkey the passkey
     * @param reasonCode stable reason
     * @param clientAddress client address of the request; only its masked network prefix is published
     */
    void recordPasskey(String action, PlatformPasskey passkey, String reasonCode, String clientAddress) {
        recordPasskey(action, passkey.getIdentityId(), passkey, reasonCode, clientAddress);
    }

    /**
     * Publishes what became of somebody's passkey, in the current identity unit of work.
     *
     * @param actorIdentityId who did it, which may be another administrator
     * @see #recordPasskey(String, PlatformPasskey, String, String)
     */
    void recordPasskey(String action, Long actorIdentityId, PlatformPasskey passkey, String reasonCode,
                       String clientAddress) {
        publish(action, actorIdentityId, "PASSKEY", String.valueOf(passkey.getId()), passkey.getLabel(), reasonCode,
            null, clientAddress, null, null);
    }

    /**
     * Publishes what one platform administrator did to another, in the current identity unit of work: the record has why,
     * and how they made sure of the person (super-admin §5).
     *
     * @param action audit action id
     * @param actorIdentityId the administrator who did it
     * @param grantId the platform grant of the other one
     * @param reason why, in the words of the first; neither a mail address nor a link
     * @param confirmation how they made sure, likewise, or {@code null} when nothing had to be confirmed
     */
    void recordForAdministrator(String action, Long actorIdentityId, Long grantId, String reason, String confirmation) {
        String targetType = "PLATFORM_ADMIN";
        publish(action, actorIdentityId, targetType, String.valueOf(grantId), null, REASON_PLATFORM_OPERATION, null,
            null, null, new IdentityAuditFact.AdministratorRequest(reason, confirmation));
    }

    /**
     * Publishes what became of an operator's request, in the current identity unit of work. An operator is no identity
     * of the platform, so the record has no actor but their name, and why they asked and how they made sure of the
     * person (super-admin §5). They come with a key of their own, so each refusal is recorded.
     *
     * @param action audit action id
     * @param targetType type of the affected resource
     * @param targetId id of the affected resource, or {@code null} when it is not known
     * @param reasonCode stable reason
     * @param errorCode stable code of why it was refused, or {@code null} when it was done
     * @param request what the operator asked for; its mail address is not published
     */
    void recordForOperator(String action, String targetType, String targetId, String reasonCode, String errorCode,
                           OperatorSetupRequest request) {
        publish(action, null, targetType, targetId, null, reasonCode, errorCode, null,
            new IdentityAuditFact.OperatorRequest(request.operator(), request.reason(), request.confirmation()), null);
    }

    /**
     * Publishes a refused attempt of somebody who was not authenticated, so it has no actor.
     *
     * @see #recordRefusal(String, Long, String, String, String, String, String)
     */
    public void recordRefusal(
            String action,
            String targetType,
            String targetId,
            String reasonCode,
            String errorCode,
            String clientAddress) {
        recordRefusal(action, null, targetType, targetId, reasonCode, errorCode, clientAddress);
    }

    /**
     * Publishes a refused attempt in the current identity unit of work, which has to commit like that of a success.
     *
     * <p>Anybody can be refused any number of times, and each record is a message in the outbox that also carries
     * what others wait for. So when a host refuses more than {@value #REFUSALS_ONE_BY_ONE} attempts within a minute,
     * one more record with {@link #ERROR_FURTHER_REFUSALS} stands for all that follow in that minute. Each action is
     * counted apart, and attempts that were for somebody known apart from those that were for nobody known, so that the
     * many do not hide the few; but not recovery codes, which come with a mail address that anybody can type. The
     * caller logs every attempt.</p>
     *
     * @param action audit action id
     * @param actorIdentityId who had signed in and was refused all the same, or {@code null}
     * @param targetType type of the resource that the attempt was for
     * @param targetId id of that resource, or {@code null} when it is not known
     * @param reasonCode stable reason
     * @param errorCode stable code of why it was refused
     * @param clientAddress client address of the request; only its masked network prefix is published
     */
    public void recordRefusal(
            String action,
            Long actorIdentityId,
            String targetType,
            String targetId,
            String reasonCode,
            String errorCode,
            String clientAddress) {
        Objects.requireNonNull(errorCode, "errorCode must not be null");
        // A record takes its time: recorded for an address of somebody and not for one of nobody, it would tell them
        // apart (identity-auth IA-7).
        boolean apart = targetId != null && !PlatformAuditActions.RECOVERY_CODE_USED.equals(action);
        int number = refusals.computeIfAbsent(List.of(action, apart), kind -> new Refusals())
            .next(now.getAsLong() / MINUTE);
        if (number <= REFUSALS_ONE_BY_ONE) {
            publish(action, actorIdentityId, targetType, targetId, null, reasonCode, errorCode, clientAddress, null,
                null);
        } else if (number == REFUSALS_ONE_BY_ONE + 1) {
            log.warn("[PlatformIdentity] more than {} attempts were refused within a minute: action={}; the platform "
                + "audit has one record for the others of that minute, and only this log has each",
                REFUSALS_ONE_BY_ONE, action);
            publish(action, null, targetType, null, null, reasonCode, ERROR_FURTHER_REFUSALS, clientAddress, null,
                null);
        }
    }

    /** Counts the refusals of the current minute. */
    private static final class Refusals {

        private long minute;
        private int count;

        /** The number of a refusal within its minute, from 1. */
        synchronized int next(long current) {
            if (current != minute) {
                minute = current;
                count = 0;
            }
            return ++count;
        }
    }

    private void publish(String action, Long actorIdentityId, String targetType, String targetId, String targetName,
                         String reasonCode, String errorCode, String clientAddress,
                         IdentityAuditFact.OperatorRequest operatorRequest,
                         IdentityAuditFact.AdministratorRequest administratorRequest) {
        outbox.publishIntegration(new IdentityAuditFactRecordedEvent(new IdentityAuditFact(
            action,
            actorIdentityId,
            EXECUTION_IDENTITY,
            targetType,
            targetId,
            targetName,
            List.of(),
            errorCode == null,
            Objects.requireNonNull(reasonCode, "reasonCode must not be null"),
            errorCode,
            currentTraceId(),
            RequestMetadataMasking.maskAddress(clientAddress),
            operatorRequest,
            administratorRequest)));
    }

    private static String currentTraceId() {
        String traceId = MDC.get(MDC_TRACE_ID);
        return traceId != null && TRACE_ID.matcher(traceId).matches() ? traceId : null;
    }
}
