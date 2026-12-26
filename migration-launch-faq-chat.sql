BEGIN;

ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS client_message_id uuid;
CREATE UNIQUE INDEX IF NOT EXISTS uk_chat_message_client_id
    ON chat_messages (room_id, sender_id, client_message_id);

CREATE TABLE IF NOT EXISTS faq_daily_usage (
    usage_date date NOT NULL,
    user_scope bigint NOT NULL,
    used_count integer NOT NULL CHECK (used_count > 0),
    PRIMARY KEY (usage_date, user_scope)
);

COMMIT;
