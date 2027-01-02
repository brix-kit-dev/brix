package io.brix.platform.tenant.internal;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * An expected failure of the tenant administration contract (root BRX-RS-ERROR-007, ERROR-012, ERROR-018; multi-tenant
 * BRX-TENANT-CONTRACT-006). Each code declares its category: an endpoint answers with the category's status and the
 * code, and the platform audit records the code. Contract 2.0.0 gave the codes these names; before, they were the same
 * reasons in capitals with no module, which the changelog lists (standard-link queue item 39, 39c, D263, D267).
 * Contract 2.1.0 added {@link Code#TENANT_CODE_EXISTS} and {@link Code#INSTALLATION_QUOTA_EXCEEDED}: a tenant code
 * another tenant has and an installation with no tenant slot left were an {@code IllegalStateException} and a
 * {@code QuotaExceededException}, answered 500 (39g, D266, D269).
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public final class TenantAdministrationException extends BrixException {

    private static final long serialVersionUID = 1L;

    /** The contract's stable codes. */
    public enum Code implements ErrorCode {

        /** No tenant has the id. */
        TENANT_NOT_FOUND("platform-tenant.tenant_not_found", ErrorCategory.NOT_FOUND),
        /** The identity accepting or invited does not exist. */
        FIRST_OWNER_IDENTITY_NOT_FOUND("platform-tenant.first_owner_identity_not_found", ErrorCategory.NOT_FOUND),
        /** No invitation has the presented token; a later member's answers so, too, as with the codes below. */
        FIRST_OWNER_INVITATION_INVALID("platform-tenant.first_owner_invitation_invalid", ErrorCategory.NOT_FOUND),
        /** The tenant has no such FIRST_OWNER invitation, or none pending. */
        FIRST_OWNER_INVITATION_MISSING("platform-tenant.first_owner_invitation_missing", ErrorCategory.NOT_FOUND),
        /** The tenant already has a pending FIRST_OWNER invitation. */
        FIRST_OWNER_INVITATION_EXISTS("platform-tenant.first_owner_invitation_exists", ErrorCategory.CONFLICT),
        /** The tenant is no longer pending activation. */
        TENANT_NOT_PENDING_ACTIVATION("platform-tenant.tenant_not_pending_activation", ErrorCategory.CONFLICT),
        /** The tenant waits for its first owner, or is deleted: nobody takes it out of use or back. */
        TENANT_STATUS_NOT_CHANGEABLE("platform-tenant.tenant_status_not_changeable", ErrorCategory.CONFLICT),
        /** Another tenant already has the code. */
        TENANT_CODE_EXISTS("platform-tenant.tenant_code_exists", ErrorCategory.CONFLICT),
        /** The invitation is not pending, or belongs to another tenant. */
        FIRST_OWNER_INVITATION_NOT_REVOKABLE("platform-tenant.first_owner_invitation_not_revokable",
            ErrorCategory.CONFLICT),
        /** The invitation, a first owner's or a later member's, is not pending or has expired. */
        FIRST_OWNER_INVITATION_NOT_ACCEPTABLE("platform-tenant.first_owner_invitation_not_acceptable",
            ErrorCategory.CONFLICT),
        /** The accepting identity's email is not the one invited, whoever has invited them. */
        FIRST_OWNER_INVITATION_EMAIL_MISMATCH("platform-tenant.first_owner_invitation_email_mismatch",
            ErrorCategory.CONFLICT),
        /** The invitee's account is locked or disabled, or it is a platform administrator's, who joins no tenant. */
        FIRST_OWNER_INVITEE_IDENTITY_NOT_ELIGIBLE("platform-tenant.first_owner_invitee_identity_not_eligible",
            ErrorCategory.CONFLICT),
        /** The invitee's identity has not completed its setup. */
        FIRST_OWNER_INVITEE_IDENTITY_NOT_ACTIVE("platform-tenant.first_owner_invitee_identity_not_active",
            ErrorCategory.CONFLICT),
        /** The tenant already has an active OWNER. */
        FIRST_OWNER_ALREADY_EXISTS("platform-tenant.first_owner_already_exists", ErrorCategory.CONFLICT),
        /**
         * The installation has no tenant slot left for the tenant that the FIRST_OWNER acceptance would activate, or that
         * is to come back into use. It stays refused until a slot is freed or the quota raised.
         */
        INSTALLATION_QUOTA_EXCEEDED("platform-tenant.installation_quota_exceeded", ErrorCategory.CONFLICT),
        /** No notification provider is installed to send the invitation. */
        NOTIFICATION_PROVIDER_MISSING("platform-tenant.notification_provider_missing", ErrorCategory.UNAVAILABLE),
        /** The invitation base URL is not configured. */
        FIRST_OWNER_INVITE_BASE_URL_NOT_CONFIGURED("platform-tenant.first_owner_invite_base_url_not_configured",
            ErrorCategory.UNAVAILABLE),
        /** The invitation base URL is not an http(s) URL the invitation may name. */
        FIRST_OWNER_INVITE_BASE_URL_INVALID("platform-tenant.first_owner_invite_base_url_invalid",
            ErrorCategory.UNAVAILABLE),
        /** The identity setup base URL is not configured. */
        FIRST_OWNER_SETUP_BASE_URL_NOT_CONFIGURED("platform-tenant.first_owner_setup_base_url_not_configured",
            ErrorCategory.UNAVAILABLE),
        /** The identity setup base URL is not an http(s) URL the setup mail may name. */
        FIRST_OWNER_SETUP_BASE_URL_INVALID("platform-tenant.first_owner_setup_base_url_invalid",
            ErrorCategory.UNAVAILABLE),
        /** The tenant could not write an event's payload: the platform's own failure. */
        TENANT_EVENT_SERIALIZATION_FAILED("platform-tenant.tenant_event_serialization_failed", ErrorCategory.INTERNAL);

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

    /**
     * Creates the failure.
     *
     * @param code the stable code
     */
    public TenantAdministrationException(Code code) {
        super(code, Map.of(), null);
    }

    /**
     * Creates the failure with the cause kept for the log.
     *
     * @param code the stable code
     * @param cause what failed underneath
     */
    public TenantAdministrationException(Code code, Throwable cause) {
        super(code, Map.of(), cause);
    }

    /**
     * Returns the stable code.
     *
     * @return the code
     */
    public Code code() {
        return (Code) errorCode();
    }
}
