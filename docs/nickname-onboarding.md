# Nickname onboarding

New Kakao and Apple users start with nickname null. Provider nicknames are ignored.
Kakao login accepts missing account/profile objects; the provider ID remains required.
PATCH /api/users/me accepts a nickname once: 2-10 Korean syllables, ASCII letters or digits.
Whitespace and special characters are rejected, without trimming. Duplicate comparison remains
case insensitive, consistent with the existing unique index.

A duplicate produces 409 DUPLICATE_NICKNAME, including database unique-index conflicts.
Setting any nickname when one already exists produces 409 NICKNAME_ALREADY_SET.
Omit nickname (or send null) to update profileImageUrl independently. A rejected PATCH is atomic.
Concurrent requests for the same user are serialized with a database row lock.

Withdrawal clears nickname to null and releases the name. Existing administrator nicknames stay intact.
For the signed-in user, use status WITHDRAWN for withdrawal and a null nickname on an
active account for unfinished onboarding. For other users, display "탈퇴한 사용자"
only when the corresponding flag is true. A null name alone is ambiguous.

| Response | Display name | Withdrawal flag |
| --- | --- | --- |
| Chat message event | senderName | senderWithdrawn |
| Recruitment list, detail, bookmarks and history | authorNickname | authorWithdrawn |
| Recruitment participant, blocked user | nickname | withdrawn |
| Match card | name | withdrawn |

Hidden or blocked recruitment history entries keep their existing masking and do not
disclose withdrawal (flag defaults to false). Match cards still exclude withdrawn users.
Chat events reflect the sender's status at delivery time and are not updated retroactively.
Certification submission still permits null nicknames. Both new recommendation queries and
existing candidate eligibility queries exclude null nicknames. Response DTOs retain null values.

## Deployment

1. Back up the database and pause application writes during deployment.
2. Run migration-nickname-onboarding.sql. Index creation fails on duplicate active
   names and rolls back the transaction, preserving administrator nicknames for manual review.
3. Deploy all onboarding changes together before restoring writes.
4. Disable profile nickname consent in the Kakao console after deploying the tolerant login.
5. Deploy frontend null-nickname detection and basic information -> optional certification -> nickname flow.

The test deployment workflow does not apply this SQL. Verify the target database
separately. Expect YES, a valid unique index on lower(btrim(nickname)) excluding
WITHDRAWN accounts, and zero remaining withdrawn names.

```sql
SELECT is_nullable FROM information_schema.columns
WHERE table_schema = current_schema() AND table_name = 'users' AND column_name = 'nickname';
SELECT indisvalid, pg_get_indexdef(indexrelid) FROM pg_index
WHERE indrelid = 'users'::regclass AND indexrelid = to_regclass('uk_users_nickname_live');
SELECT count(*) FROM users WHERE status = 'WITHDRAWN' AND nickname IS NOT NULL;
```
