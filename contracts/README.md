# Shared task contract — synthetic projection v1

This is a test contract between the existing web client and the native sandbox. It is **not a new Firestore schema, import/export endpoint, migration, authentication substitute or network adapter**.

| Field | Existing semantics / projection |
| --- | --- |
| `id` | Firestore document ID as a view/projection field; do not write it as a new production schema field. Stable during complete/reopen. |
| `userId` | Existing authenticated Firebase UID in production. Fixtures use clearly synthetic owners only; never infer authorization from this client field. |
| `text` | Literal Unicode, 3–500 UTF-16 code units as the current JS/Kotlin length rule; no HTML execution/translation. |
| `completed` | Boolean, not an additional Kanban status. |
| `order` | Finite numeric ordering. New pending task: max pending order (floor 0) + 1000. Changed completion state: min target-state order − 1. Deterministic fixture ID tie break. |
| `timestamp` | Existing created-at Firestore instant projected as `{seconds, nanoseconds}`. Android demo uses its local clock; production creation must retain the existing server timestamp semantics. |
| `dueDate` | Same instant projection or explicit null. Date grouping uses the chosen local time zone, not naive UTC ISO date slicing. |
| `priority` | Preserve existing priority; demo creates `none`. |

`task-v1-fixtures.json` contains eight synthetic records: seven owner-A tasks, one owner-B task for isolation, null dates, a literal markup-looking title and a beyond-five-items due task. The due instant **2026-12-31T23:15:00Z** is **2027-01-01 00:15 Europe/Madrid**. No real user content or API snapshots are included.

Kotlin's strict codec is for the local sandbox only, with schemaVersion 1, duplicate/foreign-owner rejection and bounded file size. A future Firebase adapter must read actual SDK timestamps, preserve unknown server fields by field-scoped updates, and test account ownership, history, ordering and errors against emulators before production connection.

The JS contract test hydrates fixture timestamps and invokes the existing web `Validator.task` and `applySnapshotChanges`; it does not replace web source or claim an actual Android-to-web synchronization round trip. Changing this fixture cannot bypass the existing independent client checks.

## Native Firebase adapter compatibility (AN-02a)

The separate emulator-only module reads real Android `DocumentSnapshot`/`Timestamp` values and
reuses `TaskRecord` and `TaskOperations` source. Create uses `serverTimestamp`, completion/reopening
uses the existing target-state minimum-order rule, and edit/delete have matching history action
strings. Field-scoped edits preserve timestamps, identity, optional priority and unknown server fields.
Synthetic test rules enforce authenticated ownership; client `userId` alone is never authorization.
A real pinned Web SDK/Android SDK round trip supplements the original pure projection fixtures.
This does not authorize production rules/schema changes, user-data migration or Google login.

Firestore network evidence distinguishes SDK timestamp representation from persisted precision:
[Firestore dates are stored to microseconds](https://firebase.google.com/docs/firestore/manage-data/data-types),
with any finer fraction rounded down by the database. The network fixture uses nanos `123456000`
(a genuine sub-millisecond fraction), captures the exact server read-back before native editing and
compares seconds/nanoseconds unchanged afterward. It never normalizes the assertion to JavaScript
Date milliseconds or to the UI's minute display. The SDK-neutral local codec still preserves every
provided nanosecond in its synthetic projection tests; this does not promise finer database storage.


### Native read/search projection
The existing web's search uses trimmed case-insensitive literal substring matching of task text or
history taskText. The native bounded dataset preserves this behavior across Pending/Completed/History,
never treating markup as rendered HTML. For history, the server query uses the exact authenticated UID
and inclusive 30-local-calendar-day lower cutoff from the web initial query, ordered by timestamp
newest first; the client validates ownership and compares seconds/nanos, retaining deterministic IDs
for ties. Test limit 500 fails closed. This is read-only and does not execute the web's cleanup or
clear-history operation. Real Firestore indexes/rules and production-scale pagination remain deferred.


### Manual native pending order
The bounded complete confirmed owner list is the ordering input. A single neighboring movement
writes only changed integer `order` positions of pending tasks, normalized 0..n−1, matching the web's
field-only numeric order contract; completed tasks and history remain unchanged. The existing web
can normalize partial displayed IDs, which is not reproduced: native requires an empty search and
the complete confirmed list. The owner query is verified before the transaction; the transaction
reads all known owner documents (including completed) and compares membership, owner, completion,
order before writes. Android transaction APIs cannot transactionally query unknown new documents;
compatible newly created pending tasks append at ≥1000. Server read-back checks the known intended
result and appended pending suffix, surfacing later changes rather than mislabeling confirmation.
This does not change server schema or rules and is not a production-wide serialization guarantee.


### Injectable native client boundary
`:clientCore` owns the SDK-neutral task/wire projection, session-generation contract and shared
Compose/ViewModel state. `:firebaseClient` implements the task repository with supplied Auth/Firestore
clients; no endpoint/configuration discovery. The emulator launcher alone creates its fixed local
backend. The separate production-candidate launcher is unconfigured and has no provider, network
permission or backend factory invocation. A UID must be an accepted explicit login result (not a raw
SDK callback) before task/history state is loaded; signout or unexpected/old callbacks cannot publish
another session. Production actual UID/config/signing, rules/indexes, durable sync and pagination are
still acceptance gates; no data or record schema is changed here.
