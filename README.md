# Taskify

Taskify is a responsive task-management web application using native ES modules, CSS, Firebase Authentication and Cloud Firestore. Its current product focus is completing the web application's missing features and making them reliable on mobile. The owner updated the priority on 2026-12-24: finish the current web installation-control slice, then **complete and validate the pending web functionality before deciding whether an Android APK is useful**. APK packaging is deferred, not an automatic next phase.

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
| Native Android | No Gradle/Kotlin/Capacitor/native APK implementation or signed APK in the baseline. |
| Deployment | Documented canonical URL: [https://codeoverdose.es/Tasks/](https://codeoverdose.es/Tasks/), GitHub Pages behind the existing proxy. Last successful Pages workflow does not prove the canonical response or an installed client matches this source. |

The active project and technical source links are tracked in [Project Knowledge](https://github.com/metalfurius/project-knowledge/blob/main/projects/Tasks/README.md) (private hub; optional for local validation). The central status reports knowledge coverage separately from production acceptance.

### Technology and trust boundaries

- App entry: `index.html`, `styles.css`, `src/index.js`, `src/app.js`; components, services and pure helpers live under `src/`.
- Authentication and data access: `src/services/authService.js`, `firebase.js`, `taskService.js`, `historyService.js`. The app currently imports Firebase SDK modules from its CDN and SortableJS via an external script. An offline shell and release/update contract must account for these dependencies, rather than mixing revisions or blanket-caching arbitrary requests.
- Firestore data contracts include personal `tasks` and `history`, scoped by user identifier. Client filtering, session checks and local emulator fixtures are **not proof of deployed Firestore rules**. Do not change production data, rules, hosting, authentication providers, redirects or billing as part of documentation or routine client work. Test with isolated synthetic accounts and emulators; any later backend/access change needs separate scoped authorization and tests.
- Never record real task text, history, identifiers, credentials, personal media, auth tokens or production screenshots in source, issue/PR text, test fixtures or knowledge records.

## Product and technical roadmap

This is the single ordered roadmap and delivery queue, not a list of already-shipped features. Statuses: **next** = prioritized development slice; **planned** = prioritized subsequent scope, requiring criteria and narrow PRs; **design gate** = design first, with separate approval where access/data/backend/new permissions would change; **deferred** = no automatic execution; **accepted** = exact source, tests and required acceptance evidence available. Publication and physical-device acceptance are separate from code review or CI.

The 2026-12-24 knowledge refresh initially ordered PWA then APK; the owner subsequently prioritized completing the missing web functionality and quality before reconsidering any APK. This table supersedes that earlier sequence without rewriting historical knowledge records.

| Priority | Outcome | Status |
| --- | --- | --- |
| TF-00 | Refresh technical knowledge and make the roadmap truthful | Source reviewed; roadmap documented |
| TF-01a | Contextual web installation controls for Android | Current first bounded slice; not full PWA acceptance |
| TF-01c | Reliable canonical delivery, exact Pages revision and bounded cache reconciliation | Next, before calendar; edge contract first, client updater separate |
| TF-04a | Real calendar and date/task navigation | Planned after reliable delivery |
| TF-04b | Real Kanban view and touch/keyboard task operations | Planned |
| TF-04c | Actual EN/ES/FR localization | Planned |
| TF-03 | Durable offline task data and mutation reconciliation | Planned; owner/data isolation and security gate |
| TF-05a | Collaboration with explicit shared-task model and authorization | Design gate, then separately approved access/backend changes |
| TF-05b | Reliable, useful reminders and notification behavior | Design gate; separate permission/platform/cost decisions |
| TF-01b | Mobile usability, coherent PWA shell/update and complete quality evidence | Planned after the functional backlog |
| TF-02 | Personal Android APK based on the shared web application | Deferred; reconsider only after working web product and explicit owner decision |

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

### TF-03 — durable, account-safe offline task experience

Deliver a per-account durable local cache and explicit completeness/pending state, idempotent write replay, conflict/delete handling across login/logout, account changes, restarts and reconnect. Preserve server-authoritative ownership and existing data erasure semantics (including local caches/queued mutations). Define and test failure recovery, isolation, retention and bounded Firestore usage first; no false synced state, no empty recent-cache result presented as complete, no lost/duplicated/replayed-on-another-account task/history. An offline service-worker shell is not task persistence. If implementation needs changes to the backend, rules, access policy, retention of personal data or usage beyond existing authorization, stop that change at the design/review boundary and request specifically scoped approval.

### TF-05 — remaining collaboration and reminders

- **TF-05a Collaboration:** define shared-task ownership/roles, invitations, membership changes, access revocation, conflict/audit/cleanup and authorization model. Do not confuse the current per-owner realtime state with collaboration. Implement only isolated synthetic/locally testable parts until any necessary shared-data model, access or Firestore rules changes have separate explicit approval and emulator/security validation. No sharing real user content, creating external invitations or deploying backend changes as part of routine automation.
- **TF-05b Reminders:** improve the existing foreground reminders against defined due-date/time-zone, active account, lifecycle, deduplication, retry and cancellation behavior. Treat reliable background or OS/push reminders separately, since they require supported platform, permission, privacy and zero-additional-cost feasibility decisions. Do not promise closed-app delivery or request new permissions automatically.

### TF-01b — polished, tested mobile web application and PWA quality

The installed web experience is useful if it follows real task workflows with honest network state and safe updates; preserve the initial TF-01a controls and identity.

1. **Baseline and constraints.** Audit the actual canonical HTTPS entry and manifest/icon URLs, Firebase configuration and Auth behavior without exposing configuration values, browser installation criteria, viewport/keyboard/touch behavior, existing dependency/revision contract and free test tooling. Bind observations to exact source and deployment; separate inspection, emulated browser evidence and physical device acceptance. Do not assume a service worker alone determines Android installability.
2. **Installability and identity.** Verify stable manifest identity, start URL and scope below canonical `/Tasks/`, usable standard/maskable icon treatment, standalone launch and contextual guidance. Preserve the URL and account/data model; verify launch and reload in scope.
3. **Coherent shell / safe update.** If a service worker is introduced, limit its scope to Taskify and cache only an explicit allowlist of public versioned static assets, with release identity and cache transition rules. Keep the full local module graph and any required external public dependencies coherent; account for unavailable CDN assets. Never cache Auth, tokens, Firestore/network API responses, personalized records or cross-origin auth callbacks in a service worker. Do not intercept writes. Stage updates until required assets are available; prevent partial/mixed releases, clear only Taskify-owned obsolete caches when safe, and document recovery/rollback. In an offline shell, distinguish data actually available under TF-03's approved contract from missing/incomplete data or pending writes; no false server-confirmed states.
4. **Mobile everyday journey.** Verify actual supported browser/standalone Auth behavior, sign-in/out, add with and without date, complete/reopen, edit text, priority/order, search, history, calendar, Kanban, locale switching, reminders and deletion confirmations in an isolated full app flow; collaboration only within its approved model. Validate focus, keyboard overlap, touch targets, responsive layouts, scrolling, visible error/loading/offline state, retries, date handling and no account-data bleed. Maintain desktop/browser behavior; Auth redirect changes need their own approved handler/storage validation rather than a blind fallback.
5. **Acceptance.** Run existing gates and focused end-to-end tests for the real product entry, manifest/start/scope, Android Chromium and supported WebKit, synthetic Auth state lifecycle, accepted core/new journeys, security and offline behavior. If SW introduced, test offline cold startup, installed launch/reload, failed update, consecutive revisions, old-cache cleanup, online recovery and no auth/private HTTP data in Cache Storage. Verify each authorized published artifact against source/revision and canonical responses. If available tools only emulate Android, mark the real installed launch/login/operation on Android as pending; the owner can confirm that final device gate without a developer desktop. Do not declare mobile/PWA complete or decide APK is necessary based solely on CI.

### TF-02 — personal Android APK (deferred, conditional)

Do not start this work automatically. Reassess only after the web functionality and mobile quality have been accepted; the owner must explicitly decide that APK packaging brings additional value. If approved, use the same authoritative web core and data model; do not maintain a parallel task implementation.

1. **Choose packaging from evidence.** Compare free tooling routes such as a Trusted Web Activity (whose verified origin may need Digital Asset Links at the canonical origin) and a local Android wrapper around shared web assets. A choice is not made yet: decide from install/update behavior, supported Google/Firebase Auth integration, origin, offline/security constraints, and actual required access. Do not silently change the origin's root website or add authentication/hosting configuration. Never rely on Google OAuth inside an unsupported embedded WebView; use a supported browser/system/native authentication flow and validate redirect/return, sign-out and account isolation before selecting an implementation. For the web entry, changing popup to redirect requires storage-partitioning/handler-origin validation, not a blind fallback. A Trusted Web Activity requires a matching origin association (including the APK signing identity), not merely a web manifest beneath /Tasks/.
2. **Reproducible personal build.** Document Android SDK/JDK/tool versions, pinned dependencies and build/install commands, application identifier, supported Android versions, permissions and data/storage boundaries. Produce an installable test artifact with version and source hash; verify install, launch, safe failure of login/network, core task flows and emulator reinstall/upgrade. Preserve data across authorized updates or explicitly disclose migration limits. Test with synthetic, isolated data. No sideloading without the owner's action, and no lower security controls to ease installation.
3. **Signing and delivery.** Define stable signing/upgrade ownership for a personal install. Keep private signing material and secrets outside the repository/artifact logs; do not require a paid account, store listing, ad SDK, new subscription or paid infrastructure. A debug artifact or emulator test is not an accepted release or a physical device result. Hand over a signed artifact only with provenance, integrity check, safe installation instructions and the exact known acceptance limitations. Store publication and any new external account/billing/backend requirement are out of scope without specific approval.

## Usage

1. Open the web application and sign in with Google.
2. Add a task with an optional due date; use the Pending, Completed and History tabs.
3. Edit text, complete/reopen, search and reorder tasks; use the settings for deliberate deletion actions.

TF-01a provides installation guidance where supported, but the full validated web/PWA experience remains in the roadmap. An Android APK is deferred until the owner chooses it after completing the web product.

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

This cut does not install a service worker, cache Auth/Firestore or user data, reload an active session, implement offline support, or prove physical Android installation. Already-open/browser-cached clients are not forcibly upgraded by an edge purge; a later client-updater slice must preserve edits and state before activating a complete verified release. CDN-normalized HTML is compared structurally by the control plane; non-HTML assets must match exact SHA-256 bytes. A stale canonical entry is a failed publication, not a successful delivery merely because CI is green.
