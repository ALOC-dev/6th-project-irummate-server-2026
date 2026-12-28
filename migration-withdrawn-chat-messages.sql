-- Run after deploying the withdrawal cleanup to every server instance.
UPDATE chat_messages AS message
SET message = '탈퇴한 사용자의 메시지입니다.'
FROM users AS sender
WHERE sender.id = message.sender_id
  AND sender.status = 'WITHDRAWN'
  AND message.message <> '탈퇴한 사용자의 메시지입니다.';
