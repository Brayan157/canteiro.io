CREATE TABLE platform_owner_mfa (
    user_id UUID PRIMARY KEY REFERENCES app_user(id),
    encrypted_secret BYTEA NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    last_counter BIGINT,
    challenge_hash VARCHAR(64) UNIQUE,
    password_fingerprint VARCHAR(64),
    expires_at TIMESTAMPTZ,
    remember_access BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE TABLE platform_owner_recovery (
    user_id UUID NOT NULL REFERENCES platform_owner_mfa(user_id) ON DELETE CASCADE,
    code_hash VARCHAR(64) NOT NULL,
    PRIMARY KEY(user_id, code_hash)
);

-- JWT validation and session renewal both require a live refresh session.
UPDATE refresh_token SET revoked_at = CURRENT_TIMESTAMP, version = version + 1
 WHERE revoked_at IS NULL AND user_id IN (
    SELECT user_id FROM platform_user WHERE global_role = 'PLATFORM_OWNER'
);
