# Local development — foundation and authentication

## Scope

The foundation is a synthetic-data-only modular monolith: a Ring/Jetty backend,
Reagent/re-frame browser shell, shared Malli health contract, explicit PostgreSQL
migrations, and automated checks. Approved Milestone 2A adds local accounts,
sessions, account administration and security audit. Donor, financial,
correspondence, import, donor audit and export features require later approval.
The login shell and health endpoints bind to loopback. This is not a
production deployment. Operations and privacy authority remains `operations.md`.

## Prerequisites and pinned versions

- Eclipse Temurin JDK **25.0.5+8.0.LTS** (JDK 25 LTS).
- Clojure CLI **1.12.5.1664**; the project pins Clojure **1.12.6** separately.
- Node **24.20.0**, with its bundled npm; `.nvmrc` records the version.
- Babashka **1.12.218** for development tasks (`bb.edn`).
- Docker Engine/Desktop with Compose v2. Local Compose was verified with
  **2.22.0-desktop.2**. Production containers/orchestration remain undecided.
- PostgreSQL **18.6**, pinned to a multi-platform image digest in `infra/compose.yaml`.

No global npm packages, Leiningen or editor integration are required.
Builds download Maven/Clojars/npm dependencies; runtime requires no cloud service.
Babashka is pinned in CI, with a matching minimum version in `bb.edn`.
Direct dependencies have exact versions in `deps.edn` and `package.json`;
`package-lock.json` locks the npm graph. Use `-Srepro` to exclude user Clojure
configuration. Maven transitive versions come from release POMs; there is no
claim of a full Maven lockfile or offline build.

## First start

Run commands from the repository root. Select the pinned JDK and Node using your
preferred runtime manager first. Docker Desktop must be running.

```sh
bb init
npm ci --ignore-scripts
bb db-up

bb migrate
bb create-admin # First setup only; interactive terminal required.
ALMA_UI_WATCH=true bb repl
```

The backend task supplies local runtime credentials. The listener is
`http://127.0.0.1:3000`. In another terminal, run:

```sh
bb ui
```

Open the application after the first browser compilation. Jetty serves both API
and assets; shadow-cljs supplies hot reload on loopback port 9630. The explicit
`ALMA_UI_WATCH=true` setting is for development only. The default Content
Security Policy permits scripts and connections from the application origin and
forbids embedding. The watch setting permits script evaluation and a WebSocket
to the loopback watcher while keeping frame protection. Restarting the browser root is
idempotent. Exit REPLy with Ctrl-D or `(exit)`; shutdown stops the backend,
watcher and nREPL and removes `.nrepl-port`. `bb repl` runs the same entry point
with reproducible CLI settings. `bb api` remains available without REPL tooling.

`bb init` creates random local credentials, preserves existing
files, and prints no values. Do not replace these files while retaining the
existing database volume: PostgreSQL bootstrap scripts run only on first
initialization, so changing files does not rotate database passwords.

## Configuration

Babashka tasks supply local secret-file paths when not explicitly configured,
using child-process environment variables. They never change your shell environment.
`bb integration` sets `ALMA_ENV=test` for its child process only.

Application precedence: `resources/config.edn`, optional EDN file named by `ALMA_CONFIG_FILE`,
then explicit environment overrides. Local EDN may override non-secret settings;
its `:database` map must not contain `:password`.

| Setting | Environment override | Default |
| --- | --- | --- |
| Environment | `ALMA_ENV` | `development`; `test` is also supported |
| HTTP host | `ALMA_HTTP_HOST` | `127.0.0.1`; only loopback permitted |
| HTTP port | `ALMA_HTTP_PORT` | `3000` |
| Database host | `ALMA_DB_HOST` | `127.0.0.1` |
| Database port | `ALMA_DB_PORT` | `5432` |
| Database name | `ALMA_DB_NAME` | `alma_spei_dev` |
| Runtime database user | `ALMA_DB_USER` | `alma_spei_app` |
| Runtime password | `ALMA_DB_PASSWORD_FILE` or `ALMA_DB_PASSWORD` | Required; mutually exclusive |
| Migration user | `ALMA_MIGRATION_USER` | Required by migration command |
| Migration password file | `ALMA_MIGRATION_PASSWORD_FILE` | Required by migration command |
| Integration administrator password file | `ALMA_TEST_ADMIN_PASSWORD_FILE` | Required only by integration suite |

