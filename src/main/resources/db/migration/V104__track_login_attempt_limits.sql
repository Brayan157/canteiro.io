CREATE TABLE login_attempt_limit (
    scope VARCHAR(8) NOT NULL CHECK (scope IN ('ACCOUNT', 'ORIGIN')),
    subject_hash CHAR(64) NOT NULL,
    attempts INTEGER NOT NULL CHECK (attempts >= 0),
    blocked_until TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (scope, subject_hash)
);

CREATE INDEX ix_login_attempt_limit_expires ON login_attempt_limit (expires_at);
