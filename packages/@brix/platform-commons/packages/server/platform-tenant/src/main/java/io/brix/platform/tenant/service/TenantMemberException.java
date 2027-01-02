/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * An expected refusal of what a tenant's own staff asks for in its tenant, answered with its category's status and its
 * code (root BRX-RS-ERROR-018, ERROR-019).
 */
public final class TenantMemberException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The stable codes. */
    public enum Code implements ErrorCode {

        /** It concerns an owner, or an invitation of one, and the caller may not appoint owners. */
        OWNER_ONLY("platform-tenant.owner_only", ErrorCategory.DENIED),
        /** Somebody with the address is in the tenant already, in use or not. */
        ALREADY_MEMBER("platform-tenant.already_member", ErrorCategory.CONFLICT),
        /** The address has an invitation of this tenant whose link still works. */
        MEMBER_INVITATION_EXISTS("platform-tenant.member_invitation_exists", ErrorCategory.CONFLICT),
        /** The caller has been given another role, or taken out of use, since the runtime let them in. */
        CALLER_CHANGED("platform-tenant.caller_changed", ErrorCategory.DENIED),
        /** The tenant would be left without an owner in use (multi-tenant §5.6, T-18). */
        LAST_OWNER_PROTECTED("platform-tenant.last_owner_protected", ErrorCategory.CONFLICT),
        /** The tenant has no such member. */
        MEMBER_NOT_FOUND("platform-tenant.member_not_found", ErrorCategory.NOT_FOUND),
        /** The tenant has sent no such invitation. */
        MEMBER_INVITATION_NOT_FOUND("platform-tenant.member_invitation_not_found", ErrorCategory.NOT_FOUND),
        /** The invitation has been accepted or revoked, or a later one has taken its place. */
        MEMBER_INVITATION_NOT_PENDING("platform-tenant.member_invitation_not_pending", ErrorCategory.CONFLICT),
        /** The tenant takes nobody in: it is out of use, or has no first owner yet. */
        TENANT_NOT_IN_USE("platform-tenant.tenant_not_in_use", ErrorCategory.CONFLICT);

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

    public TenantMemberException(Code code) {
        this(code, null);
    }

    /** @param cause the failure behind it, such as what the database has refused */
    public TenantMemberException(Code code, Throwable cause) {
        super(code, Map.of(), cause);
    }

    /** Returns the stable code. */
    public Code code() {
        return (Code) errorCode();
    }
}