Database connection and query timeouts default to 3 and 2 seconds; configure
`:database :connect-timeout` and `:query-timeout` in local EDN, each 1–30 seconds.
Invalid or missing configuration fails with a safe error. Backend configuration
is never sent to the browser. Keep secrets in ignored protected files, never in
shell history, committed examples or logs. `.secrets` is created with mode 0700
and new files with mode 0600.

For a non-default PostgreSQL port, set `ALMA_DB_PORT` for both Compose and the
application. Optionally copy `infra/compose.env.example` to `.env.compose.local`
and pass `--env-file .env.compose.local` to Compose. Compose does not export
settings into the JVM process.

## Database and migrations

The bootstrap administrator owns database creation. `alma_spei_migrator` can
create application tables in `public`; `alma_spei_app` has only explicitly granted
runtime privileges. No application credentials are superusers. The initial
migration creates `application_metadata`, containing one foundation version, and
grants runtime SELECT access. Migratus owns `schema_migrations` history.

```sh
bb migrate
# Local/test database only: reverse the latest migration.
# Direct CLI use requires the runtime and migration variables listed above.
clojure -Srepro -M:migrate down
```

Migrations never run during application startup. Keep applied migrations immutable
and add ordered `*.up.sql`/`*.down.sql` files for approved schema changes. A down
migration is not a production recovery procedure. Backups, deployment migrations,
and application import undo are separate mechanisms described in `operations.md`.

The JDBC DataSource opens short-lived connections without a pool. Connections and
transactions are scoped by next.jdbc. Pooling requires a later approved dependency
before business workloads; no connection state is shared between requests.

## Automated verification

```sh
bb check
bb integration
```

`bb check` runs lint, formatting verification, JVM unit/common tests, Node UI/common
tests, and an optimized browser release. Individual commands:

```sh
clojure -Srepro -M:lint
clojure -Srepro -M:format check
clojure -Srepro -M:format fix
clojure -Srepro -M:test
clojure -Srepro -M:ui -m shadow.cljs.devtools.cli compile test
clojure -Srepro -M:ui -m shadow.cljs.devtools.cli release app
```

`bb integration` supplies `ALMA_ENV=test` and local secret-file defaults.
Direct invocation of the Clojure integration alias requires those environment
variables explicitly (see the configuration table). Integration tests create
unique `alma_spei_test_<uuid>` databases through the separate
administrator connection, then remove only those generated databases in a
`finally` block. They do not clear or migrate the configured development database.
Do not supply production database credentials. All fixtures are synthetic.

After migrating development and starting the backend, verify optimized assets:

```sh
bb smoke
```

Browser acceptance: open the page, check Polish loading/ready/error states,
keyboard focus and the retry button; confirm one mounted application after hot
reload. Node tests do not replace this DOM check. Browser developer tools should
show successful JavaScript/CSS requests and no console errors.

Health endpoints:

- `/api/health/live`: 200 while HTTP is running, independent of database state.
- `/api/health/ready`: 200 with the expected foundation marker, 503 when the
  database/schema is unavailable; database work has bounded timeouts.
- Unknown `/api/*`: JSON 404; no HTML fallback.

The shared JSON contract is `{:status "ok"}` or `{:status "unavailable"}` after
keyword-key decoding. Closed Malli validation runs on JVM and JavaScript.
Operational details and exceptions are excluded from responses.

## Stop and restart

Stop shadow-cljs and the backend, then:

```sh
bb db-down
```

The volume persists. Restart with `bb db-up`; `bb migrate` is idempotent.
Do not use `down --volumes` unless intentionally discarding all local database data.
CI uses that option only for its own disposable environment.

## CI

