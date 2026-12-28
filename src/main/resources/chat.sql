CREATE TABLE IF NOT EXISTS dm_threads (
    low_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    high_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    last_id bigint,
    low_read bigint NOT NULL DEFAULT 0,
    high_read bigint NOT NULL DEFAULT 0,
    PRIMARY KEY (low_id, high_id),
    CHECK (low_id <> high_id)
);
CREATE TABLE IF NOT EXISTS dm_messages (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sender_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    recipient_id varchar(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    client_id uuid NOT NULL,
    body text NOT NULL,
    sent_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (sender_id, client_id),
    CHECK (sender_id <> recipient_id AND char_length(body) BETWEEN 1 AND 4000)
);
CREATE INDEX IF NOT EXISTS dm_history ON dm_messages(sender_id,recipient_id,id DESC);
CREATE INDEX IF NOT EXISTS dm_low ON dm_threads(low_id,last_id DESC);
CREATE INDEX IF NOT EXISTS dm_high ON dm_threads(high_id,last_id DESC);
-- Only the backend owner should access these tables in Supabase's public schema.
ALTER TABLE dm_messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE dm_threads ENABLE ROW LEVEL SECURITY;
