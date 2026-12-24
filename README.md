# Taskify

Taskify is a responsive task-management web application using native ES modules, CSS, Firebase Authentication and Cloud Firestore. Its current product focus is personal task management and a reliable mobile experience. The owner confirmed the next delivery order on 2026-12-24: **installable web app (PWA) first, personal Android APK second**.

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

This is the single ordered roadmap and delivery queue, not a list of already-shipped features. Statuses: **baseline** = source inspected; **next** = first authorized development slice; **planned** = authorized subsequent phase; **candidate** = proposed backlog requiring a decision before automatic implementation; **accepted** = exact source, tests and required acceptance evidence available. Publication and physical-device acceptance are separate from code review or CI.

| Order | Outcome | Status |
| --- | --- | --- |
| TF-00 | Refresh technical knowledge and make the roadmap truthful | Source reviewed; roadmap documented |
| TF-01 | Taskify usable and installable as a PWA on Android | Next |
| TF-02 | Installable personal Android APK based on the shared web application | Planned after TF-01 |
| TF-03 | Durable offline task data and mutation reconciliation | Candidate; not an automatic prerequisite of TF-02 |
| TF-04 | Real calendar, Kanban and localization improvements | Candidate |
| TF-05 | Collaboration and background reminders | Candidate; security/data/platform design required |

### TF-00 — knowledge refresh

Identify the current source, distinguish implemented behavior from placeholders, retain historical quality evidence and document the product sequence and acceptance gates. This roadmap refresh is documentation only; it does not establish a new product baseline or perform Android QA. Its delivery PR must contain an immutable knowledge change record, keep the central source contract intact, and pass the existing required checks. The hub can propose its normal synchronization PR after merge.

### TF-01 — installable mobile web application

Deliver one independently reviewable slice at a time. The outcome is the existing personal-task flow in an installed Android web app, not a rewrite or a native release.

1. **Baseline and constraints.** Audit the actual canonical HTTPS entry and manifest/icon URLs, current Firebase configuration and Auth behavior (without exposing configuration values), browser installation criteria (do not assume service-worker presence alone determines Android installability), viewport/keyboard/touch behavior, existing dependency/revision contract, and available free test tooling. Bind observations to the exact source and deployment; do not use real task data. Separate code inspection, emulated browser evidence and device acceptance.
2. **Installability and identity.** Use a stable manifest identity, start URL and scope below the canonical `/Tasks/` base, usable standard/maskable icon treatment, standalone launch, and contextual installation guidance that does not rely on a browser-specific install event as the only path. Verify that home-screen launches and reloads stay within the app scope. Preserve the canonical URL and existing task/account model.
3. **Coherent shell / safe update.** If a service worker is introduced, limit its scope to Taskify and cache only an explicit allowlist of public versioned static assets, with release identity and cache transition rules. Keep the full local module graph and any required external public dependencies coherent; account for unavailable CDN assets. Never cache Auth, tokens, Firestore/network API responses, personalized records or cross-origin auth callbacks in a service worker. Do not intercept writes. Stage an update until its required assets are available; avoid partial/mixed releases, clear only caches owned by Taskify when safe, and document recovery/rollback. A cold offline shell can show a truthful unavailable/offline state; do not show an empty task list as complete or a pending local save as server-confirmed. Durable offline data/queued writes are **not** a requirement of this first PWA slice.
4. **Mobile everyday journey.** With documented browser/standalone Auth behavior, verify sign-in/out, add with and without date, complete/reopen, edit text, priority/order, search, history and confirmation for deletion in an isolated test flow. Check focus, keyboard overlap, touch targets, scrolling, visible error/loading/out-of-connection status, retry, date handling and no account-data bleed. Maintain desktop/browser behavior; don't make the placeholder modes a condition of basic installation.
5. **Acceptance.** Run all existing gates and add tests focused on manifest/start/scope, application-entry smoke in mobile Chromium and supported WebKit, synthetic Auth state lifecycle, core journeys and security. If SW is added, test cold offline with expected truthful UI, installed launch/reload, failed update, consecutive revisions, old-cache cleanup, online recovery and no auth/private HTTP data in Cache Storage. Verify a deployed artifact against its source/revision and canonical asset responses only after an authorized publication. If the available tools can only emulate Android, mark the real installed launch/login/operation on Android as pending. The owner can confirm that final device gate without needing a developer desktop. No declaration of TF-01 acceptance on device until verified.