GitHub Actions runs quality/build and PostgreSQL integration/HTTP smoke jobs.
It uses pinned JDK, Node, Babashka and CLI versions, immutable action SHAs, a verified
CLI installer and Babashka archive, the same Compose file, disposable generated secrets, read-only
repository permissions and job timeouts. npm caches are keyed by the lockfile.
No deployment or production secrets are involved. GitHub-hosted CI is a build-time
choice, not a production hosting decision. Do not upload database files, raw
application exceptions or secret-bearing artifacts.

## Known boundaries

Workbook parsing, backups and production
logging/monitoring are not implemented here. Account administration is protected
on the server; staff otherwise have equal future CRM capabilities.
The SLF4J API currently uses its default no-operation provider; a logging provider
and redaction policy require an approved follow-up. Startup failures and HTTP
errors intentionally expose only generic diagnostics. This foundation must not
process real personal data or listen on a public interface.

### Task #28 domain schema

`bb migrate` now also applies the approved donor/payment/audit migration.
It creates no donor records. PostgreSQL integration tests cover fresh installation,
upgrade preserving auth data, down/reapply in disposable databases, exact payments,
identity separation, archival and audit/runtime privileges. See
[the approved schema](task-28-schema-proposal.md). Importing, correspondence, source
mappings and production operation remain later work.

### Task #30 donor API

Donor create/list/detail/update and protected change-history endpoints are now
implemented; see [the API contract and verification](task-30-donor-api.md).
Run `bb migrate` before using the API locally,
then sign in and complete any required password change. Writes require the normal
session-bound CSRF token and exact configured Origin. No source import is enabled.

### Task #31 donor table

The authenticated navigation now includes **Darczyńcy**, with search, type/status
filters, sortable headers and paginated reads. See
[task-31-donor-list.md](task-31-donor-list.md) for behavior and state/privacy checks.
An empty migrated development database displays the Polish empty state; no real
donor data should be loaded. Details/editing is documented under #32 below; the
demo population command is documented under #33 below. Existing server authorization and synthetic-only restrictions
are unchanged.

### Task #32 donor card and editing

Open a row/name button in **Darczyńcy** to read a profile, payments and changes,
or edit approved profile fields. Stale saves preserve the draft and require an
explicit reload; unconfirmed saves are not automatically retried. See
[task-32-donor-details.md](task-32-donor-details.md). No donor creation UI, payment
editing, imports or production access is added. The synthetic population task #33
is documented below.

### Task #34 import foundation

`bb migrate` also applies the import identity/attempt/event/staging migration.
No HTTP upload or import UI is enabled yet. Backend services support bounded SHA-256
measurement, reservation, safe failure and explicit retry of a latest failed attempt,
without canonical donor/payment writes. See
[task-34-import-foundation-proposal.md](task-34-import-foundation-proposal.md).
Migration/integration tests cover upgrade/reversal, grants, duplicates, concurrent
reservations/retries, lifecycle/version checks and audit rollback using synthetic data.

### Task #33 synthetic demo data

Run `bb seed-demo synthetic.admin` after migration/account setup, supplying an
existing active administrator username. The developer-only command adds 20 clearly
synthetic profiles and 30 payments with audit in one transaction. It is repeat-safe,
rejects later edits/partial seeds, preserves unrelated data and creates no login.
Only the named local development database or generated isolated test databases
are permitted. See [task-33-synthetic-data.md](task-33-synthetic-data.md) for exact
counts, target guards, CLI output and failure behavior.

## Verification evidence (2026-10-25)

Verified locally using Temurin 25.0.5+8, Clojure CLI 1.12.5.1664, Node 24.20.0
and Compose 2.22.0-desktop.2 with the pinned PostgreSQL image:

- Lint: zero errors/warnings; formatting check and `git diff --check` passed.
- JVM: 6 tests, 29 assertions, zero failures/errors.
- JavaScript: 5 tests, 13 assertions, zero failures/errors.
- PostgreSQL: 3 integration tests, 19 assertions, zero failures/errors.
- Optimized frontend and development watcher compiled with zero compiler warnings.
- HTTP smoke verified health, Polish HTML, optimized JavaScript, and correct
  JavaScript/CSS content types under `nosniff`.
- Temporary headless Chrome verified mounted Polish ready/error/invalid-response
  states, retry recovery, and one root after repeated mount calls, with no
  JavaScript runtime exceptions.

