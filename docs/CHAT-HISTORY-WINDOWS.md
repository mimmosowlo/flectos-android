# Android chat history windows

DM and group screens now materialize one Room window of at most 100 message rows.
`MessageWindowQuery` orders by `(createdAt,id)`, including at equal timestamps.
The UI keeps LazyColumn and stable message keys; it does not accumulate old pages.

- Initial load follows the latest messages, or centers a requested search target.
  A DM can instead center its first unread message, including a never-opened
  conversation whose last-read/last-sent boundary is zero.
- Older/newer buttons seek across the current edges. Older lands at the end of
  the preceding page; newer lands at the start of the following page.
- Reading away from the live tail freezes its lower boundary. Incoming messages
  do not force a historical reader to the end. The latest button resumes following;
  sending a text or attachment also selects the latest window.
- Reply quotes resolve both local event IDs and rumor IDs inside the active
  conversation, including targets outside the current window. A missing target
  leaves the existing page and displays an error.
- The unread boundary, first unread ID and unread total come from the complete
  conversation in SQL, not the materialized page. An own message from another
  device still advances the boundary.
- Account changes continue to recreate the app/database; switching group pages
  clears the previous conversation window before loading another.

Room version 20 adds only `index_messages_conversationId_createdAt_id`, through
`MIGRATION_19_20`. No rows or columns are changed and no destructive migration is
introduced. The backup metadata also reports version 20; canonical table names,
entity properties, ciphertext fields, and the merge/INSERT OR IGNORE restore
format stay unchanged. An older APK cannot simply reopen a version 20 database:
release recovery must move forward or retain a compatible schema reader.

Tests cover equal timestamps across 637 rows, bounded 1,001-row conversations,
reply/search lookup, unread state outside the current page, incoming messages,
deletions/backfill, conversation switches, and upgrade from the exported version
19 schema. `MessageWindowSqlcipherTest` additionally exercises upgrade and DAO
restore on a real encrypted file. It passed on an isolated API 36 x86_64 emulator
using native SQLCipher; a temporary external Gradle init script selected that ABI
for the test build. Shipping debug/release builds remain arm64-v8a. JVM tests do
not stand in for native encryption or visual/IME/scroll verification on a phone.
