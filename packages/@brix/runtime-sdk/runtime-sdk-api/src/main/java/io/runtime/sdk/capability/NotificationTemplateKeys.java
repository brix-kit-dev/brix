package io.runtime.sdk.capability;

/**
 * Stable template keys for managed notification messages.
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public final class NotificationTemplateKeys {

    /**
     * Setup link for the first or a newly created platform administrator; variables {@code setupUrl}, {@code hours}
     * and {@code time}.
     */
    public static final String PLATFORM_ADMIN_SETUP_INITIAL = "platform.admin.setup.initial";

    /**
     * Password reset setup link for an existing platform administrator, who has no password any more.
     *
     * @deprecated since 3.4.0, removed in 4.0.0 (root BRX-RS-CAP-022, CAP-023): Brix does not send it. Whom another
     *     administrator resets gets {@link #PLATFORM_ADMIN_SETUP_ADMINISTRATOR}.
     */
    @Deprecated(since = "3.4.0", forRemoval = true)
    public static final String PLATFORM_ADMIN_SETUP_PASSWORD_RESET = "platform.admin.setup.password-reset";

    /**
     * Setup link that a platform administrator asked for with a recovery code; variables {@code setupUrl},
     * {@code hours}, {@code time} and {@code source}.
     */
    public static final String PLATFORM_ADMIN_SETUP_RECOVERY = "platform.admin.setup.recovery";

    /**
     * Setup link that an operator of the host had sent to a platform administrator; variables {@code setupUrl},
     * {@code hours}, {@code time} and {@code operator}.
     */
    public static final String PLATFORM_ADMIN_SETUP_OPERATOR = "platform.admin.setup.operator";

    /**
     * Setup link that another platform administrator had sent, who has reset what this one signed in with; variables
     * {@code setupUrl}, {@code hours}, {@code time} and {@code administrator}.
     */
    public static final String PLATFORM_ADMIN_SETUP_ADMINISTRATOR = "platform.admin.setup.administrator";

    /** Tells a platform administrator of a login; variables {@code time}, {@code source} and {@code passkey}. */
    public static final String PLATFORM_ADMIN_NOTICE_SIGNED_IN = "platform.admin.notice.signed-in";

    /** Tells a platform administrator of a session ended because it may have been stolen; variable {@code time}. */
    public static final String PLATFORM_ADMIN_NOTICE_SESSION_ENDED = "platform.admin.notice.session-ended";

    /** Tells a platform administrator of new passkeys and recovery codes; variables {@code time}, {@code source}. */
    public static final String PLATFORM_ADMIN_NOTICE_SETUP_COMPLETED = "platform.admin.notice.setup-completed";

    /** Tells a platform administrator of another passkey; variables {@code time}, {@code source}, {@code passkey}. */
    public static final String PLATFORM_ADMIN_NOTICE_PASSKEY_ADDED = "platform.admin.notice.passkey-added";

    /** Tells a platform administrator that a passkey is gone; variables {@code time} and {@code source}. */
    public static final String PLATFORM_ADMIN_NOTICE_PASSKEY_REMOVED = "platform.admin.notice.passkey-removed";

    /** Tells a platform administrator of new recovery codes; variables {@code time} and {@code source}. */
    public static final String PLATFORM_ADMIN_NOTICE_RECOVERY_CODES_REPLACED =
            "platform.admin.notice.recovery-codes-replaced";

    /** Tells somebody that another administrator has ended their access to the platform; variable {@code time}. */
    public static final String PLATFORM_ADMIN_NOTICE_REVOKED = "platform.admin.notice.revoked";

    /**
     * Tells every platform administrator that somebody has become one, too; variables {@code time} and, both as mail
     * addresses, {@code newAdministrator} and {@code addedBy}.
     */
    public static final String PLATFORM_ADMIN_NOTICE_ADMINISTRATOR_ADDED =
            "platform.admin.notice.administrator-added";

    /** Initial invitation link for the first tenant owner. */
    public static final String TENANT_OWNER_INVITATION_INITIAL = "tenant.owner.invitation.initial";

    /** Initial setup link for a pending first tenant owner identity. */
    public static final String TENANT_OWNER_SETUP_INITIAL = "tenant.owner.setup.initial";

    /**
     * Invitation link that a tenant's own staff sends to somebody who is to join them; variables {@code inviteUrl},
     * {@code tenantName} and {@code days}.
     */
    public static final String TENANT_MEMBER_INVITATION = "tenant.member.invitation";

    /**
     * Setup link for somebody whom a tenant's own staff has invited and who cannot sign in yet; variables
     * {@code setupUrl}, {@code tenantName} and {@code days}.
     */
    public static final String TENANT_MEMBER_SETUP = "tenant.member.setup";

    private NotificationTemplateKeys() {
    }
}