The compiler dependency emits a JVM `sun.misc.Unsafe` deprecation notice, and the
Node test runner reports optional source-map support is absent. Neither caused a
test/build failure; no unapproved diagnostic dependencies were added.
GitHub Actions itself has not been run remotely; its equivalent local commands
passed. Interactive keyboard/accessibility review and a second person's clean
checkout rehearsal remain manual review tasks.

Babashka migration verification: `bb tasks`, `bb init`, `bb db-up`, `bb migrate`,
`bb api`, `bb check`, `bb integration`, and `bb smoke` were verified locally with
Babashka 1.12.218. Checks covered generated secret permissions, preservation of
existing credentials, and rejection of invalid or failed HTTP responses. The
unit/integration counts above remain unchanged. CI is updated to install the
pinned checksum-verified Babashka archive and use the same tasks; it has not been
run remotely.

## Backend REPL and reload-on-save

`clojure -M:repl` (or `bb repl`) starts the application, REPLy terminal, a
loopback-only nREPL on an ephemeral port, and a development source watcher.
The alias adds only development dependencies: `reply/reply` 0.5.1,
`nrepl/nrepl` 1.8.0, `cider/cider-nrepl` 0.63.1, and
`org.clojure/tools.namespace` 1.5.1. Ordinary application and frontend classpaths
do not include these direct development dependencies.

The entry point defaults to `.secrets/app-password` when neither runtime secret
environment variable is set. Explicit overrides take precedence. `bb init`,
`bb db-up` and `bb migrate` are still required on a fresh checkout. Do not run
`bb api` at the same time as the REPL on the same HTTP port.

Connect Calva using **Connect to a Running REPL Server in the Project**, select
Clojure, and use the port in `.nrepl-port`. The editor and REPLy share a JVM.
No extension is required to trigger save/reload; the backend watcher runs locally.

The watcher polls `src/api` and `src/common` every 300 ms, waits for a stable
file snapshot, stops the application, refreshes changed namespaces and their
dependents, then starts the application again. There is a brief HTTP interruption
and in-memory component state may reset. Database contents persist. Only `.clj`
and `.cljc` source files are watched. No migrations run during reload.

A syntax/compile error leaves the backend stopped while the REPL and watcher
remain available. Fix and save the file to retry, or call `(user/reload)`.
`@alma-spei.dev.reload/status` reports `:ready`, `:error`, or `:stopped`;
`@alma-spei.dev.reload/last-error` retains the last failure for local inspection.
Do not copy sensitive exception data into logs or issue reports.

Manual lifecycle helpers remain `(user/start)`, `(user/stop)` and `(user/restart)`.
When the watcher is active, another source save will start the application again.
Restart the entire development command after changes to dependencies, `dev/`
tooling, or resources/configuration. Frontend changes remain handled by `bb ui`.

`clojure -Srepro -M:repl:test-repl` runs the synthetic reload integration test.
It is included in `bb check` and CI; it verifies dependency-aware HTTP handler
reload, recovery after a malformed source file, and release of the listener on
shutdown without changing application source files or accessing PostgreSQL.

REPL workflow verification: REPLy terminal evaluation and the cider `info`
operation were verified against the running local nREPL. A saved backend file
triggered successful reload and the liveness endpoint responded afterward.
`bb check` passed with 6 JVM unit tests/29 assertions, 1 reload test/10 assertions,
5 JavaScript tests/13 assertions, lint/format checks, and the optimized build.

## PostgreSQL secret ownership on Linux

Compose mounts retain the host secret files' ownership and permissions on Linux.
A root container entrypoint copies the required files into `/run/alma-spei`, a
container-only tmpfs directory owned by `postgres` with mode 0700; copied secrets
are mode 0600. The official PostgreSQL entrypoint then drops privileges normally.
Host `.secrets/` permissions are unchanged. Role initialization fails immediately
on unreadable or empty passwords and on SQL errors.

The Compose health check authenticates the application account over TCP. It does
not report healthy during PostgreSQL's temporary Unix-socket-only init server.
Existing volumes are not reinitialized or repaired automatically; the wrapper does
not rotate passwords. CI always creates a fresh disposable volume.

