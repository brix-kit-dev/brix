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
package io.brix.platform.identity.event;

import java.util.List;
import java.util.Objects;

/**
 * Payload of {@link IdentityAuditFactRecordedEvent}, schema
 * {@code brix://schemas/platform-identity/identity-audit-fact/1.2.0} (P4 design §4.2, D14): the typed
 * fields of one platform audit record, nothing else. There is no e-mail address or token (super-admin
 * BRX-SA-AUDIT-001); the client address is its masked network prefix.
 *
 * @param action audit action id, one of platform-audit-api's {@code PlatformAuditActions}
 * @param actorIdentityId authenticated actor, or {@code null} for an anonymous bootstrap request
 * @param executionIdentity identity the change ran as
 * @param targetType type of the affected resource
 * @param targetId id of the affected resource, or {@code null}
 * @param targetName the name that a person gave the resource, such as the passkey that they removed, or {@code null}
 * @param affectedTenants tenants the change touched; empty when none
 * @param success whether the change succeeded
 * @param reasonCode stable reason
 * @param errorCode stable error code of a failed change, or {@code null}
 * @param traceId trace id of the invocation that made the change, or {@code null} when it had none
 * @param sourceIp masked network prefix of the client address, or {@code null}
 * @param operatorRequest what an operator of the host asked for, or {@code null} when it was nobody of them
 * @param administratorRequest why the actor did this to another administrator, or {@code null} when it was nothing of
 *     the kind
 * @since 3.2.0
 */
public record IdentityAuditFact(
        String action,
        Long actorIdentityId,
        String executionIdentity,
        String targetType,
        String targetId,
        String targetName,
        List<Long> affectedTenants,
        boolean success,
        String reasonCode,
        String errorCode,
        String traceId,
        String sourceIp,
        OperatorRequest operatorRequest,
        AdministratorRequest administratorRequest) {

    /**
     * An operator is no identity of the platform, so the record has their name instead of an actor, and why and how
     * they made sure of the person (super-admin §5).
     *
     * @param operator name under which the management port knows them
     * @param reason why
     * @param confirmation how they made sure of the person
     * @since 3.4.0
     */
    public record OperatorRequest(String operator, String reason, String confirmation) {
    }

    /**
     * Why a platform administrator reset or revoked another one, who is the target; the actor is who did it.
     *
     * @param reason why
     * @param confirmation how they made sure of the person before a reset, or {@code null} for a revocation
     * @since 3.4.0
     */
    public record AdministratorRequest(String reason, String confirmation) {
    }

    public IdentityAuditFact {
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(executionIdentity, "executionIdentity must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        affectedTenants = affectedTenants == null ? List.of() : List.copyOf(affectedTenants);
    }
}
