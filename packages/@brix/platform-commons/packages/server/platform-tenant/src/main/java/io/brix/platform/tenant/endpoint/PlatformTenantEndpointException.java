/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.endpoint;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * An expected refusal of a platform-tenant endpoint itself, answered with its category's status and its code (root
 * BRX-RS-MANIFEST-022, ERROR-018, ERROR-019). The tenant owner's own failures are
 * {@link io.brix.platform.tenant.internal.TenantAdministrationException}s (standard-link queue item 39, 39c, D263).
 */
final class PlatformTenantEndpointException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The endpoints' own stable codes. */
    enum Code implements ErrorCode {

        /**
         * The identity token the caller presented does not allow to accept the invitation.
         */
        FIRST_OWNER_ACTOR_IDENTITY_REQUIRED(
            "platform-tenant.first_owner_actor_identity_required", ErrorCategory.DENIED),
        /** The caller holds no {@code tenant:member:invite} for the whole tenant. */
        MEMBER_INVITE_PERMISSION_REQUIRED(
            "platform-tenant.member_invite_permission_required", ErrorCategory.DENIED),
        /** The caller holds {@code tenant:owner:transfer} alone, without the permission for what they change. */
        MEMBER_CHANGE_PERMISSION_REQUIRED(
            "platform-tenant.member_change_permission_required", ErrorCategory.DENIED);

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

    PlatformTenantEndpointException(Code code) {
        super(code, Map.of(), null);
    }
}