Linux CI fix verification: reproduced unreadable runner-owned 0600 secrets and
password-less roles before the fix. With the wrapper, both roles had password
hashes, copied permissions were 0700/0600, and host permissions stayed 0600.
The PostgreSQL suite passed (3 tests/19 assertions) against both the Linux
ownership simulation and a fresh Compose project. Migration and backend HTTP
smoke checks also passed. Temporary test databases/containers were isolated from
existing development volumes. Remote Actions must be rerun after pushing.


## Milestone 2A authentication

Implementation and verification: [milestone-2-auth.md](milestone-2-auth.md).
Backend password hashing adds `buddy/buddy-hashers` 2.0.167. Routes use JSON,
no-store responses, HttpOnly/SameSite cookies, signed CSRF contexts, same-origin
checks and a 16 KiB request-body limit. Health routes stay public.

`bb init` also creates `.secrets/auth-secret` for signing CSRF contexts. Restart
after rotating it; open forms need a refresh. Override the path with
`ALMA_AUTH_SECRET_FILE`; the secret must contain at least 32 characters and cannot
be embedded in EDN. Use the exact configured origin, normally
`http://127.0.0.1:3000`; `localhost` does not satisfy a `127.0.0.1` Origin check.

`bb create-admin` refuses once any account exists. It asks for a username and
display name, then shows a generated temporary password once. At first login,
replace it with 8–128 Unicode code points including an uppercase letter, decimal
digit and punctuation/symbol; whitespace is prohibited. Usernames accept 3–64
ASCII letters/digits plus `.`, `_` and `-`, stored lowercase. Display names are
editable and usernames are fixed. Use synthetic identities in development.

Account administrators manage accounts in the Polish UI. Deactivation revokes all
target sessions; resets issue a new one-time temporary password. Own-password
changes require the current password and rotate the current session, revoking
all others. Sessions survive backend reloads, with 30-minute idle and eight-hour
absolute limits. Browsers can restore session cookies after restart; server
expiry remains authoritative.

Login limits are five attempts per normalized username and 30 per direct client
address within 15 minutes. Current-password verification has its own five-attempt
bucket. Successful login clears only the username bucket; the address limit counts
all login attempts. Backend restart does not reset database-backed limits. No
forwarded client-address headers are trusted. A database transaction lock serializes
security mutations; measure before increasing expected load.

The authentication migration adds users, credentials, identity mappings, sessions,
throttle buckets and append-only-to-runtime security audit events. Runtime has
explicit privileges separate from migration ownership. Rolling back this migration
removes authentication data; use only on disposable local/test databases. Security
audit retention and recovery after loss of all administrators need deployment policy.

## Bank upload and parser (#35)

See the approved [format, limits and API contract](task-35-bank-parser-proposal.md).
No additional migration is required beyond #34. Uploads remain synthetic-only;
the [Polish upload screen](task-36-import-upload.md) is available under **Import przelewów**. A signed-in staff session with a changed
password, matching Origin and session-bound CSRF header/cookie is required.

POST `/api/imports/upload` accepts multipart `file`, `source=bank`, and `separator`
(`;` or `,`) for CSV. XLSX accepts the documented four-column headerless structure.
Limits are 5 MiB file / 6 MiB body, 50,000 row-index/record ceiling, 4 columns,
4,096 characters/cell, 128 ZIP entries, 8 MiB expanded/entry and 32 MiB total.
Only one upload parser runs per process; another request receives 503. Non-upload
JSON forms keep their 16 KiB limit. GET `/api/imports/:id/rows?limit=25&offset=0`
returns persisted validation pages (maximum limit 100).

A parse failure response includes batch-id and, when successfully recorded, failed
batch/version. Retry by uploading the same bytes with `retry-batch-id`, `version`
and `confirmed=true` alongside normal fields. A changed filename cannot bypass
ordinary duplicate detection; successful retry retains original metadata. Never
use real workbook content in curl commands, terminal output or automated tests.

