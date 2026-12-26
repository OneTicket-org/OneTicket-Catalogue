-- Keyset pagination by title (event list) and by name (venue list): the sort column, then id ([API-35]).
CREATE INDEX events_title_id_idx ON events (title, id);
CREATE INDEX venues_name_id_idx ON venues (name, id);

-- Expired idempotency keys are deleted on every claim ([API-27]).
CREATE INDEX idempotency_keys_expires_at_idx ON idempotency_keys (expires_at);

-- The domain invariant, also enforced by the database: sales open before the event starts.
ALTER TABLE events
    ADD CONSTRAINT events_sales_open_before_start CHECK (sales_open_at < starts_at);
