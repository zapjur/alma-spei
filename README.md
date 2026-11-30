# Alma Spei — Donor Management System

A Polish-language internal donor CRM for Alma Spei hospice, with a strong focus on reliable consolidation of donor and donation data from multiple sources.

## Agreed stack and development approach

- Monorepo with Clojure modular monolith (backend), ClojureScript with Reagent/re-frame (frontend), PostgreSQL, and shared `.cljc` code.
- Prefer Malli schemas for shared domain contracts and validation; confirm precise library choices and version compatibility in a proposal before implementation.
- Tests from day one, especially unit and integration tests around matching, imports, auditing, and rollback.
- Desktop-first, Polish-language application; English identifiers, technical documentation, agent instructions and prompts.
- Small controlled delivery phases. Codex must propose a plan and wait for approval before material implementation.

## Documentation

- [Requirements](docs/requirements.md)
- [Architecture](docs/architecture.md)
- [Data model](docs/data-model.md)
- [Import workflow](docs/import-workflow.md)
- [UX strategy](docs/ux-strategy.md)
- [Operations, security and handover](docs/operations.md)
- [Decision log and open questions](docs/decisions.md)
- [Implementation roadmap](docs/implementation-plan.md)

## Development foundation

Milestone 1 provides a local application skeleton and synthetic-only test harness.
See [Local development](docs/development.md) for prerequisites, startup, migrations,
configuration, tests, CI and current limitations. It is not ready for production
or real donor data.

## Launch locally