Temporary files/directories use owner-only permissions and are deleted after
success/failure. A hard process kill may leave private files; crash cleanup and
production storage/retention need operational approval. Startup recovery requires
a reachable database and assumes no other application process is handling imports.

Task 35 verification on 2026-11-08: `bb check` passed on checksum-verified Temurin
25.0.5+8, including the optimized UI build, reload test (1 test / 10 assertions)
and JVM/JavaScript suites. After the final multipart-only body-limit regression,
lint/format and JVM tests were rerun: 40 tests / 333 assertions, all passing.
JavaScript tests: 42 / 270. PostgreSQL/real HTTP integration tests: 48 / 409.
The local Node executable is 23.11.0; this run does not independently verify the
repository's pinned Node 24.20.0. No new Node dependency was installed.

## Polish upload screen (#36)

Open **Import przelewów** after signing in and changing any temporary password.
Use synthetic CSV/XLSX only. CSV requires an explicit separator; upload progress
is followed by a server-analysis state. The resulting 25-row report includes all
invalid rows and exact source locators, with unresolved currency clearly marked.
No donor or payment changes occur during this flow. Known failed attempts require
same-file selection and explicit retry confirmation; an uncertain response is never
automatically retried. Navigation/logout clears the local report and file input.
See [delivery and verification](task-36-import-upload.md).

## Review queue and manual comparison (#37)

**Weryfikacja importów** lists persisted bank batches awaiting review. Open a batch
from the queue or follow **Przejdź do weryfikacji** on its upload report. All rows,
including invalid rows, remain accessible. Submit a name query and choose **Porównaj**
to display the selected active/archived donor profile beside the unchanged source
text. No automatic name/address interpretation or decision save occurs.

GET `/api/imports/review?limit=25&offset=0` returns a bounded review queue; GET
`/api/imports/:id` returns current bank batch metadata; GET
`/api/imports/:id/rows/:worksheet/:row/comparison?donor-id=...` returns an authorized
source/profile comparison. Existing rows and donor-search APIs supply the other
pages. New endpoints require a staff session with completed password change and
expose no payment history or credentials. No new migration or dependency.

The UUID/page fragment restores the batch after reload. Search/selection is
transient; rows/progress are reread from PostgreSQL. Newly staged imports show zero
reviewed rows until #38 implements attributed decisions. See
[task 37 delivery and verification](task-37-review-queue.md). Use synthetic data only.

## Saved synthetic review decisions — Task #38

Apply the fifth migration with `bb migrate`. In **Weryfikacja importów**, compare a
profile and explicitly choose it, or manually create/reuse a proposed profile. Use
**Zapisz decyzję dla wiersza**; comparison alone still saves nothing. Specify currency
and evidence, choose payment disposition and confirm overlap review. Existing
payment lookup is scoped to the chosen donor. No currency is preselected.

Reload rereads the persisted row decision, reviewer/time and accepted versions. On
a conflict or unknown save outcome, the draft stays visible and writing is disabled
until explicit reload. Check history before deciding whether to resubmit. Preparing
a preview requires complete current decisions for every source row; negative and
invalid rows block it. Browse all effect/history/blocker pages. Preview does not
apply imports; no commit/undo controls are provided yet. Use synthetic data only.

`bb integration` includes isolated migration/grant/reversal, concurrent reviewer,
rollback fault-injection, exact payment-reference, proposal-reuse and immutable
preview checks. Portable JVM/JS contracts and UI state/transport tests run in
`bb check`. See [task 38 delivery notes](task-38-review-decisions-proposal.md).

## Synthetic execution APIs — Task #39

Apply the sixth migration with `bb migrate`. Normal startup keeps commit disabled.
For a disposable synthetic-only environment, explicitly start with
`ALMA_SYNTHETIC_IMPORTS=true bb api` (or `bb repl`). This enables a labelled fake
backup adapter; it does not make a real backup or enable production use. Leave the
flag unset for normal fail-closed behavior. No dependency installation is required.

