# Task0s native Android — current personal client and isolated test foundations

The owner chose **Kotlin + Jetpack Compose Android-first, with a maintained desktop web client**, on 2026-12-25. The current personal composition and Gravity UI are described in AN-03e through AN-07a below. The original AN-01 section is historical test-foundation documentation, not the current product status.

## What this slice does
- Native launcher, Compose task list, create, complete and reopen.
- A persistent, atomic, app-private **local demonstration store**, with explicit loading/error/empty and failed-save behavior.
- Text remains literal; 3–500-character tasks, bounded 200-item sandbox.
- Shared synthetic task-field fixtures verified independently by Kotlin and the **actual existing web** validation/state helpers.
- Android unit, lint, actual-entry emulator UI, process-death and same-job debug-APK upgrade checks.
- No INTERNET/account/notification/storage/installer permissions, Firebase dependency, analytics, production data, web synchronization, real authentication or external account.
- Existing desktop web runtime and manifest remain byte-identical; Jekyll excludes native sources, fixtures, tests and tooling.

**Label: Taskify · Prueba. Package: es.codeoverdose.taskify.demo.** It is deliberately separate from the future production application ID. Do not enter important real tasks: nothing is uploaded, but uninstalling or clearing this sandbox removes its local data. No demo data is migrated to the real app implicitly.

## Build and CI
Pinned baseline: Gradle **9.6.0** (official distribution SHA-256 `bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01`), JDK **21** (JVM bytecode 17), AGP **9.5.3**, explicit built-in Kotlin / Compose compiler **2.4.20**, Compose BOM **2026.12.00**, Android compile **37.1** / target **37**, min **26**. Android SDK compile platform is **37.1** (required by Compose 1.13.1); the UI/upgrade test system image is stable **36**, distinct from the compile/target SDK, build tools **37.0.0**, command-line tools **24.0 / 17093898** (the emulator action uses the same pinned `latest` alias). Activity **1.13.1**, Lifecycle **2.11.1**, AndroidX runner **1.7.0** / JUnit integration **1.3.0** are pinned. This is a verified stable toolchain baseline, not a promise that versions never change.

The [native CI](../.github/workflows/android.yml) downloads the official Gradle distribution and verifies the committed checksum before executing it. No generated or invented wrapper binary is committed. From an SDK/JDK-equipped machine, use that exact installed Gradle distribution:

```text
gradle -p android --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
gradle -p android --no-daemon :app:connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true -Pandroid.testInstrumentationRunnerArguments.class=es.codeoverdose.taskify.demo.TaskifyJourneyTest
bash android/scripts/check-upgrade.sh
python3 android/scripts/apk-provenance.py
```

The emulator uses the Pixel 2 x86_64 profile, KVM, 2048 MB RAM, a cold boot and the supported `swangle` software GPU backend. ADB starts before the VM. API 37.0's first hosted attempt stayed offline until the 600-second boot timeout **before any app test ran**; that is not evidence of an app crash or UI success. The CI keeps the app/test APKs installed deliberately so the same-job screenshot and in-place upgrade checks can run. Physical Android and API 37 runtime acceptance remain separate from an API 36 emulator pass.

The existing `npm ci`, `npm run check`, browser, dependency-audit, Firestore-emulator and knowledge-impact checks remain required. Native checks **supplement**, never replace, those gates. Standard GitHub-hosted Linux runners only; no paid runner, billing activation or Play account.

CI uploads only the debug APK, public provenance/checksum and synthetic test evidence with 7-day retention. The APK is signed with an **ephemeral CI debug key**: not a release, not a stable cross-run signing identity. The two-version test proves `adb install -r` preservation **within one run with one key** only. A later signed-production update path, secure stable signing ownership and Android-consent behavior remain separate acceptance gates. Never publish a keystore or APK through Pages.

## Data contract and safety
See [the shared field contract](../contracts/README.md). Tests preserve IDs, owner, order, literal task text, null dates, nanoseconds and local date boundaries. This proves compatible **synthetic projections**, not network synchronization. The Android sandbox cannot connect to the web/Firebase and cannot change an existing account.

The repository serializes across instances and confirms exact persisted content before reporting a successful save. AtomicFile is finalized before a separate byte-for-byte read-back (outside the rollback path); the repository also verifies its store contract. A discarded write or failed post-commit read is **unconfirmed**, never described as a guaranteed rollback. Mutations are fenced until an explicit successful local reload; the draft and last confirmed view remain, with no automatic create replay. Corrupt/foreign/duplicate data is an error, not silently cleared or described as empty. Backup and transfer are disabled for the sandbox. Retry does not overwrite a failed load. The demo's successful persisted create
acknowledgement clears the draft and dismisses the real Compose input/IME, so the list remains
available for physical completion/reopen. Failed validation or writes do not trigger that
dismissal or reset. The actual entry test checks invalid draft preservation, no invalid write,
successful acknowledgement and hidden real IME, stable visible checkbox bounds, one physical
tap for each transition, persisted state and recreation. This is separate from the personal app.

## Next independently reviewed slices
1. Supported Android Google authentication and Firebase adapter **designed first**: confirm same project/UID, app registration/certificate configuration, owner isolation, concurrent writes/history/deletion semantics, schema compatibility and bounded free quotas. No production configuration, rules or real-data writes without scoped authorization.
2. Stable production application ID/signing custody and reproducible signed artifacts; two-APK upgrades preserving synthetic state. Do not reuse or promise the sandbox's ephemeral signing identity.
3. Real per-account offline/reconnect and explicit pending vs confirmed state, account-switch/logout cleanup, conflict/deletion and failure recovery.
4. Calendar/Kanban/localization on Android and compatible desktop operations using shared contracts; Android-only widgets/reminders need not be duplicated on PC. Background notification/alarm permissions and timing limits need their own design.
5. Full native core and desktop regression, installed-device acceptance and recovery. Physical Android and real Google sign-in are not demonstrated by an emulator.

**PWA investment is frozen**, not destructively removed. Existing manifest/install controls remain to preserve published identity and release-integrity checks. No service worker/offline-web expansion or TWA/Capacitor work is planned under the new decision.

