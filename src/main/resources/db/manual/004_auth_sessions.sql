BEGIN;

CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE refresh_tokens
    ADD COLUMN session_id UUID;

UPDATE refresh_tokens
SET session_id = id,
    is_revoked = TRUE;

INSERT INTO auth_sessions (id, user_id, expires_at, revoked_at)
SELECT session_id, user_id, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM refresh_tokens;

ALTER TABLE refresh_tokens
    ALTER COLUMN session_id SET NOT NULL;

ALTER TABLE refresh_tokens
    ADD CONSTRAINT fk_refresh_tokens_auth_session
    FOREIGN KEY (session_id) REFERENCES auth_sessions(id);

CREATE INDEX idx_auth_sessions_user ON auth_sessions(user_id);
CREATE INDEX idx_auth_sessions_expiry ON auth_sessions(expires_at);
CREATE INDEX idx_refresh_tokens_session ON refresh_tokens(session_id);

COMMIT;
