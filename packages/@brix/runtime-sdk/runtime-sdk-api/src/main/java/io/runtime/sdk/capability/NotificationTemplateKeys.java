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

    /** Password reset setup link for an existing platform administrator. */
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

    /** Initial invitation link for the first tenant owner. */
    public static final String TENANT_OWNER_INVITATION_INITIAL = "tenant.owner.invitation.initial";

    /** Initial setup link for a pending first tenant owner identity. */
    public static final String TENANT_OWNER_SETUP_INITIAL = "tenant.owner.setup.initial";

    private NotificationTemplateKeys() {
    }
}