Prerequisites: JDK **25.0.5+8.0.LTS**, Clojure CLI **1.12.5.1664**, Node **24.20.0**
(with npm), Babashka **1.12.218**, and running Docker Desktop/Engine with Compose v2.
Select these tool versions first, then run commands from the repository root.
Babashka installation options are in the [official guide](https://book.babashka.org/#_installation);
CI installs the pinned release with checksum verification.

In terminal 1, prepare PostgreSQL, apply migrations, and start the backend:

```sh
bb init
npm ci --ignore-scripts
bb db-up
bb migrate
# First setup only: create a named administrator in this terminal.
bb create-admin
ALMA_UI_WATCH=true bb repl
```

In terminal 2, start the frontend compiler with hot reload:

```sh
bb ui
```

After compilation completes, open **http://127.0.0.1:3000**. The Polish login
screen should appear. Sign in using the generated temporary
password and choose a new password before continuing. Keep both terminal processes running.
The backend command opens REPLy and starts an nREPL with cider middleware on
loopback. Save a `.clj`/`.cljc` file under `src/api` or `src/common` to reload the
backend inside the same JVM. Application components briefly stop and restart;
in-memory component state may reset, while database contents remain intact.
Use `ALMA_UI_WATCH=true` on the backend when running `bb ui`. The flag enables
the loopback-only hot-reload connection and script evaluation required by the
development compiler. In PowerShell, set `$env:ALMA_UI_WATCH = 'true'` before
running `bb repl`. Optimized builds use the default policy.

In VS Code with Calva, use **Connect to a Running REPL Server in the Project**,
select the Clojure project, and use the port in `.nrepl-port`. The terminal REPL
and editor share the JVM. Run `(user/reload)` for a manual reload. A syntax error
leaves the REPL/watcher running; fix the file and save to recover. The backend
stays stopped until a reload succeeds.

Changes to dependencies, development tooling, or configuration resources require
restarting the development command. Frontend save/reload is handled by `bb ui`.
For an optimized build without a watcher, run `bb build` before `bb api`,
instead of starting `bb ui`.

Local passwords are stored in ignored `.secrets/` files. `bb init` preserves
existing files; rerunning it does not rotate passwords in an existing database.
The tasks supply local secret-file paths automatically; no manual exports are
needed. Explicit environment overrides still take precedence.

## Run checks

Run these commands from another terminal at the repository root:

```sh
# Lint, formatting, JVM/JavaScript tests, and optimized frontend build.
# Stop bb ui first: watcher and release builds write to the same directory.
bb check

# PostgreSQL integration tests; bb db-up must have completed.
bb integration

# HTTP smoke checks; backend/database must be running, with compiled assets.
bb smoke
```

Run `bb tasks` to list available commands. Tasks are declared in `bb.edn`, with
Clojure helper functions under `dev/alma_spei/dev/tasks.clj`. They use Babashka
built-ins; no additional Clojure or npm libraries are required for the helpers.
Node remains necessary for the frontend. Integration tests use isolated synthetic
databases.

Exit REPLy with **Ctrl+D** or `(exit)`; stop `bb ui` with **Ctrl+C**. Then stop PostgreSQL:

```sh
bb db-down
```

This preserves the database volume. Repeat the launch commands to restart.
See [Local development](docs/development.md) for configuration and troubleshooting.


## Local accounts

Account administrators use **Konta użytkowników** to create named accounts,
reset passwords, deactivate accounts and designate additional administrators.
Temporary passwords appear once for secure handover. Usernames cannot change.
Sessions expire after 30 idle minutes or eight hours total. `bb create-admin`
requires an interactive terminal and refuses once any account exists.
Use synthetic accounts only; see [authentication](docs/milestone-2-auth.md).

After signing in and changing any temporary password, open **Darczyńcy** to search,
filter and sort the paginated donor table. An empty database shows an empty list;
no real donor data should be loaded. See [donor list UI](docs/task-31-donor-list.md).
Open a donor row to view profile/payment/change history and edit profile fields;
see [donor card and editing](docs/task-32-donor-details.md). Saves require a current
version and report conflicts without overwriting newer changes.

To add a synthetic demonstration dataset after migrations and administrator setup,
run `bb seed-demo synthetic.admin` with your existing synthetic administrator's
username. It loads 20 profiles and 30 payments transactionally; unchanged repeats
add nothing, and edited seed records are preserved with a conflict explanation.
See [synthetic demo data](docs/task-33-synthetic-data.md). No real workbook data is used.

The backend also accepts bounded synthetic bank CSV/XLSX uploads with persisted
row validation reports; see the [bank upload contract](docs/task-35-bank-parser-proposal.md).
Open **Nowy import** in the sidebar to upload a synthetic bank file and inspect its paged
validation report; see [the upload screen](docs/task-36-import-upload.md). Upload
staging changes no donors or payments and does not establish currency or financial
deduplication rules.

Open **Do weryfikacji** to reopen a staged bank batch, browse every row, and
manually search/compare donor profiles side by side. The batch/page link survives
reload. Browsing saves no linkage decision; see [the review queue](docs/task-37-review-queue.md).

Reviewers can now explicitly save an existing-donor choice or reusable proposed
profile, verify currency and payment overlap, and prepare an immutable paged
preview. Decisions retain reviewer/time/version and survive reload; conflicts
preserve the local draft. See [saved review decisions](docs/task-38-review-decisions-proposal.md).
Preview creates no canonical donor/payment and is not final import approval.

The [task 39 backend](docs/task-39-import-commit-undo-proposal.md) can atomically
apply an explicitly confirmed current preview and compensate the latest committed
import. Original records/history remain; reversed payments leave normal payment
reads and unchanged import-created donors are archived. Commit is disabled by
default. An explicitly enabled synthetic backup adapter supports development only;
it creates no recoverable backup. Final confirmation/history controls are #40.

Open **Historia importów** to view attempts, committed outcomes and compensation.
A current saved preview offers **Przejdź do zatwierdzenia**, with explicit synthetic
backup/approval steps. Undo requires a confirmation dialog and current server
eligibility. An undone attempt offers a fresh-file reimport flow; history remains.
See [the confirmation and history UI](docs/task-40-import-summary-proposal.md).

The [automatic reconciliation flow](docs/automatic-reconciliation.md) prepares
exact donor matches, new profiles and payments after one set of source settings.
The summary shows totals and only ambiguous cases need human decisions. Final
approval still applies the immutable preview transactionally. The
[fictional Polish samples and testing guide](docs/testing-samples/README.md) include
a positive 250 PLN example and separate ambiguity/invalid examples. Existing demo
records are preserved; no database reset or schema change is needed for this UI fix.

Windows compatibility uses the target filesystem's POSIX or ACL protection for
private uploads and initialization. `bb init` runs a small JVM command with the
already pinned Clojure runtime. See [Windows verification](docs/windows-verification.md)
for native checks still required; unsupported private storage fails closed.
