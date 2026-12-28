# Known Pre-Existing Unit Test Failures (Windows)

Running `:app:testDebugUnitTest` on an unmodified checkout of upstream `bitchat-android` (`f6bfceac`) produces **29 pre-existing failures** out of 49 tests across the 6 classes below:

| Test Class | Failures | Root Cause on Windows |
|---|---|---|
| `ConversationDatabaseTest` | 12 | `SQLiteCantOpenDatabaseException` / `SQLiteReadOnlyDatabaseException` on file-backed Robolectric SQLite databases |
| `ConversationRepositoryTest` | 2 | Downstream `NullPointerException` / `AssertionError` from `ConversationDatabase` failing to open on Windows |
| `IncomingMessageAdmissionTest` | 7 | Downstream `AssertionError` from `ConversationDatabase` failing to open on Windows |
| `MediaSendingManagerMigrationTest` | 6 | Downstream `AssertionError` from `ConversationDatabase` failing to open on Windows |
| `PrivateChatSheetSendRobolectricTest` | 2 | Downstream `AssertionError` from `ConversationDatabase` failing to open on Windows |
| `NostrDirectMessageHandlerTest` | 1 | `kotlinx.coroutines.TimeoutCancellationException` (`private messages use authenticated rumor time instead of randomized gift wrap time`) |

- **Total**: `29` failures verified on clean upstream `HEAD` (`f6bfceac`).
- **AidLink tests** (`RoomConflictResolutionTest`, `GridProjectionTest`) use Room's in-memory database and pure-Kotlin JVM tests and are unaffected (`100%` pass rate).
- **Linux / CI**: Upstream CI runs on Linux where Robolectric's file-backed SQLite driver does not hit Windows path/locking errors.