#### TF-01a — Android installation controls

The web app is intended to run under the canonical `/Tasks/` path. Its manifest explicitly preserves that identity (`id: /Tasks/`) and resolves start URL and scope relative to the manifest. In Chrome on Android, the compact **How to install** control explains the browser-menu route (Install app or Add to Home screen, if offered). **Install Taskify** only appears when the browser actually offers an install prompt; the app waits for your click, uses that offer once, reports cancellation or request acceptance accurately, and hides the controls on an observed installation/standalone launch.

This is the first mobile installation UX slice, not a complete PWA or APK release: no service worker, offline task store, Firebase/Auth changes or background permissions are included. Browser availability, installed-device login and actual Android installation have not been certified; continue using the web app if its browser does not offer installation.

`npm run test:browser` includes the mobile and desktop installation-control regression against the real HTML/manifest/assets under a local `/Tasks/` preview. The product authentication entry is deliberately isolated in this fixture; synthetic browser prompt/display-mode events test the control state machine, not physical Android installation or sign-in. Keep the existing tests and independently versioned install-control assets together.


### TF-02 — personal Android APK

Start after the PWA baseline has been validated to its stated criteria. Use the same authoritative web core and data model; do not maintain a parallel task implementation.

1. **Choose packaging from evidence.** Compare free tooling routes such as a Trusted Web Activity (whose verified origin may need Digital Asset Links at the canonical origin) and a local Android wrapper around shared web assets. A choice is not made yet: decide from install/update behavior, supported Google/Firebase Auth integration, origin, offline/security constraints, and actual required access. Do not silently change the origin's root website or add authentication/hosting configuration. Never rely on Google OAuth inside an unsupported embedded WebView; use a supported browser/system/native authentication flow and validate redirect/return, sign-out and account isolation before selecting an implementation. For the web entry, changing popup to redirect requires storage-partitioning/handler-origin validation, not a blind fallback. A Trusted Web Activity requires a matching origin association (including the APK signing identity), not merely a web manifest beneath /Tasks/.
2. **Reproducible personal build.** Document Android SDK/JDK/tool versions, pinned dependencies and build/install commands, application identifier, supported Android versions, permissions and data/storage boundaries. Produce an installable test artifact with version and source hash; verify install, launch, safe failure of login/network, core task flows and emulator reinstall/upgrade. Preserve data across authorized updates or explicitly disclose migration limits. Test with synthetic, isolated data. No sideloading without the owner's action, and no lower security controls to ease installation.
3. **Signing and delivery.** Define stable signing/upgrade ownership for a personal install. Keep private signing material and secrets outside the repository/artifact logs; do not require a paid account, store listing, ad SDK, new subscription or paid infrastructure. A debug artifact or emulator test is not an accepted release or a physical device result. Hand over a signed artifact only with provenance, integrity check, safe installation instructions and the exact known acceptance limitations. Store publication and any new external account/billing/backend requirement are out of scope without specific approval.

### Candidate follow-on backlog — no automatic expansion

- **TF-03:** per-account durable local cache, explicit completeness and pending status, idempotent write replay and conflict/delete handling across login/logout, account changes, restarts and reconnect. Preserve server-authoritative ownership and existing data erasure semantics (including local caches/queued mutations). Define and test failure recovery, isolation, data retention and bounded Firestore usage before enabling it. Do not treat SW caching as task persistence.
- **TF-04:** investigate real calendar and Kanban view journeys and text translations (currently placeholders); define accepted date semantics, localized labels, keyboard/touch operations, and narrow PRs. Do not treat saved language preferences or active sidebar styling as translated views.
- **TF-05:** design collaboration separately with a clear authorization/data model, rules/emulator/security validation and owner approval before sharing user content or changing access. Background notifications require separate permission, platform and cost evaluation; foreground toasts are not a promise of reliable alarms.

## Usage

1. Open the web application and sign in with Google.
2. Add a task with an optional due date; use the Pending, Completed and History tabs.
3. Edit text, complete/reopen, search and reorder tasks; use the settings for deliberate deletion actions.

The PWA install journey and Android APK delivery are roadmap items, not installation instructions for an already accepted release.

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
