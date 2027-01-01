BEGIN;

ALTER TABLE chat_rooms ADD COLUMN IF NOT EXISTS closed_at TIMESTAMP;

CREATE INDEX IF NOT EXISTS idx_chat_rooms_retention
    ON chat_rooms (status, closed_at, id);

CREATE INDEX IF NOT EXISTS idx_chat_messages_retention
    ON chat_messages (room_id, created_at, id);

COMMIT;
