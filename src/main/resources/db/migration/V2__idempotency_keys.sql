-- Durable idempotency key store for unsafe POSTs ([API-23]--[API-28]).
-- One row per client key; the fingerprint binds the key to a single logical
-- operation (hash of method, URI and body, [API-26]). Retained 24 hours
-- ([API-27]); cleanup runs on insert.
CREATE TABLE idempotency_keys (
    key         UUID         PRIMARY KEY,
    -- Hash of (method, URI, body) so a key is rejected with 422 when the
    -- request changes while the key is kept ([API-26]).
    fingerprint TEXT         NOT NULL,
    -- 'processing' while the first request runs; 'finished' once the
    -- response is stored so retries replay it ([API-25]).
    state       TEXT         NOT NULL CHECK (state IN ('processing', 'finished')),
    -- Complete response of the first request, replayed verbatim ([API-25]).
    status      INT          NOT NULL,
    body        TEXT         NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ  NOT NULL
);
