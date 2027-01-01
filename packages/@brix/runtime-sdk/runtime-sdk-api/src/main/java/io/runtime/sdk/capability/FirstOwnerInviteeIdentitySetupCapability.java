/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import io.runtime.sdk.annotation.Since;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * Identity-owned capability for the setup of an invitee, a tenant's first owner or a later member.
 *
 * <p>The tenant owner calls this narrow contract when it needs identity e-mail
 * lookup or setup-token issuance, and the runtime asks it for the e-mail that a
 * completed setup is about; no business plugin sees it. The contract
 * intentionally excludes tenant invitation persistence, membership creation, and
 * tenant activation.</p>
 *
 * @since 3.2.0
 */
@Since("3.2.0")
public interface FirstOwnerInviteeIdentitySetupCapability {

    /**
     * Sends the invitee a link to set up staff credentials, unless they have both a password and a second factor; the
     * account is made if there is none. Refuses an active platform administrator, who belongs to no tenant, and an
     * account that is closed.
     *
     * @return whether a link went out
     * @throws IdentitySetupException with {@link IdentitySetupException.Code#INVITEE_ADMINISTERS_PLATFORM},
     *                                {@link IdentitySetupException.Code#INVITEE_ACCOUNT_CLOSED},
     *                                {@link IdentitySetupException.Code#NOTIFICATION_PROVIDER_MISSING},
     *                                {@link IdentitySetupException.Code#BASE_URL_NOT_CONFIGURED} or
     *                                {@link IdentitySetupException.Code#BASE_URL_INVALID}
     * @throws NotificationException  when the mail does not go out
     */
    boolean sendSetupIfRequired(
            Long tenantId,
            String inviteeEmail,
            String platformOperatorRef,
            String locale);

    /**
     * Does for a later member, whom the tenant's own staff invites, what {@link #sendSetupIfRequired} does for a first
     * owner. The mail names the tenant and is in the host's own language. An account has one setup link that works,
     * whoever has invited its owner: a new one replaces the one before. An implementation without the method sends
     * nothing, and the tenant owner sends its invitation at once.
     *
     * @param tenantName the tenant's name for the mail, without control characters
     * @return whether a link went out
     * @throws IdentitySetupException as {@link #sendSetupIfRequired}
     * @throws NotificationException when the mail does not go out
     * @since 3.4.0
     */
    @Since("3.4.0")
    default boolean sendMemberSetupIfRequired(long tenantId, String tenantName, String inviteeEmail) {
        return false;
    }

    /**
     * Returns the e-mail of whoever accepts an invitation; refuses an active platform administrator.
     *
     * @throws IdentitySetupException with {@link IdentitySetupException.Code#IDENTITY_NOT_FOUND} or
     *                                {@link IdentitySetupException.Code#INVITEE_ADMINISTERS_PLATFORM}
     */
    String requireIdentityEmail(Long identityId);

    /**
     * Returns the e-mail of whoever has completed a setup, for the invitations that wait for it. It does not ask
     * whether they administer the platform: {@link #requireIdentityEmail} does when they accept.
     *
     * @throws IdentitySetupException with {@link IdentitySetupException.Code#IDENTITY_NOT_FOUND},
     *                                {@link IdentitySetupException.Code#INVITEE_NOT_SET_UP} or
     *                                {@link IdentitySetupException.Code#INVITEE_ACCOUNT_CLOSED}
     */
    String requireActiveIdentityEmail(Long identityId);

    /**
     * Returns the e-mails of these identities, for a list that names people to somebody who may see them. An id that
     * nobody has is left out. An implementation without this method is asked {@link #requireIdentityEmail} for one
     * after the other, and whomever it refuses is left out as well: an active platform administrator.
     *
     * @since 3.4.0
     */
    @Since("3.4.0")
    default Map<Long, String> findIdentityEmails(Collection<Long> identityIds) {
        Map<Long, String> emails = new HashMap<>();
        for (Long identityId : identityIds) {
            try {
                emails.put(identityId, requireIdentityEmail(identityId));
            } catch (IdentitySetupException refused) {
                // Left out.
            }
        }
        return emails;
    }

    /**
     * Returns whose e-mail this is, whatever the state of their account, so that the tenant owner can tell whether they
     * are in the tenant already. It is for that alone: no answer may tell whether an address has an account. An
     * implementation without the method knows nobody.
     *
     * @since 3.4.0
     */
    @Since("3.4.0")
    default Optional<Long> findIdentityId(String email) {
        return Optional.empty();
    }

    /**
     * Why the identity owner refuses, each reason with its category. The tenant owner answers its own caller with a
     * code of its own for the same reason.
     */
    final class IdentitySetupException extends BrixException {

        /**
         * The reasons, each with its category; there may be more one day. {@link #NOTIFICATION_PROVIDER_MISSING},
         * {@link #BASE_URL_NOT_CONFIGURED} and {@link #BASE_URL_INVALID} are about the deployment: only whoever operates
         * it puts them right, and calling again does not help until then.
         */
        public enum Code implements ErrorCode {
            /** No identity has the id. */
            IDENTITY_NOT_FOUND("invitee_setup.identity_not_found", ErrorCategory.NOT_FOUND),
            /** The invitee has not finished the setup of the account. */
            INVITEE_NOT_SET_UP("invitee_setup.invitee_not_set_up", ErrorCategory.CONFLICT),
            /** The invitee's account is locked or disabled. */
            INVITEE_ACCOUNT_CLOSED("invitee_setup.invitee_account_closed", ErrorCategory.CONFLICT),
            /** The invitee is an active platform administrator, who joins no tenant. */
            INVITEE_ADMINISTERS_PLATFORM("invitee_setup.invitee_administers_platform", ErrorCategory.CONFLICT),
            /** No notification provider is installed to send the setup link. */
            NOTIFICATION_PROVIDER_MISSING("invitee_setup.notification_provider_missing", ErrorCategory.UNAVAILABLE),
            /** The address of the setup page is not configured. */
            BASE_URL_NOT_CONFIGURED("invitee_setup.base_url_not_configured", ErrorCategory.UNAVAILABLE),
            /** The address of the setup page is not an http(s) URL that the mail may name. */
            BASE_URL_INVALID("invitee_setup.base_url_invalid", ErrorCategory.UNAVAILABLE);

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

        public IdentitySetupException(Code code) {
            super(code, Map.of(), null);
        }

        public Code code() {
            return (Code) errorCode();
        }
    }
}