Review rows against the current catalogue and prepare a v2 preview. Existing v1
snapshots stay readable but require fresh review/preview before execution. Call POST
`/api/imports/:id/previews/:preview-id/backup` with exact batch/catalogue versions,
then POST `/api/imports/commit` with exact batch/preview/digest/catalogue/backup IDs
and confirmation. Use authenticated same-origin requests with the session-bound CSRF
header. These endpoints are backend preparation for #40's confirmation screen.

GET `/api/imports` pages history; per-batch `/outcome`, `/commit-items` and
`/undo-eligibility` expose protected receipts/effects/blockers. POST
`/api/imports/undo-last` requires exact latest commit/batch identity/version and
confirmation. Exact replays return receipts without new writes. Undo preserves raw
payments and audit; normal donor payment pages/selectors exclude reversed payments.
A confirmed multipart retry of the latest undone attempt verifies original bytes and
creates fresh staging; it never inherits previous review/approval.

All app canonical writers, including manual donor edits and `bb seed-demo`, share
a catalogue gate. Canonical changes invalidate prior review evidence globally. This
can require re-review of unrelated rows; it deliberately favors correctness. The
used-database downgrade guard is not a backup/restore mechanism.

## Confirmation, history and undo screens — Task #40

**Historia importów** pages retained attempts with uploader labels and technical
row counts. Open an outcome to inspect attributed commit/undo receipts, original
preview, all applied effects and paged eligibility reasons. Upload dates and commit
dates are separate. Only current server eligibility permits **Cofnij ostatni import**;
a modal explains compensation and requires explicit confirmation. Later edits or
references stop undo and remain intact.

In review, prepare a current v2 preview and choose **Przejdź do zatwierdzenia**. The
screen starts with reads only. Default-disabled configuration explains unavailable
commit. When `ALMA_SYNTHETIC_IMPORTS=true` is explicitly enabled for synthetic local
use, request a labelled test confirmation, review every effect page, acknowledge
the synthetic limitation and press **Zatwierdź import testowy**. The fake adapter
creates no recoverable backup. Expiry or changed context clears/disables consent;
stale evidence must be reviewed again. A final metadata read precedes POST commit.

A lost response never triggers automatic retry. **Sprawdź wynik** reads authoritative
state. If the original request has not been confirmed, an explicitly chosen retry
uses the exact original transient request; no new approval context is fabricated.
Reload discards pending requests/consent and resumes protected reads. Fetch waits
are bounded at 120 seconds; transport abort does not promise server rollback.

An undone outcome offers **Wczytaj ten sam plik ponownie**. Staff must select a fresh
file, CSV separator and confirmation. The existing multipart protocol verifies
original bytes and creates a fresh attempt with zero review. Unknown upload results
link to history; known successor IDs take precedence over old predecessor metadata.
No old file, decision, financial assertion, backup or approval is copied.

Reloadable fragments contain only UUIDs and page offsets: `#imports/history/0`,
`#imports/batch/<uuid>/0`, `#imports/confirm/<batch>/<preview>/0`, and
`#imports/reimport/<uuid>`. Existing `#review/...` links remain supported. Logout
and auth failures clear private import state, including nested upload state.

## Private files and Windows compatibility — Task #50

Uploads and `bb init` share a dependency-free JVM file policy. POSIX targets keep
0700 directories/0600 files; Windows ACL targets receive and verify owner-only ACLs
before content is written. Unsupported providers fail closed. New empty paths may
be assigned to the application account; an existing installation is never reowned,
chmodded or silently repaired. Existing secrets must be nonempty private regular
files; symlinks/unsafe access are rejected without replacing values.

Babashka does not expose the ACL classes, so `bb init` delegates to the lean
`clojure -Srepro -M:init` alias using existing Clojure 1.12.6 only. Have the pinned
JDK and executable Clojure CLI available first. No JDBC/HTTP app or new library is
loaded. `bb init --directory <existing-parent>/new-directory` supports temporary
synthetic checks; normal `bb init` still uses `.secrets`. Output never includes values.

Shell files are pinned to LF through `.gitattributes`, including Windows autocrlf
checkouts. The unit suite verifies a separate real Git checkout. See
[Windows verification](windows-verification.md) for the required native Windows
11/JDK 25/Docker/QA checklist. POSIX and adapter tests are not native Windows evidence.
