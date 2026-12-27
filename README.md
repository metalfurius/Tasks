# Taskify

Taskify is now **Android-first with a maintained desktop web client**. The owner explicitly chose native **Kotlin + Jetpack Compose**, desktop web as the secondary client, and no further PWA investment on 2026-12-25. This supersedes the earlier web-first/conditional-APK sequence. The existing web application stays available; its installation controls and manifest are preserved, not destructively removed.

## Current product — 27 December 2026

**Task0s is the personal native Android client**, with the approved compact, calm Gravity E design.
It supports Google/Firebase identity through its explicit accepted-owner gate; pending/completed
CRUD, optional native date/time selection, literal search, manual order, 30-day history,
four themes, reduced-motion-aware microinteractions, optional touch feedback and generic
opt-in local reminders. The public build is deliberately unsigned and unconfigured; actual
personal configuration and stable signing are handled privately by the owner-authorized release
workflow, never public CI or Pages. Synthetic emulator/SDK/WebSDK tests are not a physical
phone, real Google consent or notification-punctuality certification.

The isolated no-network demo and Firebase emulator applications remain **test tools**, not the
current product or a migration destination. Read [the native contract](android/README.md)
for identity, uncertainty, signing, reminder and privacy limits. Desktop web remains available
at [codeoverdose.es/Tasks](https://codeoverdose.es/Tasks/), with unchanged published assets.

**The next release is a prerelease, not stable 1.0.** The native localization candidate
offers Spanish, English and French throughout the actual shared Android UI. Language is
selected through Android's per-app settings on API 33+ and device language settings on API
26–32. The first supported locale is used; Spanish is the fallback. App labels, accessibility,
date/month names, validation, history action labels, safety/status copy, Glad0s and generic
notification copy are localized; user task/history content, exact timestamps, search and
backend operations are not translated or changed. The web remains unchanged and its language
selector is not actual translation.

Delivered Kanban uses the same confirmed owner projection and literal search, with moves
through existing completion/reopen, not optimistic success. Compact/enlarged screens use
one readable list; sufficiently wide normal-font screens show two side-by-side columns.
History remains a bounded read-only segmented feed (50 to 250 entries plus one lookahead;
explicit older segment). Calendar/agenda, the 200-total-task limit, safe create refusal and
read/write recovery remain unchanged.

### Gates toward a real 1.0

1. Close reproducible core reliability gaps first: same-session read continuity, draft safety,
   ambiguous-write recovery, owner/lease boundaries, deliberate deletion and capacity/error UX.
2. Complete acceptance of real useful views in bounded native slices (Calendar/agenda, then Kanban using
   existing pending/completed state), with local-time semantics and existing mutation routes.
   The date picker is **not** a task calendar. Web sidebar placeholders are not delivered views.
3. Reconcile the documented EN/ES/FR roadmap, offline/cold-process expectations and supported
   dataset bounds before declaring stable scope. Durable task/draft storage or offline replay
   needs its own privacy/retention/security design; no implied expansion from a 1.0 label.
   Collaboration, new backend/roles and paid services are not prerequisites to invent silently.
4. Preserve the owner-approved Gravity UI and Android accessibility, then require exact-source
   regression tests, two independent reviews, green main, stable-signature upgrade and private
   artifact verification. Report physical Google/device/notification limits honestly rather
   than pretending fixtures prove them. Never rename a prerelease to 1.0 merely to close a task.

## Published source baseline reviewed 2026-12-24

The source baseline is [`b491ba0`](https://github.com/metalfurius/Tasks/commit/b491ba0b2dceb9f26a8a159cff5c361eb89f04d7) on protected `main`. PR [#6](https://github.com/metalfurius/Tasks/pull/6) integrated Project Knowledge and repaired the CI toolchain without changing product behavior. The [knowledge](https://github.com/metalfurius/Tasks/actions/runs/51567230972), [security/integrity](https://github.com/metalfurius/Tasks/actions/runs/51567230958) and [Pages deployment](https://github.com/metalfurius/Tasks/actions/runs/51567229343) workflows succeeded for that source. These are historical checks, not fresh tests of this document or proof of production acceptance.

| Capability | Current evidence / limitation |
| --- | --- |
| Personal tasks | Create with optional due date; edit text, complete/reopen, delete with confirmation, order pending tasks, and view pending/completed tabs. Implemented in [task components](src/components/tasks/) and [task service](src/services/taskService.js). |
| History and search | History and search have implementations; history has a 30-day cleanup policy. The list and history are queried against Firestore for the current user. |
| Authentication | Google sign-in uses `signInWithPopup` and Firebase Auth. Mobile/standalone login and Android APK login still require actual validation. |
| State integrity | [PR #5](https://github.com/metalfurius/Tasks/pull/5) addressed realtime task state, session guards and optimistic rollback. Fixtures cover synthetic desktop/mobile clients; this is not a production account-isolation or physical-device acceptance claim. |
| Data deletion | [PR #4](https://github.com/metalfurius/Tasks/pull/4) introduced explicit, bounded, owner-scoped cleanup and postcondition checks. The Google/Firebase authentication account remains active. Preserve that distinction. |
| UI | Responsive CSS, sidebar and themes are implemented; current mobile usability is not certified. Calendar, Kanban and Collaboration appear as navigation options, but [sidebar mode switching](src/components/ui/sidebar.js) is a placeholder. Language selection stores a preference; actual EN/ES/FR translation is not implemented. |
| Reminders | [Notification monitor](src/services/notificationMonitor.js) is foreground, in-page toast/timer behavior. It is not Android background or push notifications. |
| PWA | [Manifest](manifest.json) has a standalone display and 192/512 px icons; the entry references it. No service worker or service-worker registration exists on the baseline. Installability, standalone navigation and cold/offline/update behavior are not yet accepted. |
| Offline / data | Firestore is initialized with a cache size setting and long polling; the code does not establish durable, per-account offline task storage or a reconciled offline mutation queue. Do not infer persistence from the comment or from a reconnect fixture. |
| Native Android | Current Task0s personal composition, approved Gravity UI, private stable-signature delivery and isolated synthetic suites; no claim of physical-device/real-account acceptance. Separate demo IDs are tests only. |
| Deployment | Documented canonical URL: [https://codeoverdose.es/Tasks/](https://codeoverdose.es/Tasks/), GitHub Pages behind the existing proxy. Last successful Pages workflow does not prove the canonical response or an installed client matches this source. |

The active project and technical source links are tracked in [Project Knowledge](https://github.com/metalfurius/project-knowledge/blob/main/projects/Tasks/README.md) (private hub; optional for local validation). The central status reports knowledge coverage separately from production acceptance.

### Technology and trust boundaries

- App entry: `index.html`, `styles.css`, `src/index.js`, `src/app.js`; components, services and pure helpers live under `src/`.
- Authentication and data access: `src/services/authService.js`, `firebase.js`, `taskService.js`, `historyService.js`. The app currently imports Firebase SDK modules from its CDN and SortableJS via an external script. An offline shell and release/update contract must account for these dependencies, rather than mixing revisions or blanket-caching arbitrary requests.
- Firestore data contracts include personal `tasks` and `history`, scoped by user identifier. Client filtering, session checks and local emulator fixtures are **not proof of deployed Firestore rules**. Do not change production data, rules, hosting, authentication providers, redirects or billing as part of documentation or routine client work. Test with isolated synthetic accounts and emulators; any later backend/access change needs separate scoped authorization and tests.
- Never record real task text, history, identifiers, credentials, personal media, auth tokens or production screenshots in source, issue/PR text, test fixtures or knowledge records.

## Product and technical roadmap

This is the single ordered roadmap and delivery queue, not a list of already-shipped features. Statuses: **next** = prioritized development slice; **planned** = prioritized subsequent scope, requiring criteria and narrow PRs; **design gate** = design first, with separate approval where access/data/backend/new permissions would change; **deferred** = no automatic execution; **accepted** = exact source, tests and required acceptance evidence available. Publication and physical-device acceptance are separate from code review or CI.

**Latest owner decision, 2026-12-25:** Android native is the primary application, desktop web remains maintained, and new PWA investment is frozen. Start native now rather than completing the whole web app before rewriting it. Preserve the existing web entry, data model, publication safeguards and previous tests. The following order supersedes both earlier PWA→APK and web-first/conditional-APK sequences; historical records remain immutable.

| Priority | Outcome | Status |
| --- | --- | --- |
| TF-00 | Truthful knowledge, roadmap and cross-client contracts | Maintained with each slice |
| TF-01a / TF-01c | Existing web installation controls and reliable canonical delivery | Preserve existing source and evidence; not Android-native acceptance |
| AN-01 | Kotlin/Compose local sandbox and shared fixtures | Historical accepted test foundation; preserve isolation |
| AN-02a | Native Firebase adapter and WebSDK compatibility | Synthetic SDK/CRUD regression delivered; retain all gates |
| AN-02b | Supported Android Google identity and exact-owner personal composition | Client/configuration/signing implemented under scoped approval; physical Google consent not certified |
| AN-03 | Signing/upgrades and recovery | Stable private signing/upgrades and same-process read continuity delivered; durable offline/cold recovery still separate design gate |
| TF-04a | Native Calendar/agenda with existing task operations | Delivered; preserve exact date/owner/read-continuity contract |
| TF-04b | Native two-state Kanban with existing completion/reopen operations | Delivered; preserve exact owner/lease and actual acknowledgement contract |
| TF-04c | Actual EN/ES/FR localization | Native bounded prerelease delivered; desktop translation separately pending |
| TF-04d | Desktop History cutoff and imported Unicode document-key cursor integrity | Bounded desktop release candidate; actual authenticated emulator and exact reviews required, native v12 untouched |
| TF-03 | Per-account durable data, conflicts/replay/deletion and honest pending state | Native-first; separate retention/backend gates where applicable |
| TF-05a / TF-05b | Collaboration and Android reminders/widgets | Design gates for access/backend/notification permissions |
| TF-01b | Further mobile-web/PWA/offline-shell expansion | Frozen; preserve existing web identity and regression |
| TF-02 | Old TWA/Capacitor packaging proposal | Superseded by native Android; not an active workstream |

The roadmap is advanced in independently reviewable functional slices, small or large as warranted, with a concrete usable improvement, tests and evidence. No recurring run should invent features beyond this queue or deliver documentation alone as if it were a functional improvement. Reconcile actual branches/PRs, unfinished work and owner decisions before choosing the next safe slice. If a prerequisite or approval blocks it, advance an authorized independent slice rather than weakening a boundary or claiming acceptance.

### TF-00 — knowledge refresh

Identify the source baseline, distinguish implemented behavior from placeholders, retain historical quality evidence and document the product sequence and acceptance gates. The knowledge refresh itself is documentation only, not a new product baseline or Android QA. Each delivery keeps a new immutable knowledge record and the central source contract; the hub can propose its normal synchronization PR after merge.

### TF-01a — Android installation controls

The web app is intended to run under the canonical `/Tasks/` path. Its manifest explicitly preserves that identity (`id: /Tasks/`) and resolves start URL and scope relative to the manifest. In Chrome on Android, the compact **How to install** control explains the browser-menu route (Install app or Add to Home screen, if offered). **Install Taskify** only appears when the browser actually offers an install prompt; the app waits for your click, uses that offer once, reports cancellation or request acceptance accurately, and hides the controls on an observed installation/standalone launch.

This is the first mobile installation UX slice, not a complete PWA or APK release: no service worker, offline task store, Firebase/Auth changes or background permissions are included. Browser availability, installed-device login and actual Android installation have not been certified; continue using the web app if its browser does not offer installation.

`npm run test:browser` includes the mobile and desktop installation-control regression against the real HTML/manifest/assets under a local `/Tasks/` preview. The product authentication entry is deliberately isolated in this fixture; synthetic browser prompt/display-mode events test the control state machine, not physical Android installation or sign-in. The mobile entry also constrains the existing direct content cards to the viewport (border-box sizing) and checks touch target size and horizontal overflow. Keep the existing tests and independently versioned install-control assets together.

### TF-04 — complete the missing views and languages

- **TF-04a Calendar:** define the due-date/time zone contract explicitly before showing dates. Add a real calendar view of the signed-in user's tasks, with actionable dates/day view, clear empty and unavailable states, and consistent links to add/edit/complete/reopen using the existing task services. Preserve dates and identity across navigation; test date boundaries, no-date tasks, filtering, touch/keyboard and desktop. Do not duplicate or expose records from another account.
- **TF-04b Kanban:** implement real task columns and observable transitions (start with the existing pending/completed state; additional status/schema changes require a decision). Preserve task identity, order, existing history/update rules and failed-save rollback. Provide touch and keyboard-equivalent movement, avoid hidden destructive operations, and test coexistence with Home/Calendar, account change, and concurrent/realtime state.
- **TF-04c Localization:** translate actual UI labels, validation, empty/progress/error states and in-page reminders in EN/ES/FR using a consistent locale preference. Preserve user-authored task/history text verbatim; do not interpret it as HTML or translate private text via an external service. Verify locale switching/reload, fallback behavior, date formatting, accessibility and destructive-confirmation semantics in all supported languages.

- **TF-04d Desktop History integrity:** reconcile the existing desktop history pagination
  cutoff with the same frozen civil-window semantics and investigate the pinned Web SDK 9.23
  document-key comparator/cursor discrepancy at imported non-ASCII equal-timestamp boundaries.
  It must traverse exact records without missing/duplicate entries, with a separately reviewed
  desktop regression contract, including representative canonical auto-generated ASCII IDs and
  synthetic imported Unicode ties. The native History delivery left desktop bytes unchanged;
  the following separate desktop cut changes only the history read path, view and required
  delivery/refresh glue. No SDK version upgrade, schema, index or rules change.

### TF-04d — desktop history integrity (bounded release candidate)

The previous desktop listener did not establish its first cursor, could repeat the
first page, omit the 30-day cutoff on later pages and overwrite appended records.
Separately, actual authenticated emulator evidence from the unchanged Full Firebase SDK
9.23.0 showed 570 of 571 records when a supplementary/BMP equal-time pair straddled a cursor.
The Full SDK's UTF-16 local view can itself discard/limit server members, so locally sorting
a Full SDK snapshot cannot establish completeness. This candidate uses the official
**same pinned 9.23.0 Firestore Lite** client only for History reads: the existing FirebaseApp
and its existing Auth provider, direct authenticated RunQuery server membership/order,
no manual token, new project, rules, indexes, writes or SDK version upgrade. The Full SDK
continues all existing tasks, audit writes, and deletion/cleanup policy. Lite is lazy-loaded
only when history needs a read, so a failed history dependency does not disable other tasks.

Opening the visible History tab starts a frozen inclusive **lower** cutoff thirty local
calendar days earlier, retaining the starting offset in a valid autumn overlap and
resolving nonexistent spring times forward, consistent with the native civil-window
policy (browser cutoff millisecond precision; fetched seconds/nanoseconds exact).
There is no artificial upper bound; display time zone is captured. Explicit Refresh restarts
at the beginning of this same window; leave/reenter or a new owner clears old records,
retires pending requests and starts a new window. The old 30×24-hour scheduled deletion
cutoff and all destructive semantics remain unchanged; a browsing cutoff is not permission
to delete data. After a possibly destructive history cleanup, discard the old projection
before a visible server refresh; do not render possibly erased rows as current or historical.
The actual verified deletion result remains independent of a failed History presentation
refresh; a history network failure cannot roll back already-confirmed deleted task rows.
Existing task-refresh rejection semantics and all write/deletion queries are preserved.

Each actual Lite response is validated for exact owner, inclusive cutoff, strict timestamp
seconds/nanos then UTF-8 descending document key order, uniqueness and bound. Never sort
or invent missing membership; use the opaque last **delivered** raw Lite snapshot, NOT
the +1 witness or filtered row, as the older-segment cursor. Read 50 rows plus one
lookahead; explicit “Load up to 200 more” grows a *single coherent server response*
from 50 to at most 250, requiring the previous exact prefix **and** observed lookahead.
A vanished/changed witness or prefix is not quietly merged: retain the last confirmed
same-owner projection as historical and require explicit Refresh. At 250, Show older
segment first revalidates the bounded old prefix/witness then reads the next segment
from the last delivered raw cursor; the next first record must match that witness.
Replace only after success. Strictly bounded one actual pending read/request chain,
30-second UI deadline, no overlapping retries, no fallback to cache, no late prior-owner
or same-UID-old-session publication. Mark an acknowledged own audit write as an
invalidation, without auto-fetching.

The desktop view clearly labels last server-confirmed time, current loaded segment,
historical/unavailable read failures and local-only search. Load up to 200 more stays available
even when search has zero matches. External changes require Refresh; retired segments
and separate requests are not a global atomic snapshot or an assurance of current
unloaded records. The former Full SDK head listener is not retained solely to duplicate
reads or falsely certify Unicode membership, so there is no background browse listener,
automatic retry, prefetch or hidden-tab read. Incremental 51-row append would cost at
most 255 returned documents per 250 but could splice individually timed pages while
previously displayed records changed; a single growing snapshot verifies the known
prefix within one response. For desktop the explicit 50→250 growth (up to 200 more)
costs at most 51+251=302 returned documents per full segment, rather than 755 for
50-row progressive growth. A deliberately requested segment transition rechecks up
to 251 then reads up to 51 (at most 302 returned for that action).
There is no hidden total record cap or automatic traversal: the per-session total
depends on explicit user decisions to load, refresh or retry. Existing free quota remains
applicable; no billing, subscription or new paid dependency is activated.

Acceptance requires actual authenticated isolated-emulator D 571-record exact native
membership/timestamps/server order through this product Lite reader, cold and after
warming the Full SDK cache (50/250), while preserving the old Full 570 known-negative
receipt. A distinct F fixture with 627 same-timestamp records, more than any one segment,
tests exact UTF-8 imported keys and sub-ms/inclusive timestamps, actual desktop History
UI/search/older actions, true offline failure and explicit refresh, actual changed-prefix freeze, actual held loopback
RunQuery across owner changes and same-UID relogin, and no read mutation or expired-row
deletion. Deterministic pure controller tests cover boundary sizes, Madrid/New York
DST, disappeared witness, malformed/foreign responses, timeout/no overlap and
discard-before-destructive refresh. Fresh desktop release hash and Pages containment
are required; native v12 is not rebuilt for private delivery merely for this web-only
cut. Physical production web/Google data is not used for CI.

Separate isolation follow-up (hypothesis requiring reproduction/review, not part of
this read-only cut): inspect initiating owner binding of the existing pending-task
bulk-erasure audit write after an awaited deletion/account switch.

### TF-03 — durable, account-safe offline task experience

Deliver a per-account durable local cache and explicit completeness/pending state, idempotent write replay, conflict/delete handling across login/logout, account changes, restarts and reconnect. Preserve server-authoritative ownership and existing data erasure semantics (including local caches/queued mutations). Define and test failure recovery, isolation, retention and bounded Firestore usage first; no false synced state, no empty recent-cache result presented as complete, no lost/duplicated/replayed-on-another-account task/history. An offline service-worker shell is not task persistence. If implementation needs changes to the backend, rules, access policy, retention of personal data or usage beyond existing authorization, stop that change at the design/review boundary and request specifically scoped approval.

### TF-05 — remaining collaboration and reminders

- **TF-05a Collaboration:** define shared-task ownership/roles, invitations, membership changes, access revocation, conflict/audit/cleanup and authorization model. Do not confuse the current per-owner realtime state with collaboration. Implement only isolated synthetic/locally testable parts until any necessary shared-data model, access or Firestore rules changes have separate explicit approval and emulator/security validation. No sharing real user content, creating external invitations or deploying backend changes as part of routine automation.
- **TF-05b Reminders:** improve the existing foreground reminders against defined due-date/time-zone, active account, lifecycle, deduplication, retry and cancellation behavior. Treat reliable background or OS/push reminders separately, since they require supported platform, permission, privacy and zero-additional-cost feasibility decisions. Do not promise closed-app delivery or request new permissions automatically.

### Native delivery — Android primary, desktop compatible

See [android/README.md](android/README.md) for the ordered native cuts, toolchain, commands, isolated test artifact and known limitations. [The shared field contract](contracts/README.md) records existing IDs/owner/timestamp/null/date/order behavior without changing the server schema. Contracts and synthetic fixtures supplement actual cross-client and emulator tests; they are not a claim of synchronization.

AN-01 is deliberately local-only: no production Firebase configuration, Google login, internet permission or real task import. Data is app-private, atomic and bounded; corrupt state is an error, not silently replaced. The visible demo ID/label and ephemeral CI debug signing identity are not the eventual production application identity.

Subsequent native work must use a supported Google/Credential Manager/Firebase flow, preserve the same authorized backend/UID and test account isolation, session changes, pending writes, concurrent changes, history, ordering and erasure before real data. Backend rules, app registration/certificate configuration, new permissions, notifications or privacy changes remain separately scoped design/authorization gates. Never use unsupported embedded-WebView OAuth.

Release signing must be stable and kept outside the repository/logs. A same-job debug update verifies only that isolated test path; it does not guarantee cross-run or unattended installed updates. Test native builds and two-version state preservation, documented Android update requirements, synthetic/emulator journeys and rollback before delivering a production signed artifact. No store publication, paid account, billing, user-device installation or security-control reduction is authorized by routine implementation.

### TF-01b / TF-02 — preserved web identity, no new PWA work

New PWA installation/offline-shell expansion and the earlier shared-web TWA/Capacitor packaging proposal are no longer priorities. Keep the published manifest, install controls, release metadata and their regressions intact. Removing those contracts is a separate deliberate change, not a side effect of adding native Android. The maintained desktop client still needs safe authentication, task compatibility, input/keyboard/accessibility behavior and reliable web publication. Mobile-native extras need not be reimplemented for desktop.

## Usage

1. Open the web application and sign in with Google.
2. Add a task with an optional due date; use the Pending, Completed and History tabs.
3. Edit text, complete/reopen, search and reorder tasks; use the settings for deliberate deletion actions.

For the native test application and its limits, see [android/README.md](android/README.md). The production desktop web client above remains unchanged. PWA expansion is frozen; native Android is the primary roadmap, not deferred packaging.

## Local validation and delivery

Use Node.js 24 with the pinned dependencies from `npm ci`. The local Firestore emulator suite requires Java 25 with Firebase CLI 16; CI uses that baseline. The CLI upgrade changes development tooling; it does not deploy backend rules or application data.

```text
npm ci
npm run check
npm run audit:dependencies
npm run test:browser
npm run test:emulator
node .knowledge/check.mjs --base <PR-base-SHA>
```

The [security and integrity workflow](.github/workflows/security.yml) runs syntax/unit/sink/static, dependency audit, Chromium/WebKit browser and Firestore emulator gates. `npm run test:emulator` starts only the local Firestore emulator with the disposable project ID `tasks-untrusted-test`, writes synthetic task/history documents, verifies exact round trips and exercises isolated realtime/ownership/deletion scenarios. These fixtures do not use actual authentication, production data or a production Firebase project.

All manual PRs follow [CONTRIBUTING.md](CONTRIBUTING.md), [AGENTS.md](AGENTS.md) and [.knowledge/README.md](.knowledge/README.md), adding a new immutable knowledge record with accurate impact or concrete no-impact reason. Keep the protected delivery rule and required `verify`, `browser`, `emulator` and `knowledge-impact` checks intact, resolve review threads and ensure the branch is current. Any automation implementing the roadmap uses a separate branch/PR per coherent slice; preserve any stricter independent review requirement agreed for that work, bind review/test evidence to the actual final commit, and re-review materially changed source. Do not infer permission to merge or publish from a successful check. State missing evidence or blockers; don't lower tests, bypass protections, claim unused physical QA or enable paid infrastructure. Check for existing/unmerged work before starting another slice.

## Rendering and deployment security boundary

Task titles, descriptions, search terms, history entries, and toast messages are rendered as text nodes. The application does not accept rich text, Markdown, or user-authored HTML.

The branch-root Jekyll configuration [_config.yml](_config.yml) excludes native sources, contracts/fixtures, tests, scripts, dependency trees and hidden tooling from Pages. The native workflow builds the real Jekyll artifact without deploying it and checks that no native binary/tooling is published while all 41 existing web assets remain byte-identical. APKs belong only in reviewed CI artifacts, never under the website.

The `_headers` file is defense-in-depth for hosts that explicitly support that convention; it is not the primary fix. GitHub Pages publishes the selected repository source and does not document `_headers` as a per-file response-header configuration. The [GitHub Pages publishing documentation](https://docs.github.com/en/pages/getting-started-with-github-pages/configuring-a-publishing-source-for-your-github-pages-site) and [MIME-type documentation](https://docs.github.com/en/pages/getting-started-with-github-pages/creating-a-github-pages-site#mime-types-on-github-pages) describe the supported boundary. Live validation must therefore verify inert rendering and the actual deployed revision; missing or unavailable response headers do not make unsafe DOM construction acceptable.

At the 2026-07-23 audit, the Pages API reported the legacy `main`-root deployment at `https://codeoverdose.es/Tasks/`. A synthetic `HEAD` request returned `200`, `X-Frame-Options: SAMEORIGIN`, and no `Content-Security-Policy`; the committed `_headers` values were therefore not treated as an effective GitHub Pages control.

The browser entry and its local ESM graph carry the release query `?v=tasks-untrusted-content-rendering-v1`. This is a deterministic cache-bust for the proxied CDN so a deployed user journey fetches the same safe revision as the source. It complements, but does not replace, targeted purging and live verification of canonical no-query objects. Any future cache/service-worker work must preserve coherent source delivery and the security regression suite.

## License and Copyright

© [metalfurius] 2025. All Rights Reserved.

This project is licensed for personal and educational use only.

### Restrictions:
- Commercial use is strictly prohibited without explicit permission
- Redistribution of this software in source or binary forms is not permitted without prior written consent
- Derivative works based on this software are not permitted without prior written consent

### Permissions:
- Personal use
- Educational use
- Non-commercial research and development

## Acknowledgments

- [SortableJS](https://github.com/SortableJS/Sortable) for drag-and-drop functionality
- [Google Fonts](https://fonts.google.com/) for typography
- All contributors and testers who have helped improve this project

## TF-01c — reliable canonical publication

Owner priority 2026-12-24: reliable updates before Calendar/Kanban. The first edge-delivery slice introduces a deterministic [site-revision.json](site-revision.json), the `taskify-release` HTML marker and `npm run release:check` in blocking `npm run check`. After changing any HTML, manifest, CSS, JS or icon, run `npm run release:write` and commit both regenerated metadata and HTML with the final source; two reviewers approve that exact final SHA. Generation is idempotent, hashes the entire first-party runtime tree and validates local HTML/import/CSS/icon references, while inventorying (not caching or verifying) external Firebase/Sortable/Google dependencies. Existing static-integrity revision pins remain enforced.

The private-data-free release contract is consumed by the existing Gym delivery control plane's fixed `tasks` target. Publication acceptance requires current Tasks main SHA, latest successful `github-pages` deployment of that exact SHA, a rule and URL-only purge limited to `https://codeoverdose.es/Tasks/`, then two complete canonical no-query sweeps matching checkout metadata, HTML marker/normalized shell and every first-party asset hash. Gym keeps its existing credential in its production environment: no copied secret, new permission, user command or sign-in is part of this contract. The coordinated Gym integration must be reviewed and live-verified separately; this manifest alone does not claim canonical freshness.

This cut does not install a service worker, cache Auth/Firestore or user data, reload an active session, implement offline support, or prove physical Android installation. Already-open/browser-cached clients are not forcibly upgraded by an edge purge. Native-first does not justify silently adding a web service worker; any future client-updater design must preserve edits and state before activating a complete verified release. CDN-normalized HTML is compared structurally by the control plane; non-HTML assets must match exact SHA-256 bytes. A stale canonical entry is a failed publication, not a successful delivery merely because CI is green.


### AN-02b — native search, history and visual foundations (emulator-only)
The native Firebase sandbox now adds owner-wide literal case-insensitive search, Pending/Completed/History tabs, a 30-calendar-day read-only history view and the existing web's dark color family. See [native evidence and limits](android/README.md). At AN-02b manual order editing remained deferred; AN-02c below supplies it. Real Google identity/config, signing and durable offline recovery remain separate acceptance gates; no production data or desktop runtime changes are implicit.


### AN-02c — confirmed native pending order and input polish (emulator-only)
The native Firebase sandbox offers accessible one-position up/down controls for the complete confirmed Pending list with no active search. It uses exact expected membership/ordering, field-only transactional order writes and server reconciliation rather than optimistic changes; keyboard dismissal and evidence are improved. See [native details and concurrency scope](android/README.md). A native date-picker with deliberate local date/time semantics, real Google identity/configuration, stable signing, and durable offline synchronization are still separately gated. No production or desktop runtime change.


### AN-03a — production-candidate client architecture (configuration deliberately unavailable)
The native task UI, confirmed task/history/order state and session contracts now live once in a reusable Android library. A separate Firebase transport receives injected SDK clients and does not select a project or endpoint; the existing emulator app still alone supplies its fixed synthetic configuration. A separate candidate `es.codeoverdose.taskify` launcher shares that UI and **fails closed with no backend/config/network permission or login controls**. It is not a user-ready APK. [Architecture, test evidence and next identity/signing gates](android/README.md). Real Google Credential Manager/Firebase registration, stable signing and production data access still require their explicitly scoped acceptance; existing desktop runtime is unchanged.


### AN-03b — native Home and editor, with Taskify personality

The shared Android client now prioritizes a compact task list, real tabs, expandable search,
contextual row actions and a FAB-driven modal editor. Normal confirmed operations receive short
Taskify-style dry feedback inspired by the existing web MessageProvider; loading, errors and
uncertain recovery remain literal. [Native design, actual acceptance tests and remaining web parity](android/README.md).
This is still the isolated emulator UI and fail-closed unconfigured candidate, not a production APK.


### AN-03c — native date/time selection and visual preferences

The shared modal editor uses a Material 3 calendar and native 24-hour time picker instead of a
manual date-format field, keeps unconfirmed selections provisional, and preserves unchanged
overdue/fractional timestamps. The four actual desktop appearances (Light, Dark, Sepia, Midnight)
are now selectable locally in the Android account menu with native contrast and bar icons.
[Detailed date/appearance behavior and acceptance evidence](android/README.md). The candidate
remains unconfigured and the web-PC runtime remains unchanged.


### AN-03d — supported Google identity adapter preparation (isolated, not configured)

A separate Android library now contains the supported explicit Google Credential Manager
chooser and Firebase GoogleAuthProvider exchange. The gateway verifies the selected stable
Google provider subject against the authenticated Firebase UID/provider result, issues exact
process leases, retains ambiguous SDK attempts until settlement and performs app-local sign-out
plus explicit credential-state cleanup and recovery. SDK and synthetic race tests run without
any actual provider, production configuration, or network authentication.
[Detailed architecture, proof and outstanding registration/signing gates](android/README.md).
The candidate remains fail closed and has no dependency on this library; the real web and existing
emulator contracts remain unchanged. No real Google sign-in or production APK is claimed.


### AN-03e — configured personal composition with isolated fixture

A separate Android personal app now includes a verified configuration/install boundary, explicit
Google access, owner-scoped lazy Firebase transport and factual cleanup/retry UI. Public CI
exercises a visibly synthetic no-network fixture using the same shared client; the actual release
variant is disabled without explicit private external metadata and has no private configured build or
signature in this repository. The previous unconfigured candidate, local emulator tests and
desktop runtime remain unchanged. [Private build contract and outstanding actual registration,
signing and device acceptance](android/README.md#an-03e--personal-composition-no-real-configured-or-signed-artifact).


### AN-03f — separate unconfigured template and private signed delivery

Public CI produces only an exact unsigned, nondebuggable, unconfigured monolithic personal
APK template. A bounded offline helper verifies its SHA-256 and ZIP structure, appends the
single strict configuration asset locally, and verifies unchanged original payloads before
and after alignment/signing. The runtime verifies the installed certificate and configuration
before offering explicit Google access. Real offline API36 tests with a throwaway signer cover
closed missing/malformed/wrong-signer configurations, matching synthetic readiness without
provider invocation, and same-package/signer version1→2 replacement. Actual account metadata,
the stable signing material and configured personal APK remain private and outside CI.
[Template verification, private provisioning and remaining physical gates](android/README.md#an-03f--unconfigured-unsigned-apk-template-and-offline-personal-provisioning).


### AN-04a — Task0s Gravity native visual identity

The Android client has the owner-selected Gravity identity: Task0s wordmark, four
coherent native appearances, a compact owner-confirmed next-due preview, continuous
task rows, and one accessible Tareas · + · Historial dock. The preview only scrolls
to a canonical task; task ownership/order, actual date/time editor, confirmed receipts,
search/history and the established Google/Firestore fences are preserved. The desktop
application and URL remain unchanged. [Gravity UI, accessibility, density and exact
private template version gate](android/README.md#an-04a--task0s-gravity-native-visual-and-functional-identity).
Motion/haptics and notifications remain separate scoped deliveries.


### AN-04b — Gravity motion and optional tactile feedback

Short, system-scaled decorative selection, pressure and confirmed-acknowledgment
motion enhances the native UI without delaying actual task state, editor actions or
navigation. The optional local tactile preference respects Android touch settings;
only an exact current foreground task receipt requests a confirmation, never a
stale, unknown, remote or replayed result. Larger text wraps key focus statuses.
[Motion and accessibility acceptance, private template v3](android/README.md#an-04b--gravity-motion-and-confirmed-tactile-acknowledgment).
Desktop code and real identity/data contracts remain unchanged.


### AN-05a — Local GLaD0s-style reminders

Optional generic approximate check-ins from the last confirmed task schedule,
with explicit Android permission, editable quiet hours, secret lock-screen
visibility, a bounded local timing grant and no background Auth or task reads.
[Local reminder semantics and private template v4](android/README.md#an-05a--optional-local-glad0s-style-check-ins).
Desktop behavior remains unchanged.


### AN-04c — Gravity E visual fidelity, not a recolored generic screen

The owner-requested calm refinement reserves the strong luminous contrast for the hero.
Timeline capsules, rail, utilities, personality and dock keep the E silhouette with
subdued tonal gradients and regular text, not dimmed functional labels or smaller targets.

This cut supersedes AN-04a's preview/three-slot layout. The selected E concept is
implemented through native static layered violet gradients, an asymmetric wave
hero, connected timeline capsules, circular completion controls, a split-color
wordmark and a sculpted full-width dock with one floating add action. Pendientes,
Completadas and Historial each have a single navigation target. One separate
personality capsule shows real pending counts or an eligible confirmed receipt.

The hero is the exact next confirmed future task, rendered once with its real
editor/completion/menu actions. Remaining tasks retain their canonical relative
order. Explicit **Ordenar** replaces the hero with the complete canonical pending
list before the existing guarded neighbor operations become available. Display,
tab, search and theme changes do not write or reorder task records. Saving retains
the last confirmed projection with controls disabled; stale/error/unknown owner
never produces a featured task. No synthetic workload or progress is used in runtime.

Actual API36 visual evidence uses six E-equivalent synthetic tasks through the real
client UI, plus the separate Firebase/WebSDK contract suite. Four appearances,
320dp/150% text, no duplicate controls, motion scale zero, real current receipt
haptics and local reminder gates remain required. Review the actual screenshots
against the chosen E reference before private publication; passing CI alone is not
visual acceptance. [Native fidelity contract and evidence](android/README.md#an-04c--selected-gravity-e-composition).

### AN-04d — Compact Gravity header

The owner approved the calm E composition but requested a smaller upper bar.
A measured, inset-aware header and inline full-size order action reclaim task
space; enlarged/narrow layouts wrap the complete profile disclosure and retain
the separate accessible order control. The hero, timeline, palettes, personality,
dock and task behavior remain unchanged.

### AN-06a — Same-session last-confirmed read continuity (prerelease)

A transient reload/listener/readback failure no longer replaces a previously confirmed list
with an apparently empty screen. The native ViewModel retains a copied last successful SERVER
projection and its local confirmation time against the exact UID, accepted lease and local
session generation. The rows are read-only, labeled as the last confirmed list, and may be
searched or viewed by pending/completed state. A previously confirmed empty list is described
as **historically empty**, never fresh empty. No snapshot exists after first-load failure.

`loaded` stays false for a failed reload or uncertain mutation even when rows are retained;
this intentionally preserves the existing submitted-editor/WriteFence recovery gate. No create,
edit, complete/reopen, delete, reorder, hero, success receipt, haptic or reminder is authorized
from retained content. An explicit retry reads the server and reconciles any retained SDK task
without replay. Same-session unsent drafts survive read failure/recreation; an uncertain submitted
draft cannot be cancelled or resent before reconciliation. Logout, owner/lease change, model
clear and cold startup remove this presentation. It is **not durable offline** or restored Auth.
The displayed wall-clock time is informational, not a trusted age or synchronization guarantee.

Actual synthetic tests cover retained nonempty/empty snapshots, failed first load, late/foreign
callbacks, same UID/new lease, stale metadata, immutable copies, all write gates, actual 320dp/
150% editor/read-only controls and real Firebase-emulator commit→offline SERVER-read failure→
explicit recovery with one create/history entry. Web assets, Firebase rules and private signing
remain unchanged. Template versionCode 7 / `0.9.1-continuity`, with a separately compiled synthetic
version 8 upgrade probe; no stable-1.0 or physical-device claim.


### AN-06b — Native Calendar monthly agenda (prerelease)

Vistas exposes Lista, Calendario and existing full-list Ordenar without an extra permanent
navigation bar. Calendar groups the full accepted owner/filter/search projection by exact
TaskInstant local date; day groups are chronological and same-day tasks use exact due
seconds/nanos/ID ordering. Undated tasks keep canonical manual order and remain reachable
across months. Date navigation does not set due dates or issue writes; Add and existing
edit/complete/reopen/delete reuse the sole native task routes. Ordering still requires the
fresh, unfiltered, full pending list. The PC web and its 41 published assets are untouched.

Month jump destinations include every owned confirmed date plus today, including overdue
imports outside the editor's new-date window. Calendar is scoped to the existing 200-task
confirmed snapshot contract: the adapter queries 201 and rejects overflow, never publishes
a truncated month. The native core also rejects oversized projections before presentation.
There is no new per-month query or pagination claim. Literal search distinguishes no matches
in this month from results elsewhere in Lista or Sin fecha. History remains independent.

A refresh failure retains the same accepted model/session's historical month, with explicit
last-confirmed time and read-only controls; first failure is unavailable, not empty. Owner,
lease and cold-model boundaries remove prior state. Same-model recreation retains the chosen
month; resume and next local midnight re-evaluate the display clock/zone, and Hoy uses the
current local month without rewriting any task instant. No stale hero, ACK, haptic or reminder
is authorized. Existing deliberate-delete generations remain authoritative.

Pure JVM date/zone/nanos/capacity tests, actual personal Compose journeys at 320dp/150% in the
four approved Gravity themes, and an actual Firebase-emulator month/offline/editor round trip
are mandatory alongside every existing gate. VersionCode 8 / 0.9.2-agenda is a prerelease;
the isolated same-signer upgrade probe compiles 9. No physical Google/device acceptance,
process-death persistence, Android calendar permission or stable-1.0 claim is implied.


### AN-06c — Capacity-aware read and creation admission (prerelease)

The task adapter still reads at most 201 owner records and accepts only a complete projection
of up to 200. A verified 200-task projection includes pending and completed tasks, disables only
creation and explains that deletion, not completion, frees a slot. The SDK create preflight
rechecks the complete owner list; a fresh exact full projection is a typed pre-write refusal,
without a committed task, history entry, ACK, form reset or replay. The unsent draft is retained
and may be edited or cancelled. If the server read detects overflow (or an ambiguous write's
readback exceeds the cap), the model preserves only the prior same-ticket complete view as
historical, blocks writes and keeps the original WriteFence until a whole fresh read. No
partial prefix is promoted, and detected counts are lower bounds, not totals. A remote client
may still race between the existing owner query and batch commit; no cross-client capacity
invariant or new centralized coordination is claimed. Overflow gives explicit Retry and PC web
access; it never auto-deletes or silently hides current tasks.

History independently accepts up to 500 records within the 30-day cutoff captured when its
view opens. Retry keeps that exact browsing cutoff and its last successful reading; a first
failure is unavailable, not empty. Close/reopen starts a new window. History overflow does not
block task operations, invent a current result, or authorize deleting audit records. Same-owner
lease and late-callback fences remain. Known limits and the current unbounded Web listener are
not evidence that arbitrary increases or cursor merging would preserve canonical ordering.
Future scaling must address snapshot completeness, mutation readback, transaction size and
history cursor/cutoff semantics in separate reviewed cuts, not simply raise numeric caps.

Pure model tests, actual 320dp/150% personal Compose states and real local SDK tests under a
dedicated synthetic C owner exercise 199/200/201 tasks, 500/501 history, create refusal,
read-only history, exact retry and safe existing mutations. A/B cross-client evidence remains
unchanged; the local C audit stays append-only until emulator teardown. Web 41 assets, production
schema/rules, permissions, storage, signing and cost policy are unchanged. Candidate versionCode
9 / 0.9.3-capacity, synthetic upgrade 10; no physical-device or stable-1.0 claim.


### AN-07a — Bounded native History segments (prerelease)

History uses the existing owner equality, inclusive timestamp cutoff and descending timestamp
query. The civil 30-day cutoff and display zone are frozen when the browsing view opens. The
actual Firestore SDK result order (including its implicit descending document-name tie order)
is preserved through rendering/search. Cursor tokens are opaque, process-only and bound to
exact adapter, owner ticket, cutoff and browsing generation; they anchor the last delivered
unfiltered raw document snapshot, never a filtered row or the invisible lookahead. There is
no new explicit ordering field/index, date quantization, schema/rule change or production data.

Explicit earlier loads reread the current segment at 50/100/150/200/250 plus one lookahead.
Known old rows must be an exact prefix; a replacement is published only after its single
confirmed no-pending-writes live query matches the candidate. The previous listener guards the
in-flight read and is then retired before installing the next. Any active-segment content/order,
identity or has-more change, failed/stale read or lifecycle pause invalidates its cursor and
keeps at most its previous confirmed rows as historical. No automatic merge, silent retry or
head replay. Deliberate refresh returns to the first segment of the exact same frozen cutoff;
leave/reenter starts a new cutoff. At 250 the next explicit segment replaces the old one, with
one listener, at most 250 rendered rows / 251 query docs, no unbounded stack or prefetch.

Search is explicitly scoped to loaded rows of this segment and never alters the cursor. Other
segments are not retained; out-of-segment/backdated changes require refresh, and independent
page reads cannot provide a globally atomic current history. The terminal marker is the end
of that confirmed reading, not a total count. A first unavailable read, locally unmatched
search, historical empty and verified initial empty are distinct. Actual synthetic D SDK
coverage demonstrates stable ordered traversal beyond 500, exact ties/cutoff, live head/middle/
tail changes and offline/cache/owner cursor fences. Android must traverse all 571 synthetic
records once, in its own exact raw SDK order, with both 50- and 250-row cursors. Both *raw*
SDK queries contain the same 571 IDs and exact timestamps, differing only in the adjacent
non-ASCII equal-timestamp imported-key pair across both cursor boundaries. The unchanged pinned
Web SDK 9.23 demonstrably omits the supplementary-character key when paging at either size:
570 unique records, no other omissions, duplicate or unexpected records, and all 569 ASCII
records in exact Android order. The separate known-negative oracle must reproduce precisely this
limitation, not assert complete Web Unicode paging. Android preserves the raw server SDK order
and must not omit any record. Desktop cutoff consistency and Unicode cursor integrity were tracked as
separate TF-04d backlog items in this native delivery; no Web bytes were changed by it.
The later separate TF-04d desktop candidate is documented above.
The unlimited raw comparison query is only a synthetic emulator test oracle. Task capacity and all
previous task recovery/security tests remain. The legacy direct 500-bound SDK probe is retained
for regression evidence, not called by the personal product's new History path.

No new infrastructure, permission, paid configuration or durable storage; page reads are
bounded but free quota is not a guarantee of unlimited reads. The candidate is versionCode 10
/ 0.9.4-history, with compiled synthetic same-signer upgrade 11. Actual UI/SDK tests and two
independent exact reviews, green main and private signature remain required; no stable1.0 or
physical Google/device claim.


## TF-04b — Native two-state Kanban board

Kanban is a native **read projection of exactly the existing pending/completed states**,
not a new database status, task copy, query, drag/drop protocol or separate write service.
The owner-filtered canonical order and literal Unicode search are identical to List in each lane.
At compact width or text scale at least 1.3, both lanes remain in the same virtualized
scroll and the selected dock lane appears first; at width at least 640dp and normal font,
the two fixed Pending/Completed columns use virtualized paired rows. Quiet Gravity cards
give titles/dates their own width and reuse the existing 48dp completion/menu controls.
The Vistas menu retains reachable controls; Order is unavailable from the board and remains
the full canonical Pending List operation. Calendar and History routes remain independent.

A board movement is a deliberate accessible checkbox action with exact visible record,
owner lease and read-invalidation generation admission. It then calls the existing
completion/reopen operation with verified read-back and ambiguity/no-replay recovery.
No optimistic card movement or new ACK is introduced; a confirmed concurrent outcome can
converge through the same existing operation, without inventing a separate history entry.
The last confirmed board stays historical and read-only on stale/reload/error; unknown
initial data has no fabricated empty lanes. Confirmed empty, filtered no-match and stale
empty are distinct. Owner/lease/cold model transitions discard the previous composition.
The actual feedback capsule remains available for a valid receipt; idle focus/hero and
workload are not duplicated on the board.

Acceptance includes pure lane/order/filter/capacity and guarded movement/read-recovery
tests, actual 320dp/150% and wide personal fixture routes, held-write and owner/stale action
fences, and an isolated synthetic E Firebase owner with two real physical moves verified by
both native and the pinned Web SDK, plus unchanged history/task data and no extra navigation
writes. The user-facing candidate is versionCode **11** / **0.9.5-kanban** with a separate
compiled synthetic same-signer upgrade to 12. Exact hosted evidence, two independent
reviews, green main and private delivery are required; no stable 1.0 claim or physical
Google/device acceptance. No new permission, infrastructure, billing, production rule,
data model, or deployed Web change.


### Native localization candidate (TF-04c, pre-1.0)

VersionCode **12**, **0.9.6-locales** (synthetic same-signer probe 13) localizes actual Android
views and notifications through complete application-owned Android resource sets. The Android
language preference is not duplicated in app storage; no new permission, backend operation, account
re-authentication or data migration is introduced. Existing notification consent, times, channel ID
and user settings are preserved; only name/description and future generic notification text follow
the locale. Already posted notification text is not rewritten. All user-authored content and canonical
dates remain byte-identical; the display layer alone formats localized date/month/day names and
relative labels. The history window still shows its exact fixed zone and numeric 24h timestamps.
System/Google-provided account chooser UI remains the provider's own UI.

Release acceptance retains the complete synthetic regression gate and adds exact resource parity,
actual LocaleManager-driven Activity recreation, state/owner/history and channel preservation,
actual compact 320dp/150% rendering with full 48dp actions in all three languages and unsupported
locale fallback, plus language retention in the real offline synthetic same-signer APK upgrade.
No physical handset, legacy-API emulator or real Google account interaction is certified by this
candidate. Desktop translation, durable offline/cold recovery and stable release acceptance remain
separate; no web assets changed.
