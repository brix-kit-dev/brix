-- Identity-auth M1 slice 4, point 2 (RFC-023; identity-auth BRX-IA-CRED-002 and BRX-IA-RECOVERY-001, multi-tenant
-- §6.1): the passkeys of the platform administrators and the hashes of their recovery codes. Both belong to the grant,
-- not to the identity, whose staff login has credentials of its own: they refer to sys_platform_admin and go with it.
--
-- This only adds: the version before it runs on these tables as it did.
--
-- The new column and the references lock sys_platform_admin, and logins at the platform console wait until this
-- commits. While it waits for the lock itself, it holds them up too; so it gives up after 10 seconds, and the next
-- start runs it again.

SET LOCAL lock_timeout = '10s';

-- The administrator as authenticators know them (WebAuthn's user handle): 64 random bytes in base64url. An
-- authenticator keeps one passkey for each user handle of a site, so this is made once and never changes.
ALTER TABLE sys_platform_admin
    ADD COLUMN webauthn_user_handle VARCHAR(86),
    ADD CONSTRAINT uk_sys_platform_admin_webauthn_user_handle UNIQUE (webauthn_user_handle);

-- credential_id and attestation_object are base64url. A credential id has at most 1023 bytes (WebAuthn Level 3 §4); the
-- attestation object is the authenticator's own from the registration and holds the public key.
CREATE TABLE sys_platform_passkey (
    id                 BIGINT        NOT NULL,
    identity_id        BIGINT        NOT NULL,
    credential_id      VARCHAR(1364) NOT NULL,
    attestation_object TEXT          NOT NULL,
    transports         VARCHAR(255)  NOT NULL,
    signature_count    BIGINT        NOT NULL,
    backup_eligible    BOOLEAN       NOT NULL,
    backed_up          BOOLEAN       NOT NULL,
    label              VARCHAR(64)   NOT NULL,
    created_at         TIMESTAMPTZ   NOT NULL,
    last_used_at       TIMESTAMPTZ,
    CONSTRAINT pk_sys_platform_passkey PRIMARY KEY (id),
    CONSTRAINT uk_sys_platform_passkey_credential UNIQUE (credential_id),
    CONSTRAINT fk_sys_platform_passkey_admin FOREIGN KEY (identity_id)
        REFERENCES sys_platform_admin (identity_id) ON DELETE CASCADE,
    CONSTRAINT chk_sys_platform_passkey_signature_count CHECK (signature_count >= 0)
);
CREATE INDEX idx_sys_platform_passkey_identity ON sys_platform_passkey (identity_id);

-- code_hash is the SHA-256 of the code in base64url; the code itself is nowhere.
CREATE TABLE sys_platform_recovery_code (
    id          BIGINT      NOT NULL,
    identity_id BIGINT      NOT NULL,
    code_hash   VARCHAR(43) NOT NULL,
    used_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT pk_sys_platform_recovery_code PRIMARY KEY (id),
    CONSTRAINT uk_sys_platform_recovery_code UNIQUE (identity_id, code_hash),
    CONSTRAINT fk_sys_platform_recovery_code_admin FOREIGN KEY (identity_id)
        REFERENCES sys_platform_admin (identity_id) ON DELETE CASCADE
);
