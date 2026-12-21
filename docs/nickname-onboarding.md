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

Withdrawal clears nickname to null and releases the name. The frontend should display
its withdrawn-account label based on user status. Existing administrator nicknames stay intact.
Certification submission still permits null nicknames. Both new recommendation queries and
existing candidate eligibility queries exclude null nicknames. Response DTOs retain null values.

## Deployment

1. Back up the database and pause application writes during deployment.
2. Run migration-nickname-onboarding.sql. Do not run the older migration-nickname-unique.sql
   as a substitute: it changes duplicate active names. The new migration aborts on duplicate
   active names if no index exists, preserving administrator nicknames for manual review.
3. Deploy all onboarding changes together before restoring writes.
4. Disable profile nickname consent in the Kakao console after deploying the tolerant login.
5. Deploy frontend null-nickname detection and basic information -> optional certification -> nickname flow.

SQL is supplied for manual execution; no live database or Kakao console settings were changed.