Sources: [AGP 9.5 compatibility](https://developer.android.com/build/releases/agp-9-5-0-release-notes), [Compose BOM](https://developer.android.com/develop/ui/compose/bom), [Firebase Google auth](https://firebase.google.com/docs/auth/android/google-signin), [Android signing](https://developer.android.com/studio/publish/app-signing), [GitHub public-runner billing](https://docs.github.com/en/actions/concepts/billing-and-usage).

## AN-02a — real Firebase SDKs, isolated local emulators only

The `firebaseSandbox` module is a **second, emulator-only test APK**, not production Android login.
Its explicit `Taskify · Emulador` identity and banner distinguish it from both the no-network AN-01 demo
and the eventual production app. It refuses non-Android-emulator hardware. There is no production
constructor, endpoint override, Google OAuth UI, Google-services plugin/config or release variant.
Firebase is manually initialized with fake options for `demo-taskify-native`, then Auth/Firestore are
pointed to fixed `10.0.2.2:9099/8080`; the host services bind only runner localhost. The original
`app` module still has no Firebase dependency or INTERNET permission.

This slice supplies a functional native screen with two clearly synthetic **test-account** choices,
sign-out, a full owner-scoped task list, create with optional local date, edit, complete/reopen and
confirmed deletion. Writes use server creation timestamps; field-scoped updates preserve existing
created time and unknown server fields. Compatible history actions are written atomically alongside
mutations. Server snapshots, session generations, loading/error states and uncertain-result fencing
prevent a cached/incomplete list being called empty or an old account's result appearing in the new
session. The bounded test list fails clearly above 200 tasks; it does not silently paginate away data.
New dates use the device time zone; malformed, out-of-window, DST-gap and ambiguous wall times are
rejected rather than silently reinterpreted. No production schema or retention policy is changed.

### Evidence required (not asserted until CI executes)

- Native build/JVM/lint/actual API 36 emulator UI and SDK integration, including A→B→A sign-out,
  list beyond five items, create/edit/complete/reopen/delete, timestamps, unknown-field preservation,
  foreign read/write denial and server-unavailable versus empty/retry.
- A real browser using the same pinned Firebase Web SDK 9.23.0 first updates a local fixture; native
  reads/mutates it; the browser then verifies native results and history. Existing web Validator/task-state
  helpers check the returned projection. This is **not the published web application's Google sign-in**.
- Local test rules in `firebaseSandbox/emulators/` are never deployed; their success says nothing about
  the unknown production rules. Fresh Auth/Firestore emulators are destroyed at the end; no debug logs,
  passwords, tokens or account database are uploaded.
- Both APKs' provenance, the unchanged AN-01 UI/upgrade suite, existing web security gates and all 41
  public web asset hashes/real Jekyll isolation remain required. CI runs on standard public-repo runners.
- The emulator-only APK is not useful on Pako's phone and is not delivered as a real account app.
  Google Credential Manager/Firebase registration, certificate ownership, stable signing, production
  rules compatibility and actual account-safe offline synchronization remain separately accepted work.

### Minimum web-quality native acceptance queue

Do not stop at an accumulating collection of demos. AN-02a makes the adapter/session path testable before
connecting any real account. Next cuts must bring the supported Google account/UID and one production
client configuration through its scoped approval gate; complete core task parity (date/edit/delete,
order, search and history), then stable signing/upgrades, recoverable per-account offline/sync and
mobile UX/accessibility/error quality. Calendar/Kanban remain later native-first features, with a
compatible maintained PC client. Preserve real tasks and the existing web entry throughout.
No new account, registration, permission, backend-rule deployment, credential, charge or Play Store
publication is implicit in a successful emulator test.

Sources checked 2026-12-26: [Auth Emulator](https://firebase.google.com/docs/emulator-suite/connect_auth),
[Firestore Emulator](https://firebase.google.com/docs/emulator-suite/connect_firestore),
[Android Google sign-in](https://firebase.google.com/docs/auth/android/google-signin),
[Firebase Android releases](https://firebase.google.com/support/release-notes/android).


AN-02a failure invariants: the 20-second SDK confirmation deadline is an ordinary confirmation error,
not lifecycle cancellation. Original write Tasks remain retained per UID after timeout; a fresh server
read does not unlock another write until the original Task settles. A confirmed late success is
reconciled by explicit server reload and clears its original draft/dialog without generating a new ID
or replaying. This in-process test fence is not crash-durable production sync. Detached-listener and
operation generations reject queued stale callbacks. Text-only edits omit the dueDate field entirely
when the user has not changed it, preserving overdue timestamps, seconds/nanoseconds and concurrent
server changes rather than reparsing a minute-formatted display.

The SDK-neutral TaskRecord/TaskCodec source now lives once in `android/shared/src/main/kotlin`; both
native modules add that directory through AGP 9.5's supported `kotlin.directories` DSL. No copied or
generated divergent model is versioned, and neither module imports the other module's UI/storage.

The per-UID WriteFence belongs to the singleton emulator backend, not a screen/adapter instance:
finishing and relaunching an Activity cannot lose an unfinished SDK Task within the same process.
A successful commit is retained until its following server read reconciles the UI; read failure
must not leave an acknowledged creation's draft ready for duplicate submission.

Form/reset acknowledgements are monotonic ViewModel events consumed by the current composition, not
callbacks holding an obsolete remembered draft. The consumed event generation is itself saveable:
rotation during an acknowledgement clears the correct draft, while rotation after a completed save
does not erase a newly typed draft.

Firebase Auth 25.0.0 carries Kotlin metadata 2.4. The build therefore explicitly pins the supported
higher built-in Kotlin Gradle plugin and matching Compose compiler to 2.4.20, using AGP's documented
buildscript upgrade mechanism (no kotlin-android plugin or metadata-version-check suppression).
Both official Maven POMs were checked; hosted CI must validate the resulting toolchain.

Native CI cancels superseded candidates only within the same pull-request workflow/ref group.
Main validation is never cancelled by this setting, and the final reviewed SHA must still complete
all existing and new gates. This avoids serializing obsolete emulator runs ahead of the current fix.


## AN-02b — core browsing parity and mobile UI (emulator only)

The native Firebase screen uses the existing desktop dark palette (background #141625, cards #1E2139,
accessible lighter purple accent), persistent app header, explicit emulator badge, separate account card,
compact task cards, Pending/Completed/History tabs, search, result count, labeled edit form and readable
loading, empty, connection-stale and error states. When entering an edit from a task card, the editor
scrolls into view. No dependency, endpoint, permission, production login or desktop asset changed.

- Search trims and lowercases with a language-independent Unicode mapping (like the web's literal
  case-insensitive substring behavior; no accent removal, regex, HTML, server calls per key or fuzzy
  matching). It filters the complete confirmed owner task dataset already loaded (bounded 200) and
  retains the term across tabs/rotation but clears it with the session.
- History is read-only, owner-filtered on the server and checked again in the native projection. Its
  initial cutoff is 30 local calendar days ago (the web initial-query behavior, including DST),
  inclusive by exact timestamp, newest first with deterministic ID tie-break. The full test window
  is bounded at 500 records; over-limit results are an explicit error, never a silently clipped list.
  A fresh server read on entering or refreshing precedes the history watch; only confirmed server
  snapshots replace the view. Task and history reads reject server responses with local pending
  overlays as well as cache responses. Cache or pending metadata leaves only the last confirmed
  records visible, explicitly labeled stale; definitive empty/missing-match messages are suppressed,
  and task writes are disabled until a current confirmed snapshot returns.
  Switching tabs/accounts cancels the query/listener and invalidates stale callbacks. No automatic
  retention cleanup or historical deletion is performed; the desktop's later load-more implementation
  may read outside its initial 30-day window, and that bug is not reproduced. Production composite
  index, security rules, unbounded/paginated history and retention remain separate acceptance work.
- Actual API36 journey must verify Unicode/literal search beyond five items in Pending/Completed,
  rotation, different accounts, seven history fixtures in reverse time order, excluded old and
  foreign history, live server-confirmed history write, offline error/retry, and unchanged previous
  CRUD/date/recovery cases. The pinned Web SDK seeds these synthetic histories using the same Auth
  accounts, then checks the exact read-only window, old row still present and native live-proof row.
  UI evidence waits for composition idle and asserts the header/account are displayed before the
  entry capture; a distinct frame is checked, alongside the actual task and history screenshots.
- At AN-02b manual ordering was intentionally the **next bounded product slice** (implemented in AN-02c below). The web implementation
  normalizes visible IDs, including partial lists; native must define full pending-list ordering,
  concurrent modifications, confirmed server writes and owner/session failure behavior before it
  exposes order controls. Do not claim that the entire web application already has native parity.


## AN-02c — manual pending order and input polish (emulator-only)

- Pending cards now have labeled, minimum-48dp up/down movement controls, with first/last boundaries
  disabled. Controls are absent for completed/history/filtered/stale lists; only a full confirmed
  bounded dataset and empty (trimmed) search are eligible. The VM compares the visible snapshot
  against its latest confirmed snapshot before accepting the action.
- One neighboring swap produces unique integer positions 0..n−1 for the whole pending list, compatible
  with the existing web order writes. Completed rows, creation/due timestamps including precision,
  text, ownership, unknown server fields and history are not written by reorder. Only changed order
  fields are written; no optimistic local reorder, task recreation, deletion or hidden extra history.
- The adapter performs a complete confirmed owner read (limit 201 rejects >200) and compares all
  known IDs/owners/completion/order. A one-shot prepared operation reads every known document,
  including completed tasks, inside the Firebase transaction and checks those same fields before
  any write, including SDK retries. A concurrent reopen/reorder/delete of a known document rejects
  stale intent; unrelated text/date/extension edits are preserved. The captured UID/generation and
  backend write fence still apply. A timeout never proves rollback; explicit server reload is needed.
- [Android Firestore Transaction.get](https://firebase.google.com/docs/reference/android/com/google/firebase/firestore/Transaction)
  reads individual document references, not a transactional owner query. The preflight checks full
  membership at that moment; the transaction cannot exclude a new document inserted subsequently
  outside the known set. Compatible new task creation appends at order ≥1000, above the normalized
  0..199 positions. After commit the full server read verifies the intended known order/status/IDs
  and permits only new pending records at order ≥1000 after the expected prefix; unknown completed
  or low/tied/fractional suffix records also count as conflicts. Any other concurrent change shows the actual server
  order with an explicit message rather than claiming the requested order is current. This is not
  a serializable global list lock, production pagination, cross-client lock or crash-durable retry.
  If a previous successful SDK write survived a ViewModel or session change but its exact operation
  intent did not, reload confirms the current server data and unlocks edits without claiming that
  lost ordering intent is current. Same-session recovery still checks the captured order plan.
- The familiar keyboard is now dismissed when switching tabs, clearing search, submitting or
  cancelling/editing a task, reordering and signing out. The history evidence asserts the header,
  history-window title and hidden keyboard at capture; the order screenshot shows controls.
- Real Web SDK batch writes seed a dedicated synthetic B pending order (4 pending, 1 completed),
  then Android moves two neighbors and the Web SDK checks the exact final query order, no dropped
  records/history and all non-order fields. Android also runs the actual transaction after a
  deliberate out-of-band completion change following successful preflight, checks no partial
  changes, checks a real new compatible append after preflight remains untouched (then restores the
  test fixture by reversing the move and removing only its synthetic extra), rejects replay/foreign/
  stale-session/filtered/boundary operations, and keeps all earlier
  CRUD/search/history/owner/offline tests. Unit coverage verifies 200/201 bounds, tie handling,
  post-read concurrent changes and exact minimal updates.
- Date entry remains the existing validated local date/time text input. A future native calendar/time
  picker must preserve a previously stored date/time instant and precision unless the user explicitly
  changes it, including DST ambiguity/gaps and date boundaries. Do not replace a date-only web value
  or existing timestamp with an implicit midnight/UTC conversion in this reorder slice.


## AN-03a — reusable native client and an unconfigured production candidate

This is the intermediate architecture cut needed to turn the isolated Firebase test UI into a real
Android client without weakening its safety boundary. It is not another independent mock of the task UI.

- `:clientCore` is an Android library with no Firebase, provider or network permission. It contains
  the existing Compose task screen/theme, SDK-neutral session generations, task/history/search/order
  projections, date validation, recovery presentation and injectable `ClientSession` /
  `ClientTaskRepository` contracts. Both app launchers use the same `TaskifyApp` and ViewModel.
  The original TaskRecord/TaskCodec source remains once in `android/shared`; the no-network AN-01 app
  still uses it directly without depending on either new client library or Firebase.
- `:firebaseClient` is the real Auth/Firestore SDK transport returning core projections and closeable
  subscriptions. It accepts explicitly supplied SDK clients and SessionGate/WriteFence, never initializes
  a Firebase project, discovers a host, loads configuration, or chooses production versus emulator.
  Its existing confirmed server reads, bounded lists, field writes, atomic history, order and fences
  remain under the full Firebase Android/pinned Web SDK emulator journey. Three historical evidence
  paths for adapter/order/history projections remain as explicit comment-only relocation pointers to the exact historical commit and sole
  implementations; immutable knowledge records and the knowledge validator are unchanged. Only `:firebaseSandbox`
  initializes the fixed fake project and fixed 10.0.2.2 endpoints, requiring emulator hardware, with
  the same dedicated application ID and backup/network rules.
- The session port exposes only an explicit confirmed UID for the login request, not raw SDK callbacks.
  The shared ViewModel binds attempts/generation and ignores detached callbacks; a late or mismatched
  login cannot select an account or load tasks. The process-lived synthetic emulator gateway keeps
  an outstanding SDK login Task fenced until settlement, exposes only accepted identities, and
  signs out a later unaccepted SDK identity even when no Activity is observing. The real transport
  requires both raw SDK UID and the accepted gateway identity with a fresh process lease for
  every ticket. Attaching a new ViewModel claims a fresh lease for an established identity, so only
  one writable model lease is valid at a time (Activity recreation retains the existing ViewModel).
  A coalesced same-UID login or reattachment cannot reuse the previous lease or saved UI drafts.
  Clearing a ViewModel invalidates its gate/epochs while preserving the established process session;
  a new accepted lease clears the old local view. Even a stale explicit sign-out tap is lease-scoped
  and cannot revoke the newer identity. The gateway alone owns cleanup of its cancelled/stale SDK
  attempt. The per-owner process write fence retains completed writes until a confirmed read of
  their exact generation, rejects a replacement write while any retained entry exists, and rejects
  stale read/recovery receipts rather than consuming another operation. A new model can reconcile
  a settled previous-lease write only as unknown intent, not claim its current success.
  Synthetic JVM tests exercise cancellation/error, same-key stale request, wrong UID/key, lease
  claim/sign-out, old task/history callbacks, cache gating, retained write generations and confirmed
  CRUD via injected ports. Real emulator journeys exercise the
  same extracted ViewModel and transport, not a parallel test-only state machine. The shared search
  field's IME Search action dismisses the keyboard without clearing the query; the actual disconnected
  history test verifies its stale message remains reachable and visible, with no false empty result.
- `:taskify` proposes application ID `es.codeoverdose.taskify` (not a registered/final signing identity)
  and label **Taskify · Candidato**. It uses only `:clientCore` and the same UI, with explicit
  configuration-required entry; there is no Firebase/credentials dependency, network permission,
  provider, config-loading path, fake Google action or synthetic login controls. The unconfigured
  profile never even evaluates its backend factory. Release variant is disabled, backup and transfer
  disabled. Its actual API36 launcher and recreation are checked for the unconfigured state and absence
  of authentication/task controls; APK manifest/resources/signature metadata and screenshot are verified.
  CI records test evidence and public APK digest/certificate only, **does not upload the candidate APK**.
  This debug candidate must not be installed/delivered as an actual signed production app.
- The existing emulator APK stays explicitly local-only. The separate candidate cannot be turned into
  a production client by a runtime flag. The reviewed future configured composition must wire a supported
  gateway and the reusable Firebase transport only under scoped, verified configuration and stable identity.

### Next minimal-usable acceptance gates (not authorized by this architecture change)

1. Implement and test the supported Android Google Credential Manager + Firebase `GoogleAuthProvider`
   gateway in a bounded follow-up. Keep Activity context only for the provider selection, no token logging
   or embedded-WebView OAuth. Account selection cancellation, late SDK success, matching UID/session
   generation, Firebase sign-out and Credential Manager clear state must be tested with synthetic adapters
   before enabling real authentication. The shared transport/session contract is now in place; this change
   intentionally does **not** claim the real provider implementation or launch is complete.
2. Scope one actual configuration/identity approval before connecting: verify existing web Firebase
   project and Google provider, confirm candidate package availability, register the Android app with the
   verified public certificate fingerprints, retrieve verified app configuration, map the Web OAuth client
   ID required by Credential Manager and ensure actual same-account UID. No production rules changes,
   database writes, extra permissions, billing or Play Store in that authorization. Do not copy any real
   authentication/session material into the repo, logs or public CI artifacts.
3. Stable signing identity/custody and versioned release provenance outside public PR CI. Separate verified
   signing/delivery path after two judges and green CI, private APK delivery only, and two real signed
   upgrades preserving state. No new signing key exists in this slice. First physical installation/login
   and Android update consent remain actual security/device gates; no silent install claim.
4. Before real tasks, production-rule/index verification with authorized minimum scope, existing account
   semantics, truthful query pagination beyond 200 tasks/500 history or explicit supported bounds, native
   date/time picker preserving existing instant/DST, reliable account-safe online-only mode or durable
   pending-write/restart reconciliation, error/offline/reconnection and accessible mobile QA. No automatic
   destructive cleanup or data migration. The emulator tests demonstrate the core task features and safe
   browsing/order, but do not prove the final physical/production application or complete web parity.

Sources: [Firebase Google sign-in](https://firebase.google.com/docs/auth/android/google-signin),
[Firebase project setup](https://firebase.google.com/docs/projects/learn-more),
[Android app signing](https://developer.android.com/studio/publish/app-signing). All current checks use
existing free standard CI and synthetic accounts only; no billing, external registration or new authority.


## AN-03b — native Home, modal editor and Taskify personality (emulator only)

The shared Compose client now has a compact Material 3 Scaffold, fixed Taskify top bar, collapsible
search (active query remains visible), account menu with explicit synthetic badge, real tabs, compact
workload/status, and keyed one/two-line task rows. Each row has a minimum 48dp completion control and
a context menu for edit/delete/guarded neighbor order; no permanent action-button row. Full confirmed
pending order is captured at menu opening and revalidated by the existing transaction; filters,
stale data and completed tasks still cannot reorder. A prominent FAB opens a modal create/edit sheet,
and tapping a task title edits it in that sheet. The sheet preserves its saveable draft, date, original
date and operation acknowledgement across recreation, disconnect and errors. It does not dismiss
on an unconfirmed save, or discard a dirty draft by scrim/swipe; explicit cancel is available for
unsent/settled data. A successful form-reset acknowledgement closes it. The optional date text is
confined to the editor, with explicit clear and unchanged dueDate precision; the native civil-date
and time-picker interaction remains a separate next slice (do not reinterpret UTC picker millis as
local time, ambiguous DST, or truncate unchanged timestamps).

The compact welcome and workload text adapt the existing web src/services/messageProvider.js
welcome, total-pending categories and dry sarcasm, using the actual confirmed pending count only.
Normal successful CRUD/reorder feedback adapts its create/completion/reopen/edit/delete/achievement
categories: short original Spanish wording, no third-party assets/voice or imaginary performance
statistics. An event is bound to the accepted lease and unique operation ID after the confirmed
server read-back matches the requested result; a saveable presentation receipt consumes it before
showing a compact dismissible feedback strip. A transient stale snapshot hides that receipt; a
fresh confirmed snapshot must still match the exact intent before any first presentation. The
strip consumes its receipt only after an eligible composition is applied; recreation, dismissal
or subsequent interactions retire only that exact displayed lease/operation and cannot generate
a stale alert about it later. Superseded/unverified status scrolls into view. An SDK-acknowledged but superseded result consumes the submitted draft to
avoid replay, displays the current server list with explicit neutral status and does not claim a
current confirmation. Recovery retains the same intent verifier; a create whose generated ID was
not returned before deadline is honestly unverified, never an invented confirmation. Old/uncertain/
recovered writes and stale/error results do not generate personality success feedback. Error and
retry status stays literal and clear. The theme uses the existing dark
violet palette, legible accents and compact spacing, with no new dependencies, permissions or prod
connection.

Acceptance is the real API36 Home with at least four fully visible, unclipped ordinary rows above
the FAB without scrolling, editor with actual keyboard/focus and retained unsent draft, history,
reorder and distinct actual screenshots. The real test records the measured number of complete
rows, checks contextual controls are enabled and unobstructed by the FAB before touch input, and
exercises the title shortcut. Partial synthetic screenshots are collected on a failed run for
diagnosis without writing a passing receipt or weakening any gate. Existing real SDK/Auth/Firestore/Web SDK journeys remain
and use the new controls; the offline/recreate sheet blocks save, preserves the draft and resumes
only after confirmed connection. Candidate is still unconfigured; AN-01 and all web runtime assets
remain isolated.

### Actual web parity inventory (not a claim of completion)

- Existing web CRUD, due dates, pending/completed/search/history/order and live account isolation:
  native emulator contract and journeys cover the core operations; production identity is not wired.
- Web MessageProvider welcome, workload, successful task action/achievement toasts: selected
  native text feedback now implemented. Upcoming/overdue reminder analysis and foreground messages
  remain to be integrated with actual dates and truthful permission/error states.
- Web Light/Dark/Sepia/Midnight themes and persistent preference: AN-03b used the existing
  dark palette only; AN-03c below now supplies all four and native local preference.
- Actual web history/pending/all-data clear controls and service operations: native bulk cleanup is
  pending a separately reviewed destructive confirmation/progress/recovery design, never exercised
  on actual production records in tests. Foreground due/overdue warnings are not proof of existing
  Android system notification support; native system permissions/reminders/widgets are separate.
- Web date entry and drag order: AN-03c below supplies the native date/time picker; richer
  gesture interaction remains. Current menus supply accessible neighbor ordering without
  introducing destructive swipes.
- Calendar, Kanban, collaboration and complete translation modes remain web placeholders/backlog,
  not delivered web capabilities to pretend native already supports. See the root roadmap.
- Actual Google/Firebase identity, stable private signing/updates, physical device and durable
  restart recovery remain acceptance gates before the personal production APK.


## AN-03c — local civil date/time picker and four native appearances

The modal editor no longer exposes a manual date-format input. It uses a native Material 3
calendar and 24-hour clock (with the native time-input alternative), a clear date action and a
readable optional date summary. A selection remains provisional through both dialogs until the
explicit Apply; Back/Cancel, invalid input, rotation and unsent/offline drafts cannot write data.
The editor captures the device's local zone when opened and displays it in the picker, rather than
silently interpreting a restored draft in a different zone. DatePicker's selectedDateMillis is a
UTC-midnight calendar-day coordinate; convert it to LocalDate in UTC, combine the chosen civil
hour/minute, then apply the selected local zone. Reject local times in DST gaps or ambiguous
overlaps, malformed coordinates, and dates outside today through one year. Unchanged canonical
display text is still the exact previous dueDate contract: text-only edits, picker cancellation,
overdue dates and seconds/nanos remain untouched. A new selection or explicit clear changes only
the dueDate field through existing owner/session/write fences. The existing web contract and
Firebase emulator precision checks remain.

The account menu now offers Light/Dark/Sepia/Midnight appearances based on the four existing
desktop CSS themes. More legible foreground accents/outlines are intentional native adaptations
of those palettes, not changes to the web CSS. The preference is a single validated enum saved in
app-private SharedPreferences, independent of UID, tasks and backend; the default remains Dark.
Changing appearance does not mutate tasks, account state, or Firestore. The Activity reapplies
the current theme's system-bar style on a palette change and when regaining window focus after
dialogs/menus, rather than retaining the old creation-time style. All four palettes have
explicit foreground/background contrast tests and actual API36 screenshots. The test checks
rendered status and navigation inset pixels (at least 3:1 icon contrast in the expected polarity
on the selected background), not solely controller flags, with a bounded wait for SystemUI's
actual surface. Selection is preserved after recreation and a freshly launched Activity; the
synthetic app-private preference file is checked on disk after selection (not a claim of real
process death/physical restart). Midnight is checked again after launching the Activity anew. No new library, network permission or cloud preference transfer.
The unconfigured candidate cannot offer account/settings/task controls and stays fail closed.

Real native journeys exercise a calendar against an unchanged overdue task, cancellation and
recreation while selecting a date, 24-hour clock/alternate native input, explicit persisted clear/read-back with same record and creation
timestamp, actual create/edit date, selected nondefault calendar and provisional time rotation,
expected exact local civil timestamp read back
by the Web SDK, and all four visual themes without account task changes. The Home still must
show at least four fully visible normal rows above the FAB. Screenshot capture now waits for
applied display frames before saving, including the successful personality strip, native calendar,
clock, selected date and each appearance. A transient local Auth SDK error is retried once only through the visible signed-out UI after verifying the error and absence of both accepted and raw account; all successful owner/task assertions remain required. Actual physical-device, broad font-scale/landscape and
Google/Firebase production verification are not claimed. Remaining actual web parity includes
foreground upcoming/overdue notices, bulk cleanup and richer ordering gestures; real auth,
signing/private update and crash-durable operations remain separate gates.


## AN-03d — isolated Google identity preparation (not a configured client)

The standalone `:googleIdentity` Android library supplies the supported Credential Manager +
Firebase GoogleAuthProvider path, compiled against the existing Firebase BoM 35.3.0, stable
Credential Manager / Play-services bridge 1.6.0 and Google ID SDK 1.2.1. These exact Google Maven
artifacts were verified: GoogleID 1.2.1 depends on Credential Manager 1.6.0. **No application has
a dependency on this new library yet**. The existing candidate still fails closed, has no
INTERNET permission, Firebase/credentials configuration or authentication control; the sandbox
still uses only its original fixed synthetic local emulator configuration. No production
Firebase app, OAuth client, provider launch, data access, signing, registration, rules, payment
or new authority is included.

- Future configured composition must inject its already verified FirebaseAuth, exact project and
  Firebase Android application IDs, the verified **Web OAuth client ID** (not the Android OAuth
  client ID), and an active foreground Activity via the weak host. The library neither selects nor
  initializes a Firebase app, chooses an endpoint or reads configuration from the environment.
  Format/package/project equality checks do not prove registration or ownership. It enforces one
  process-owned gateway per injected Auth instance, which must be exclusively used through this
  gateway for authentication; the unrelated emulator and candidate are never wired to it.
- A future explicit sign-in action uses the documented GetGoogleIdOption chooser with
  `filterByAuthorizedAccounts=false` and `autoSelectEnabled=false`; no automatic or silent request
  on startup, attachment, observer, or lease claim. GoogleID 1.2.1's dedicated SiWG option permits
  auto-selection, so this intentionally uses the configurable Google chooser. No automatic
  second prompt or fallback, phone number, linked account, or additional OAuth scope is requested.
  A fresh secure random nonce binds the returned token to that chooser request. The adapter
  checks only the nonce claim locally: **it does not claim JWT signature, issuer, audience or
  server-side nonce verification**. Firebase's actual GoogleAuthProvider credential exchange
  authenticates the exact token. The chosen Google's stable `uniqueId` must match exactly one
  google.com provider-data UID on the authenticated Firebase user, and that result's Firebase
  UID and subject must also match the current raw SDK identity before a process lease can be
  accepted. Never infer ownership from an email address or raw Auth listener; ID token data is
  passed directly to the SDK, not logged, persisted, exposed through an error, or stored in the
  accepted session.
- A selection and SDK exchange occupy one attempt slot. The actual Credential Manager chooser
  is awaited in the process scope: cancelling its caller invalidates the attempt but does not
  cancel/forget the underlying provider, whose suspend wrapper can otherwise suppress late
  callbacks. Back/dismiss returns an actual provider terminal response. Until that response
  (or an already-submitted Firebase Task's terminal callback), the cancelled attempt retains its
  slot; its late proof is never exchanged and no new chooser or credential clear starts early.
  Expected provider failures are typed deferred results, not uncaught failures of the process
  scope.
  If a provider never settles, remain blocked rather than inventing a terminal result or
  force-closing a chooser; physical provider lifecycle/restart recovery remains a future gate.
  Lifecycle/explicit provider cancellation, failure, mismatch or a bounded SDK exchange deadline
  never publishes identity or automatically retries an exchange. Check caller cancellation again
  after foreign SDK reads. Keep the verified SDK receipt private throughout its cancellable
  delivery to the requesting coroutine; no accepted identity, claim or SIGNED_IN state exists
  while that result is queued. After the active caller receives it, revalidate the exact owner,
  UID/provider and cancellation and commit synchronously without another suspension. A stale
  terminal notification cannot sign out a newer confirmed lease. Claim rotates the full lease;
  sign-out revokes only the exact current lease. An unaccepted raw user restored at process start
  fails closed and is cleaned up; durable trusted-session restoration is not implemented.
- Local Firebase sign-out and Credential Manager's app-specific `clearCredentialState()` are
  distinct. The accepted session is fenced immediately, credential cleanup is process-owned,
  and a pending/failed clear or failed raw Firebase sign-out is a specific status that blocks
  new sign-in until an explicit cleanup retry. A cancelled process scope is terminal for this
  gateway: no new chooser or claim, exact cleanup-job generation completion records the failed
  state even if its coroutine never entered the body, and a real process restart is needed.
  Clearing this app's active credential state is
  **not** a claim to sign out of a Google account or revoke its granted permissions. Errors are
  safe categories, not copied provider exceptions; the future configured UI must render truthful
  cancellation, pending and retry states rather than the emulator's test-account wording.

Independent JVM tests exercise the gateway via synthetic ports: exact UID/provider-subject
matching, rejection of foreign/restored identities, one active attempt, chooser cancellation,
late SDK success after deadline and lifecycle cancellation, SDK failure/cancellation, old
callback isolation, same-UID new lease, and distinct app-local/provider cleanup and retry.
Actual API36 instrumentation constructs the pinned Google ID request, checks no auto-selection,
verifies `uniqueId`/nonce decoding and GoogleAuthProvider credential construction locally, and
exercises actual Google SDK Task completion/cancellation with synthetic results only. Its test
manifest removes INTERNET and FirebaseInitProvider; the installed-package test verifies no
network permission, auto-init provider or configured Firebase app in target/test contexts. It NEVER invokes a real provider or sign-in network operation. The same
CI job still exercises the real unconfigured candidate launcher and no-INTERNET APK provenance.
Existing emulator Auth/Firestore and Web SDK compatibility, AN-01 upgrade, security/knowledge
and 41-asset desktop Pages isolation remain required.

Before any real connection: verify the existing web Firebase project, Google provider and
existing account UID, final application ID and stable certificate fingerprints/custody,
approved Android registration and matching Web client ID; deliver a scoped configured
composition separately reviewed, test actual physical Google login and same UID with synthetic
or owner-authorized data, handle consent/cancellation and cleanup recovery, and keep cost zero.
No production-ready APK or successful Google login is claimed in this cut.

Official current references: [Firebase Android Google sign-in](https://firebase.google.com/docs/auth/android/google-signin),
[Credential Manager integration](https://developer.android.com/identity/sign-in/credential-manager-siwg-implementation),
[Credential Manager stable versions](https://developer.android.com/jetpack/androidx/releases/credentials),
[Google ID SDK releases](https://developers.google.com/identity/android-credential-manager/releases),
[Google ID uniqueId property](https://developers.google.com/identity/android-credential-manager/android/reference/kotlin/com/google/android/libraries/identity/googleid/GoogleIdTokenCredential).


## AN-03e — personal composition, no real configured or signed artifact

> Historical composition cut. The original private BuildConfig metadata route described in this
> section was superseded by AN-03f below; do not use the old properties or configure a public build.

The separate :taskifyPersonal application implements the first configured composition path using
the real shared client, exact Google gateway and Firebase transport. The existing :taskify
candidate retains its unconfigured, no-network entry; :firebaseSandbox retains its fixed local
test services and :app retains its separate no-network demonstration.

Only fixtureDebug is available by default. Its package is es.codeoverdose.taskify.personalfixture,
with INTERNET and FirebaseInitProvider removed, visible synthetic-account labels, and a synthetic
in-memory account and task repository in a separate fixture source set. Public CI builds the
actual live composition code alongside this fixture and exercises its shared launcher, model,
lazy task-access boundary, explicit chooser result, account rejection, cleanup failure/retry,
task CRUD and Activity recreation without any actual Firebase app, provider chooser, production
configuration, user account, token, signing key or network request. CI also lists actual Gradle tasks to prove only the expected fixture build variant exists and
verifies enabling without private metadata fails. No fixture or production APK is uploaded by this workflow.

The real personalRelease variant (applicationId es.codeoverdose.taskify) is **disabled** unless
a separately authorized private build explicitly supplies both taskifyPersonalEnable=true and
taskifyPersonalConfigFile as an absolute, canonical regular file outside the entire checkout.
The configured variant is explicitly rejected inside GitHub Actions or another declared CI environment;
this slice supports an independently controlled private build only. Malformed JSON errors must not
quote private values. The maximum 16 KiB JSON file must contain exactly these application-registration facts:

- schemaVersion (integer 1), applicationId, projectId, projectNumber, firebaseApplicationId;
- webOAuthClientId (existing Web OAuth client matching the project number), apiKey (registered
  public-client API key, not service-account/admin authority);
- ownerFirebaseUid and ownerGoogleSubject (the existing authorized Firebase user's actual UID and
  Google provider subject, verified by the project owner/admin rather than email or guessing);
- signingSha256 (the exact SHA-256 of the stable installed application certificate, 64 hexadecimal
  characters). Stable signing custody, registration including the matching SHA-1/SHA-256 and
  the actual owner identity must be verified outside this code before any real connection.

There is no template using real project/owner values, no signing configuration and no release
delivery yet. JSON is encoded into the private build, not a secret-storage or protection mechanism;
client metadata can be recovered by inspecting an APK. Never publish this personal APK or
private build artifacts, generated BuildConfig, logs, private configuration or signing material.
Do not use service-account credentials, enable billing, change rules, add OAuth scopes or
assume the public repository's workflow has authority over the real project. Owner restrictions
are an additional client-side safety check, not server authorization or a replacement for
existing Firestore security rules.

On the real launcher the installed package and single current signing certificate must match the
validated private config, before any SDK initialization or login controls. Invalid configuration
shows a closed state; ordinary startup, Activity attach/recreation, observation and theme changes
do not create Firebase or open Google. The process Application owns the runtime, without retaining an Activity or constructing an SDK
at Application startup. Only the explicit Google button can create the named
FirebaseApp (no default app, FirebaseInitProvider removed) with exact configured options.
An existing, already-confirmed process lease may be claimed without choosing a provider. A
cold SDK-restored Auth user is never trusted; its app-local state and Credential Manager
state must be cleaned before the explicitly requested chooser. Durable silent session restoration
is not implemented; a new process requires explicit Google access. A fresh ViewModel has a
unique non-saved composition namespace, so a restarted numeric lease cannot restore earlier
editor/delete/feedback state; the same retained model still restores on Activity rotation. The wrapper stores no provider ID token, account list or email in its own preferences or logs.
Firebase Auth maintains its own app-private session state; an SDK-restored raw user is not trusted
and app-local sign-out clears the SDK session.

Reject a Google subject other than the configured existing owner's **before** Firebase Auth
exchange, then require the exact owner Firebase UID AND subject from Firebase's successful
server-authenticated result and current raw identity before accepting a lease. A post-exchange
mismatch is cleaned locally and cannot access tasks. The initial correct subject and admin-
verified existing registration/account are necessary, because Firebase sign-in can otherwise
create a user. In particular, if the previously verified owner's provider link or Firebase account is
removed after verification, the SDK could create a different UID before the post-exchange gate
rejects it. No automatic delete or task access follows such a mismatch. No claim is made that locally decoded JWT fields or metadata prove account
ownership. Provider/SDK cancellation, deadline, stale callback, unknown write, sign-out and
credential-state cleanup retain their existing process fences; the personal UI exposes truthful
typed blocked, cancellation and retry states without emulator A/B labels. Real task status and
deletion confirmations explicitly describe the actual server/account, including irreversible deletion;
fixture and emulator dialogs identify synthetic mutations.

Only the exact accepted owner and local generation/lease can obtain the task transport, whose
Firestore instance is lazily initialized with **memory-only** cache. The existing Firebase
adapter independently checks raw UID, confirmed server snapshots, task ownership, write
settlement, recovery and exact intent. The personal UI and desktop share the existing documented
document contracts; public CI's actual local emulator and Web SDK round trip remain mandatory.
This does not prove connectivity/rules/indexes/quotas of the existing real project; the bounded
adapter still rejects lists above 200 tasks or 500 history records rather than silently truncating.

Remaining acceptance before a private functional APK: verify actual Firebase admin access and
existing authorized owner UID + stable Google provider subject, verify the exact external Android registration
and approved stable certificates at zero cost, validate Web OAuth client/app ID/API key, establish
durable owner-recoverable private signing custody and private build/delivery, then test a signed
install and explicit physical Google consent and same UID. A real task read/write must be
separately authorized and verified, not simulated by the fixture. APK update reliability, safe
cold-session restoration, production rules/index compatibility, Android notifications, offline
policy and Gravity design remain subsequent concrete slices. No real Google sign-in, private
signed APK, production data access or complete native parity is claimed here.


## AN-03f — unconfigured unsigned APK template and offline personal provisioning

Historical version-1 baseline; AN-04a below supersedes the compiled delivery version and the synthetic upgrade probe, without changing this provisioning contract.

The release pathway is now split deliberately: publicly reviewed source and CI create a
monolithic, **nondebuggable, unconfigured and unsigned** Android APK; the owner-controlled
private step adds exactly one verified asset to its ZIP, aligns and signs it using the
previously registered stable certificate. No actual project metadata, owner UID or provider
subject, signing secret, Firebase credential or signed personal APK enters public CI.
Use only a successfully reviewed **merged main** run's exact template artifact, never the
PR artifact or an APK from another revision. Nothing is published to Google Play or Pages.

- The default Gradle variant list still contains fixtureDebug only, and both obsolete private
  metadata properties are explicitly rejected. The fixed personalRelease variant is enabled
  only by taskifyPersonalTemplate=true and contains no config asset, no BuildConfig
  metadata field, no signing configuration and no debug key. CI checks the actual unsigned
  APK package es.codeoverdose.taskify, versionCode 1/versionName 0.4-personal, absent
  FirebaseInitProvider and absent config/signature, the exact source SHA and SHA-256.
  Public upload is limited to the verified original version-1 unsigned template and
  provenance. CI's separately compiled synthetic version-2 upgrade probe is never uploaded
  as a delivery template. Future real releases must explicitly increment versionCode in
  reviewed source, not patch the manifest or reuse versionCode with changed content.
- The configured personal launcher reads only the fixed asset
  assets/task0s/personal-config-v1.json, using a 16 KiB+1 bound before strict UTF-8
  decoding. The flat JSON grammar rejects duplicate/escaped-duplicate keys, trailing
  content, malformed bytes, invalid string escapes/control characters, incorrect types,
  numeric coercion, extra keys and mismatched identity fields. The same exact schema and
  package/signer verification from AN-03e applies. No default config, file path parameter,
  external directory, network fallback or auto-init provider. Absence, malformed metadata
  or wrong installed certificate leaves the launcher closed before any SDK object or
  Google action. Only a valid matching config provides the explicit Google button; its
  owner-subject and post-exchange UID/provider gates, lazy FirebaseApp/Firestore,
  memory-only task cache and existing process fences remain unchanged.
- Matching metadata is not enough to authenticate a user, prove real Firebase rules,
  provider linkage or signature registration. The real existing registration and exact
  stable owner certificate, project IDs/Web OAuth client/public-client API key and owner
  UID/provider subject remain separately verified private facts. The asset is extractable
  from the resulting APK: never put a service-account key, refresh token, signing password
  or keystore in it, and never publish the configured personal APK. Only the intended
  owner receives the privately signed artifact.
- The offline helper android/scripts/personal-template.py accepts an exact SHA-256 of
  the original verified unsigned archive, requires a pristine conventional bounded ZIP
  (consistent central/local headers/names/flags/method/CRC/size/descriptors, canonical printable
  ASCII raw paths/no duplicate names or Unicode path overrides; direct bounded raw DEFLATE
  must reach exact EOF without unused/unconsumed bytes, extra output or trailing streams.
  No unsafe paths, symlinks, unreferenced records, ZIP64, v1 files or existing APK
  signing block/config). It validates the private JSON in memory without printing it,
  appends only the fixed STORED asset to a new mode-0600 file, checks unchanged original
  raw local records and every original path, method and uncompressed SHA-256. It refuses
  overwrite, malformed configuration and an unexpected template digest. The verification
  command checks the same entry invariants after zipalign and signing, allowing only a
  structurally valid v2/v3 signing block for signed verification. The helper does not
  replace Android's cryptographic apksigner verification.
- The owner-controlled local sequence, using exact paths, a verified mode-0700 private directory
  outside the checkout and umask 077 for every intermediate, no private data in stdout:
  verify-template against downloaded merged artifact/provenance; inject with the expected
  template SHA-256 and private JSON into a new private APK; zipalign -P 16 -f 4; verify
  the aligned archive against the same original and JSON; then apksigner sign with the
  protected stable keystore/password files and v1 disabled/v2+v3 enabled/v4 disabled
  (minSdk26); verify signed archive structurally with the helper and cryptographically
  via apksigner verify --verbose --print-certs; zipalign -c -P 16 4 and inspect the
  binary manifest/version/package. Compare the actual signer SHA-256 to the registered
  owner fingerprint. No secret printed, no signed artifact placed in a public build output.

Actual CI first runs synthetic ZIP corruption/duplicate/path/signature/changed-content/config
regressions, normal fixture/Google SDK/candidate and existing emulator↔WebSDK checks. It then
uses a temporary **throwaway CI signer**, offline API36 emulator, nondebuggable template
and synthetic config only: absent asset, malformed asset and wrong signer launch closed;
matching synthetic signer/config exposes the Google button but it is **never clicked**.
The same signed package is then updated from compiled version 1 to compiled version 2
with the same throwaway signer and same synthetic asset, without uninstalling, and checks
the installed version and unchanged first-install timestamp. No preference or actual
account/task persistence claim in this nondebuggable signed-out probe; the separate
AN-01 upgrade still verifies persistent local task data. No production network call,
actual provider chooser, account, key, credentials or config in CI. The personal template
is structurally and cryptographically verified with the public synthetic signer only;
real private injection/signing, initial physical install/consent, same UID and actual
account-safe read/write/update remain distinct acceptance gates.


## AN-04a — Task0s Gravity native visual and functional identity

The owner chose the Gravity direction (option E). The native product now uses the visible
Task0s wordmark and orbital vector mark, without changing any package/application IDs,
Firebase identity, existing documents, project/repository names, desktop URL or web bytes.
The previous desktop-inspired native palettes are superseded visually by the four coherent
Gravity themes, using the owner's same saved appearance IDs. Contrast is tested with exact
approved tokens; due/confirmation/error colors also carry readable text or icons.

The compact header keeps profile honesty, search and account/appearance. A single bottom
dock **Tareas · + · Historial** replaces the floating action and duplicate history tab.
It reserves navigation/IME insets, has accessible selected tabs and one 54dp editor action.
Pending/Completed remain filters within Tareas; returning from history restores the prior
task filter and preserves the existing literal query and identity fences. No placeholder
calendar, board, collaboration or notification control.

The read-only Gravity focus surface uses only the exact accepted owner's current confirmed
pending records, chooses the nearest strictly future due instant with seconds/nanoseconds
and stable ID tie break (never manual order), shows the actual overdue count or no-future
state, and disappears during unavailable, stale, saving, search and history states.
Foreground refresh and bounded deadline timing keep it factual. Selecting the preview
scrolls to the existing canonical task row with no editor mutation, duplicate action,
history entry or ordering change; actual emulator tests assert the original task and
history documents are unchanged. Dry personality remains a small grounded welcome/workload
and existing exact-confirmation receipts, not additional invented activity.

List surfaces form a compact continuous grouping with minimum 48dp actions, readable
one/two-line task titles and optional dates. Expanded text can grow the rows and the
editor always preserves the full literal task. The visual glow is a static clipped vector
orbit, not blur, particle effects, repeated decorative animation or expensive texture.
The established native date/time picker, IME, dirty draft/recovery, search, ownership,
ordering and history behavior are unchanged. Deliberate Gravity Motion with system motion
scale, haptics and performance evidence is a later independent cut.

Acceptance includes the same API36 home fixture measuring at least five complete regular
task rows above the actual dock (goal six, not counting the preview); actual confirmed
focus-to-row and stale suppression; complete four-theme and system-bar contrast checks;
settled frame captures of Home, history, editor/keyboard, empty/error, and unconfigured
launcher; a forced 320dp viewport + 1.5 font scale Compose test for control geometry,
long literal editor text and real dock navigation; existing CRUD/date/lease/fence/
WebSDK/SDK fixtures retain their gates. The personal fixture screenshots are now captured
only after settled display frames, and the Home assertion requires no signed-out controls.
These are actual synthetic emulator/Compose proofs, not physical Pixel FPS or real
Google login. AN-01 local demo and web-PC contracts remain preserved.

This historical Gravity visual release compiled versionCode 2, versionName 0.5-gravity (superseded by AN-04b below),
with the synthetic same-signer update probe compiled as version 3; no manifest patch,
no private data or signer in public CI. Actual signed APK delivery remains owner-private
and must match the already established stable certificate and monotonic private release ledger.
Gravity visual delivery is not automatic installation or physical Google consent proof.


## AN-04b — Gravity motion and confirmed tactile acknowledgment

The native design keeps one dock and immediate task state. Gravity's additional motion is
bounded: 170 ms decorative same-palette selected-surface tint for the dock and Pending/Completed
filters (new palettes snap directly, including the M3 header and checkbox, and control outlines remain opaque), 120 ms inner plus/save-label pressure response, a single 180 ms focus-arrow or
applied receipt accent, and 180 ms canonical row placement with no incoming/outgoing
content fade. The material editor and IME use their existing native sheet transition.
No transition retains an outgoing owner, hides an error or waits before changing an
enabled control, submitting a task or selecting a destination. No loops, artificial
delays, particles, blur or delayed state mutations. Compose's motion duration scale
honors Android's animation setting, including zero (decorative animations finish on the
next frame). Regular density and touch bounds remain unchanged; larger text wraps the
no-future message, welcome and due/overdue detail rather than clipping key status.

Appearance now includes the optional per-device **Respuesta táctil** preference.
It defaults to allowing standard Android touch feedback and respects the Android
touch-feedback setting. The opt-out is a private boolean beside the theme, not account
data or a remote setting. No vibration permission, waveform, direct vibrator or
override of system preferences. An explicit foreground task mutation arms only its
accepted process lease/operation. The existing exact-current, actually applied
personality receipt consumes its operation ID first; a standard Confirm haptic is then
requested only when the matching arm remains foreground, allowed and still verified
against the current gateway lease and model. A private receipt freshness epoch and
preference revision invalidate the arm even when stale→fresh or opt-out→opt-in
notifications are conflated into one UI frame; the actual current preference is
read again at emission. No feedback on a tap/optimistic update,
remote read, stale/error/mismatch, uncertain recovery, wrong owner, background or
recreated/composition-disposed arm. Toggling the preference cannot replay a consumed
receipt. A missing device motor or platform feedback failure never changes task state.

The actual synthetic personal client exercises the Compose duration scale at controlled
1x and 0x, records real before/intermediate/settled/zero-scale selection frames and an
inner glyph press with unchanged interactive bounds, and verifies immediate selection, full contrast in actual header/filter/dock/checkbox
frames during both light/dark switch directions and no task mutations. A standard LocalHapticFeedback recorder (not a fake app success
or physical vibration measurement) requires one normal confirmed current receipt,
silent opt-out (including same-frame preference change), no recreation replay, contradicting readback,
stale receipt including same-frame stale→fresh, pause/resume or lost owner,
and a privately persisted preference. All existing API36 Firebase and Web SDK,
permission, identity, editor, density, 320dp/large text, release-template and desktop
isolation gates remain. These are emulator/UI-frame and action-request proofs, not
physical Pixel frame-rate or vibration measurements. Actual personal Google consent
and production use are separate from these synthetic tests.

The reviewed personal template now compiles versionCode 3, versionName 0.6-motion;
public CI's separately compiled synthetic same-signer upgrade is version 4. Both
prior versions remain reserved; private releases must remain monotonic. No actual
metadata, stable signing material or configured APK enters public CI.

### AN-05a — Optional local GLaD0s-style check-ins

Task0s can now prepare one generic reminder from the earliest eligible future due
in the **last confirmed list**. It is off by default and enabled deliberately from
Recordatorios after a verified owner and confirmed projection, with Android's
notification permission only then. It can be switched off even while signed out.
Editable local quiet hours default to 23:00–07:00; due slots in quiet hours are
omitted and a delayed delivery during quiet hours is skipped, not accumulated.
The notification never shows a task name, ID, count, account, token or private
payload, nor claims the task is still pending. It uses a small native icon, one
ordinary notification channel, per-notification secret visibility (channel overrides are Android/user controlled) and an immutable
explicit launcher intent with no task extras. Notification permissions/channel
settings remain under Android/user control.

This is a separate explicit local timing grant, **not persistent authentication**.
The strict app-private no-backup ledger stores only a verified installed
configuration/signing/owner binding digest, random grant and work tokens,
confirmed wall/elapsed/boot anchors, one intended slot and its fixed expiry,
quiet hours and a bounded consumed-time marker. No raw UID, task data or secrets
are stored there or in WorkManager input. The Worker reads only local
configuration and installed signer, never initializes Firebase, restores Google
Auth, obtains the task runtime, reads a task or performs a network operation.
The same process gate validates the current exact capability and Android
permission/channel, durably consumes the slot **before** posting and cancels old
work/posted notifications after durable local revocation. Repeated identical projections keep an existing token and verify its actual
active WorkManager receipt. If a valid ledger and matching unique tagged work
became separated (such as interruption between durable commit and enqueue), an
Activity refresh or new confirmed projection repairs it safely before showing
prepared; stale asynchronous scheduler callbacks cannot revive newer or revoked
plans. A consumed slot cannot replay. Accepted-lease revocation, opt-out, owner/config mismatch and system
permission/channel loss revoke the grant; observed task staleness, failed reads,
new model lease, reload or mutation clear the plan pending a fresh exact
confirmed projection. A late permission response cannot grant consent for a
departed session. Storage failure fails closed, cancels work and removes the
channel as a fallback without blocking actual logout; any unrecoverable local
failure is reported instead of claiming success.

Only a future due within 24 hours of confirmation is eligible, never early;
drop after the earlier of confirmation +24 h or due +2 h. Exact fractional
timestamps round upward only for the OS millisecond delay. Same-boot elapsed
and wall clocks must agree within two minutes and independently reach the due
and remain inside its expiry, including the last check immediately before
posting after durable consumption. The generic notification has a bounded
best-effort Android timeout.
Reboot, missing boot count, incoherent time or expiry invalidates old work.
WorkManager (2.12.0) provides a *minimum* best-effort delay; Doze, force-stop,
OEM scheduling and clock changes may delay or suppress an alert. This is a
generic historical check-in, so edits on the PC or remote account changes
while Task0s is closed may not be known. It does not restart login or read
Firebase. Reopen and sync for a fresh plan. The standard Activity Result permission contract pins compatible Fragment 1.9.2
(see Android runtime permission guidance) rather than suppressing old transitive
Fragment lint. No FCM, exact alarm, foreground
service, battery exemption, paid service or background production data access.
The personal manifest adds POST_NOTIFICATIONS and the normal scheduler
permissions provided by WorkManager; fixture and test remain without INTERNET,
and candidate/demo/Firebase sandbox manifests remain unchanged.

Synthetic API36 checks exercise the actual settings/permission deny/allow UI, Worker dispatch through WorkManager's
TestDriver with an injected synthetic domain clock and default Worker rejection
of revoked input, NotificationManager active readback,
secret visibility, immutable opener, durable consume, same-slot dedupe,
orphan/wrong-token scheduler repair, stale-generation replanning, exact lease
logout and post-versus-revoke ordering, late grant refusal, reconstructed cold
local controller, simulated new boot, final expiry check and channel revocation
with explicit re-enable. An injected domain clock
and scheduler TestDriver are deterministic; they are not a physical reboot,
phone notification permission, actual process-kill, Doze or exact-time measurement. Existing
Firestore/WebSDK, visual, template and desktop-isolation gates are preserved.

The personal template now compiles versionCode 4, versionName 0.7-reminders;
its separate public synthetic upgrade builds version 5 with the throwaway
signer. No real configuration or signing material in public CI.
See [WorkManager minimum delay](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work),
[testing persistent work](https://developer.android.com/develop/background-work/background-tasks/testing/persistent/integration-testing)
and [notification permission](https://developer.android.com/develop/ui/views/notifications/notification-permission).


### AN-04c — Selected Gravity E composition

The follow-up hierarchy refinement keeps the featured wave as the only strong focal
surface. Timeline gradients/rims, decorative rail/dots, idle personality and dock are
quieter; all enabled functional labels and controls retain explicit contrast checks,
original touch bounds and the same canonical data projection. Compact/enlarged
views omit the decorative idle quip to protect list space; actual confirmed ACK
remains fixed, fully readable and dismissible, including while searching.

The owner's selected concept is a silhouette/layout contract, not just a color
scheme: deep violet static radial illumination; a layered cubic wave hero; linked
lavender timeline dots; capsule rows with right circular semantic checkboxes and
menus; a large split-color Task0s wordmark; one personality strip; and the curved
four-slot Pendientes / + / Completadas / Historial dock. Native Canvas/Path and
bounded gradients need no raster backgrounds, blur, dependency, permanent animation
or network. Four existing theme IDs/preferences remain stable. Foreground contrast
is tested at actual gradient extrema; palette changes snap visual colors atomically
while finite same-palette selection and pressure still honor system motion scale.

`TaskifyViews.gravityLayout` is pure and owner-filtered. Only a current confirmed
pending/unfiltered/non-ordering projection may feature its exact next future task.
The feature is the sole canonical rendering of that record, not an interactive
copy. The remaining rows keep their manual relative order. The explicit Ordenar
presentation shows the full canonical list before reordering; existing full-list
snapshot/neighbor guards remain authoritative. Filters/history/search never reorder
subsets. The old read-only focus-jump behavior and duplicate top filters are removed.

The workload capsule uses actual confirmed pending count; a current operation ACK
replaces it without inventing progress. The existing exact lease/operation/freshness
and preference fences consume a receipt only when that capsule is eligible to be
applied. During a verified pending save the old confirmed hero remains disabled;
no stale/account-loss/error projection is featured.

`PersonalGravityFidelityTest` drives the actual Compose client with six ordinary
synthetic records equivalent to E, captures four real rendered themes and verifies
one canonical hero + five timeline records, all six complete in the standard test
viewport, one add action, explicit full order mode and zero implicit writes. This
client-repository fixture is not a production Firebase account or Firebase SDK
capture; the separate emulator/WebSDK suite still checks the same data contracts.
320dp/150% real UI tests preserve 48dp controls and full literal editor access;
long text remains accessible by editing, with no decoration clipping semantic
content. Native screenshots must be visually compared to E before publication.

The public unsigned/unconfigured personal template compiles versionCode 5,
versionName 0.8-gravity; the separate throwaway-signed synthetic upgrade compiles
version 6. Stable private signing/configuration remain outside public CI and this
cut. No desktop runtime files, Firebase rules or provider settings change.

### AN-04d — Compact header, same calm Gravity

The header is content-measured rather than multiplying a fixed toolbar height
by font scale. In normal width, the existing Ordenar/Listo action joins the
28sp wordmark and search/account controls, each retaining at least 48dp input
bounds, and the real task count no longer needs an extra button-height row.
The complete account label wraps naturally; narrow or enlarged layouts reserve a
separate full-size order control. The E fixture records its measured upper-area
height and compares actual before/after screenshots, while preserving six fully
visible tasks and all 320dp/150% accessibility tests. Nothing else in the
approved calm design, task behavior or notification system changes.

This personal template compiles versionCode 6, versionName 0.9-gravity; the
isolated CI-only synthetic upgrade compiles version 7. The prior version 5
remains a historical validated unsigned template. As before, actual physical
installation, Google consent and notification timing are not proven by fixtures.


### AN-06a — Read continuity within the exact accepted model/session

The native core copies each successful confirmed SERVER task list into an in-memory snapshot
bound to the exact `SessionTicket` (UID, gateway lease, local gate generation) and model. A
reload, listener failure or failed mutation readback retains that snapshot as read-only rather
than blanking the screen. Its last-confirmed wall time is explicitly informational. Cache or
pending-write SDK metadata cannot replace it; foreign/duplicate rows are rejected. An initial
read failure has no snapshot. A prior empty snapshot is labeled historical, not current empty.

Authoritative `loaded` remains false on reload/read errors/uncertain writes. A transient SDK
cache-metadata event may keep that flag while the separate stale fence disables actions. Retained content
cannot unlock create/edit/complete/reopen/delete/order, the featured hero, current workload,
ACK/haptic or local reminder preparation. Explicit Retry requires a fresh server read and the
existing WriteFence recovery before unlocking. A submitted ambiguous editor stays blocked and
its draft cannot replay; an unsent same-session draft remains intact through recreation. Queued
Retry cannot preempt an active save. A stale or uncertain delete closes its old confirmation;
reconciliation cannot resurrect it or issue a second delete without a fresh explicit intent. A
model-visible monotonic read-invalidation generation and admission check protect the dialog
even when stale→fresh callbacks are conflated before Compose sees a frame.
Known owner/lease loss, logout, model clear and cold model initialization clear the snapshot.
No task persistence, SDK disk cache, login restoration, offline mutation queue, new permission,
server query or backend change is introduced. History retains its separate confirmed/cutoff
policy; this cut does not persist or retain failed history responses.

The new pure JVM tests cover first-load/true-empty/nonempty/reload/listener/stale/invalid data,
all write gates, immutable copy and wall-clock reversal, known late/foreign/same-UID new-lease
callbacks and model disposal. Actual synthetic 320dp/150% Compose tests prove a retained literal
row, disabled controls, last-confirmed status, restored unsent draft, blocked uncertain submitted
editor and explicit one-write recovery. Actual Auth/Firestore emulator tests force a successful
SDK commit followed by an offline SERVER read and verify the old list remains visible to the
model until explicit online recovery, with one task and history entry, not automatic retry.
These proofs do not certify physical airplane mode, process-death persistence or real account data.

The personal prerelease compiles versionCode **7**, versionName **0.9.1-continuity**; its public
synthetic same-signer upgrade compiles version **8**. Stable private signer/configuration remain
outside CI. The previous compact Gravity appearance is unchanged apart from honest unavailable
status/retry text shown only in the affected states. Stable 1.0 remains a release-acceptance goal,
not a version-name shortcut; consult the root roadmap for remaining bounded work.


### AN-06b — Native Calendar over the confirmed owner projection

The monthly agenda is a read-only projection, not a date-picker rebrand or an external
calendar integration. Vistas selects Lista/Calendario or the existing full canonical order
mode. Calendar day groups use TaskInstant.localDate with the current display ZoneId and
order dated tasks by exact due seconds/nanos/ID; undated tasks retain canonical order/ID.
All matching dated days in the chosen month are rendered once. Sin fecha is a reachable
all-month bucket; Lista exposes global literal-search results. Historial keeps its own
cutoff/live-read policy. The shared task renderer/editor and mutation routes are not copied.

Previous/next/Hoy/month jump controls keep 48dp targets; imported past dates are not filtered
by the editor's today-to-one-year NEW-date policy. Every confirmed owned month is reachable,
including local year boundaries produced by Firestore's extreme timestamp range. Selected
month/view remain same-model/same-UID/lease saveable state only, not cross-owner/cold state.
A foreground clock reads date/zone on resume and at next local midnight, never by frame loop;
Hoy explicitly reads the current source. It never alters a stored due date.

The 201-query/200-accepted adapter guard remains unchanged, with a matching core snapshot
admission guard. There are no new queries, backend/rule changes, offline writes, persistent
task data, auth restoration, Android-calendar permissions or paid services. First-load error,
true empty month, historical empty month, filter-only empty and undated-only lists are distinct.
Transient failure keeps last-confirmed month content read-only under PR26's exact ticket and
invalidation generations. Old destructive prompts and queued confirmations cannot regain consent.

Required evidence combines pure projection/date/DST/nanos/limit tests, actual Compose same-model
restoration/owner/cold/read-error/action tests, four Gravity themes and320dp/150% geometry,
and an actual Auth/Firestore emulator month→offline→server retry→shared text-edit round trip
that preserves the original overdue fractional instant. All earlier web/native/security/
provenance/template-upgrade gates remain. Version8 (0.9.2-agenda), synthetic upgrade9; stable
private signing and real device/Google acceptance remain separate and are not claimed here.


### AN-06c — Typed capacity and safe no-write refusals

CapacityKind TASKS/HISTORY separates verified query overflow from transport failure. The
existing query limits remain 201/501 sentinels; reported atLeast is a lower bound, not an exact
count, and the core rejects excessive or invalid projections before consuming WriteFence
readback. At exact full200, current complete owner rows remain actionable except Add. An exact
verified full create preflight throws CreateCapacityReached before any SDK write; the model
keeps that confirmed snapshot without claiming a save, restores the draft's unsent dismissal
semantics, and does not replay. A typed pre-write overflow with no retained SDK task similarly
keeps the unsent draft; after an ambiguous submitted write, preserve the existing recovery
fence instead. Existing owner/lease and destructive prompt epochs remain authoritative.
The old task total includes completed items; completion is not deletion. Cross-client writes
may race the preflight; detection and fail-closed readback are not atomic quota enforcement.

History's fixed browsing cutoff is captured at open (30 local days), retained with an accepted
same-window snapshot only during retry/listener error. Closing or identity change clears it;
next entry creates a fresh window. At500 fully verified records history remains readable, and
501+ is labeled overflow with prior historical data or no available projection. No empty-current
claim on stale/error, no deletion or new query/index. The task and history admission gates are
independent. Actual SDK instrumentation uses a third isolated local Auth C owner to prove both
boundaries, full create no database/history change, and existing mutation/cleanup behavior
under unchanged emulator owner rules. No real C provider/UI login, production account, backend
schema/rule change, persistent tasks, new privilege, cap increase or paid service.

Mandatory 320dp/150% Compose screenshots/contracts, pure admission/recovery/owner tests,
real SDK capacity contract and all previous tests/Pages 41-byte-asset isolation remain. The
private personal prerelease compiles9 (0.9.3-capacity), synthetic same-signer upgrade10. Physical
Google/device acceptance and stable release remain separate.


### AN-07a — History paging without a full-window claim

The live product uses only readHistorySegment/watchHistorySegment with an opaque snapshot
cursor scoped to exact adapter, SessionTicket and HistoryWindow. Old direct bounded history
methods are retained only for synthetic compatibility checks; unavailable new transport fails
closed, never falls back to a full query. The existing query order is timestamp DESC plus the
SDK's implicit document-name direction; the view filters without re-sorting. All returned
rows including the +1 lookahead are validated. The unfiltered last visible raw document is
exclusive cursor; no additional index or production schema change. Fixed civil cutoff/zone
are model/session-local and refreshed only on leaving/re-entering the view.

The segment is one active bounded SDK query, limit 51/101/151/201/251, explicitly expanded
from the same anchor. The previous confirmed prefix must match the new read exactly; the old
listener guards the read until replacement, then the new listener must first confirm matching
rows/hasMore without cache/pending metadata. Its identity/epoch invalidates queued work on
change/metadata/error/close/pause/signout/disposal. Initial stale metadata never publishes and
has a read deadline. At250, explicit older segment replaces prior rows from the last raw cursor;
no retained anchor chain, no prefetch, no hidden cap at500. Each model keeps at most 250
rendered history rows and one listener; candidate read result bounded251. Read failure or
mismatch leaves prior rows/time historical and disables old cursor until deliberate restart
from the beginning of that exact cutoff. Outside the active segment, backdated/new records
can change independently and require explicit refresh. No atomic current whole-window claim.

History search shows only the actual loaded segment; no-match is not global and More remains
reachable. Pure traversal/race/cutoff/owner tests, actual 320dp/150% segment controls and synthetic
SDK D >500 boundary/cursor/listener tests require Android 571 unique records in exact raw
SDK order at both 50- and 250-row cursors. The pinned Web SDK 9.23 raw query must contain the
same 571 IDs and every exact timestamp, with only one adjacent Unicode imported-key tie
ordered differently. Actual 50- and 250-row Web cursor traversals each omit exactly its
supplementary-character ID (570 unique records), no other omission/duplicate/unexpected record,
and preserve all 569 canonical ASCII keys in exact native order. The separate known-negative
receipt explicitly characterizes this existing pinned Web limitation; it is not Web Unicode
paging acceptance. Neither Android product nor Web sources perform a local re-sort. Desktop
cutoff/cursor integrity was separate TF-04d backlog in this native delivery; no deployed Web change by that slice. The unlimited raw
comparison query is only a synthetic emulator test oracle. A/B/C
legacy SDK contracts, 200 task capacity/create admission/WriteFence and prior UI evidence remain.
No writes, retention changes, production data, paid services, new privileges or Web changes.
Candidate10 (0.9.4-history), actual synthetic upgrade11; independent exact proof and private signing
required separately.


### TF-04b — Native two-lane board

The board partitions the exact current or last confirmed owner task projection into
Pending and Completed using the existing canonical ordering and literal filtering.
It is not a new backend query or status. The compact Vistas menu selects Kanban without
adding header/dock clutter. At <640dp or enlarged font (>=1.3), the selected dock lane
appears first and the other remains reachable in one lazy scroll; at >=640dp normal font
the fixed two side-by-side columns use lazy paired rows. Card titles and due text receive
their own width, with separate real 48dp completion/menu targets and the calm Gravity
palette. No new drag/drop or ordering behavior is implied; board order controls remain
disabled. Task actions/edit/delete use the existing canonical task routes.

Each board move is admitted against the exact captured TaskRecord, owner session lease
and read invalidation epoch, and requires a different desired status. It calls the same
existing setCompleted path, including its verified read-back, WriteFence, explicit
recovery and consumed confirmed feedback. Stale, unavailable or replacing projections
cannot admit an old queued action. Cards never move optimistically; known historical rows
are read-only and stale counts/empty messages refer to the prior confirmation. First
unavailable data is distinct from actual empty or no matching tasks. There is no extra
hero/idle workload or additional feedback effect. Calendar, List, History, capacity and
owner/lease restoration remain unchanged.

Pure tests cover canonical lane ordering and literal search, supported 200-task bound,
exact accepted movement and refusal, same-frame stale/fresh and replacement lease,
and postcommit failed read/no-replay. Personal fixture tests exercise real 320dp/150%
and wide 720dp layouts, 48dp move/menu targets, two confirmed physical moves, held ACK,
same-lease restore and owner/stale fences. Dedicated local synthetic E SDK data tests
exact movement/reopening and unchanged task fields, history exactly two entries,
owner denial and zero navigation writes; independent Web SDK final raw read confirms
the same synthetic data. No A/B/C/D fixture or desktop runtime changes, no new backend
rules, persistence, permissions or paid services. Candidate versionCode 11 / 0.9.5-kanban,
with separately compiled offline synthetic same-signer upgrade12. The private configured
signed release, physical device and actual Google consent remain separate acceptance.

## TF-04c — Native Android localization

The prerelease candidate versionCode 12 / 0.9.6-locales exposes Spanish, English and French
on actual Android screens. AGP generates the compiled locale config for exactly the es/en/fr choices (Spanish unqualified fallback); in the signed-out
screen and the existing account menu, Language opens native Android Settings (per-app on
API 33+, system on API 26–32). Android owns the preference and Activity recreation. Explicit
Spanish resources equal the base/fallback copy; unsupported locale preferences fall back to
the first supported Android language or Spanish if none. AGP may omit the optional
`defaultLocale` metadata in a versioned resource; the actual compiled locale-config
values must each contain exactly es/en/fr, any declared default must be Spanish,
and at least one value must declare it. This does not guarantee a non-null Android
`LocaleConfig.getDefaultLocale()` on every API. The app's explicit effective-locale policy
and Spanish base resources provide the app fallback independently. The shared APK application context factory is compiled into each actual client application
with language splits disabled, so all locale copy is available offline without an on-demand download.
The shared Compose resource context and date formatters use that effective locale without changing process-global Locale, owner,
task/history content, canonical input, exact timestamp/nanosecond, search, timezone, order
or write/ACK behavior. History's fixed zone/ISO numeric 24h labels remain unambiguous.

Application-owned resources include safety, coverage boundaries, errors, accessibility,
Glad0s personality, four themes, Calendar/Kanban/history and reminder settings. Notification
body/title/public text use the effective locale at delivery, and the name/description of an
already enabled channel refresh when returning to the app; neither consent nor scheduling
changes, and no new channel is created solely because of language. Old posted notifications
are not rewritten. The public Material3 DatePicker state and formatter receive the effective locale, with saved civil selection/month/input mode preserved across recreation. Time controls remain 24h and numeric; Android/Google system dialogs and system keyboard localization are platform/provider controlled.

CI validates resource keys/plural categories/indexed formats and explicit Spanish parity;
legacy synthetic assertions use a deliberate ES app locale rather than changing production
defaults. Real PersonalActivity locale changes and compact UI evidence verify actual
ES/EN/FR and unsupported fallback, preserved accepted synthetic owner/tasks/history and
reminder channel settings. Offline signed synthetic template 12→13 tests actual retained
French OS locale and unchanged installer identity. This is not a physical-device, old-API
or real account claim; desktop localization remains pending and all 41 web assets unchanged.

## TF-04d — separate desktop History compatibility candidate

Native v12 source, package/version and platform scope are unchanged; see the central
README TF-04d for the read-only pinned Lite desktop cut. The native D571 positive
and Full SDK9.23 known 570 negative remain immutable independent contracts. New
actual Lite D cold/warm and F large-tie product/browser proofs must establish
complete stable server membership without locally repairing a Full SDK snapshot;
separate segment/read/owner fences remain truthful. No native resign or production
Firebase changes are implied by desktop publication.
