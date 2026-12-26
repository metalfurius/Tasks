# Taskify native Android — AN-01 local sandbox

The owner chose **Kotlin + Jetpack Compose Android-first, with a maintained desktop web client**, on 2026-12-25. This module is the first reversible vertical slice, not a wrapper or a production replacement.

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

The repository serializes across instances and confirms exact persisted content before reporting a successful save. AtomicFile is finalized before a separate byte-for-byte read-back (outside the rollback path); the repository also verifies its store contract. A discarded write or failed post-commit read is **unconfirmed**, never described as a guaranteed rollback. Mutations are fenced until an explicit successful local reload; the draft and last confirmed view remain, with no automatic create replay. Corrupt/foreign/duplicate data is an error, not silently cleared or described as empty. Backup and transfer are disabled for the sandbox. Retry does not overwrite a failed load.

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
