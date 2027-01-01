# Nickname onboarding

New Kakao and Apple identities receive a temporary signup token. The account starts with
nickname null after POST /api/auth/signup succeeds. Provider nicknames are ignored.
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

## Member API access

For an active USER session, `@RequiresOnboarding` checks the following conditions in order
on each request. A failed check returns HTTP 403 with the first applicable code.
The session query reads the current database state, so the user can keep the same access token.

| Required state | Code | Next action |
| --- | --- | --- |
| Current age confirmation | `AGE_CONFIRMATION_REQUIRED` | PUT /api/users/me/age-confirmation |
| Current profile collection consent | `PROFILE_CONSENT_REQUIRED` | Review profile collection consent |
| Current terms of service consent | `TERMS_CONSENT_REQUIRED` | Review terms of service |
| Basic information saved | `USER_DETAILS_REQUIRED` | POST /api/users/details |
| Nonblank nickname | `NICKNAME_REQUIRED` | PATCH /api/users/me |

Apply the annotation to member controllers or individual methods in mixed controllers.
It covers recruitment, bookmarks, participation, chat, surveys, matching and its schedule,
the dormitory calendar, FAQ questions, notifications and push device registration.
STOMP checks the same state when connecting, subscribing, sending and selecting recipients.
Reconnect after completing onboarding. Existing role, certification, period and FAQ consent
checks still apply. ADMIN sessions retain their existing role restrictions.

After basic information is saved, nickname updates and optional certification upload and
submission use `allowMissingNickname = true`. Users can skip certification.
Members missing age confirmation can still access authentication, age confirmation, consent
status, withdrawal, public notices and push device removal.

### Existing accounts

Before rollout apply `migration-consent-v2.sql` to the existing consent schema if needed,
then apply `migration-pending-signups.sql` for new registrations.
The following read-only check counts active members with a completed profile who will need a
consent review. Match both version literals to `ConsentType` when upgrading documents.

```sql
SELECT count(*) AS profiles_requiring_consent_review
FROM users u
JOIN user_details d ON d.user_id = u.id
LEFT JOIN privacy_consents c ON c.user_id = u.id
WHERE u.status = 'ACTIVE' AND u.role = 'USER'
  AND u.nickname ~ '[^[:space:]]'
  AND (c.profile_collection_status IS DISTINCT FROM 'AGREED'
    OR c.profile_collection_document_version IS DISTINCT FROM '2.0'
    OR c.terms_of_service_status IS DISTINCT FROM 'AGREED'
    OR c.terms_of_service_document_version IS DISTINCT FROM '2.0');
```

The app should check GET /api/privacy/consents/me even if basic information or certification
is complete. On a required-consent 403, reopen consent review and compare each required
entry's status and documentVersion with currentDocumentVersion. Ask for explicit agreement.
Use POST /api/privacy/consents/onboarding for existing accounts without a consent row and
PUT /api/privacy/consents/{type} with action AGREE and the current documentVersion for
renewal of existing records. A withdrawn required consent needs support. Recheck the
consents before returning to member screens.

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
