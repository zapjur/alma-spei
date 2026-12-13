# Decisions and open questions

## CONFIRMED — province selection (#92)

Province is optional and manual entry accepts only the 16 canonical Polish
voivodeship names. Master imports match those names ignoring letter case and
Polish diacritics; other nonblank values make the row invalid. The migration
normalizes only recognized existing values, records an automated audit event and
advances the donor version so a later import undo cannot silently overwrite it.
It stops without exposing donor values if an existing province is unrecognized;
staff must correct such values before retrying. No new dependency is required.

Updated 2026-10-25 from stakeholder instructions. CONFIRMED denotes explicit requirements, PROPOSED denotes unapproved design, and OPEN denotes missing evidence or approval. The baseline initially authorized documentation only. The Milestone 1 approval below authorizes the foundation implementation.

## CONFIRMED — product and engineering

- Central CRM with individuals, businesses and organizations; seed from the master then reconcile tax designation and bank transfer sources through distinct adapters sharing common services.
- Source descriptions are preliminary; inspect actual workbooks securely before final fields, mappings, identifiers, matching thresholds or deduplication rules.
- Donor profiles and contribution histories are separate. Preserve relevant transaction detail and provenance; do not retain every input field by default.
- Separate donor identity from correspondence recipients/groups. Prevent duplicate spouse/group mail without combining donor financial histories or treating shared addresses as identity.
- Manual donor corrections, explicit duplicate merges, archiving, certain-only auto-linking, human review for ambiguity, no silent conflicting overwrites.
- Monthly/annual summaries, tax-designation identification evidence, names/postal-address mailing exports and CSV/XLSX exports are MVP scope.
- Preview and explicit approval before transactional import commit; import history, repeated-file detection, payment deduplication and actor/time/field before/after audit.
- Undo only the latest committed import through import-specific compensation. Stop on conflict, preserve later edits, and keep audit history. Backups are a separate recovery mechanism.
- Individual accounts, equivalent initial staff capabilities, no self-registration. MVP uses local username/password authentication, secure hashing and server-managed sessions.
- Replaceable/configurable authentication boundary; stable internal users, external-identity mappings, provider-independent sessions and app-owned authorization. External OIDC/LDAP/AD/SSO implementations are deferred.
- Preferred production direction is hospice-owned/administered infrastructure, on-premises support and expected internal-network access; no mandatory cloud. Final hosting design requires hospice IT consultation.
- TLS, network restrictions, protected PostgreSQL, daily and pre-import backups, reproducible installation, upgrade/restore/rollback and operational handover are required. Internal networking does not replace security.
- Synthetic development/test data; hospice confirms organizational/GDPR requirements before real personal data. No invented legal retention periods or compliance claims.
- Monorepo, modular monolith, Clojure, ClojureScript with Reagent/re-frame, PostgreSQL, `src/api`, `src/ui`, `src/common` and portable shared `.cljc` models/Malli schemas/utilities. Malli preferred; precise dependencies/versions need approval.
- Unit/integration tests from inception; English technical artifacts and Polish UI. Plan and explicit approval before substantial coding/dependency decisions. Initial implementation is a scaffold, not the entire CRM.

## PROPOSED — requires approval before implementation

- Module and API boundaries, Clojure CLI/shadow-cljs build strategy and supporting directories in [architecture](architecture.md).
- Candidate relational entities, separate unresolved aggregate observations, provenance/rule versions and synthetic generator design in [data model](data-model.md).
- Staging lifecycle, preview version checks, serialized commit/undo checks and atomic compensation in [import workflow](import-workflow.md). Transactional commits and safe compensation themselves are confirmed requirements.
- Small provider interface, identity resolver, mapping uniqueness, server session service, Argon2id, local provisioning/reset mechanics and configuration described in [architecture](architecture.md). Authentication requirements are confirmed, exact implementation is not.
- Reverse proxy/application/PostgreSQL topology; host/VM versus containers; Docker Compose as a local-development option only.
- Protected deployment artifacts, backup verification gates, compatible schema upgrades and procedures in [operations](operations.md); exact tooling and policy values need review.

## OPEN — hospice staff / data owners

- Secure access to the three files (not present in repository); worksheets, layouts, formulas, dates, sizes, malformed values and source identifiers.
- Are 2021–2025 values indicators, amounts or mixed? What do 2026 monthly cells and summary represent? Do they overlap bank or tax data?
- Taxpayer/spouse identity and amount attribution, tax/receipt year, purpose semantics and financial overlap; what constitutes confirmed tax identification?
- Approved matching evidence, address normalization, payment identity, genuine repeated identical payments, corrections/refunds and currency/date basis for summaries.
- Mailing recipient conventions, spouse/group consent or instructions, shared address exceptions and export templates.

**Confirmed for correspondence groups:** Archiving a member removes that membership;
the group is dissolved if fewer than two members remain or its primary recipient is
archived. Merging profiles retains one membership within the same group, transfers
source membership to an ungrouped target, and rejects merges across different groups
until staff resolve the memberships. Primary status transfers to the merge target.
Groups with fewer than two members after a merge dissolve. These rules were approved
for task 99; other archive and mailing policies remain open.

**Confirmed for task 100 suggestions:** Compare complete street, postal code and
city using the existing Unicode, case, whitespace, street-prefix and postal-code
normalizers. Incomplete addresses produce no suggestion. This supports manual
correspondence selection only and does not approve identity matching or automatic
grouping from a shared address.
- Deliberate reprocessing and undo/reimport policy; latest-eligible-import behavior after an undo; source/staging retention and audit visibility.
- Local account provisioner/reset authority, deactivation process and future identity infrastructure.
- Lawful basis, privacy notices, access/export/deletion handling, retention and legal holds; hospice privacy owner approval before real data.

## OPEN — hospice IT / operational owners

- Available host/VM, OS/resources, runtime/orchestration, internal DNS/TLS, firewall and any remote-access policy.
- PostgreSQL administration, protected backup storage, encryption/key custody, retention, pre-import backup latency and restore drills.
- Recovery point/time objectives, monitoring destination, incident contacts, maintenance windows and software/security update ownership.
- Export delivery/expiry and secure temporary-file cleanup; audit and credential storage protections.
- Exact library versions and compatibility evidence, installation artifacts and release support policy.

## Decision process

For each implementation milestone, document outline, affected files, schema/API changes, dependencies/versions, tests, risks and questions, then obtain explicit approval. Record date, approver, rationale and tradeoffs when accepting a proposal. Do not mark proposals accepted merely because they appear in this repository.

## CONFIRMED — Trello execution workflow (2026-11-07)

The user approved proceeding with the [Trello delivery plan](trello-work-plan.md):
sequential tasks, one branch per task stacked from updated `main`, and attribution
to assigned contributors using user-confirmed Git identities and assignment
corrections. Authentication is already merged. Missing discovery evidence, exact
domain schema and new parser dependencies retain their explicit gates; no source
field semantics or production permissions are inferred from this approval.

## CONFIRMED — Task #28 domain schema (2026-11-07)

After user-directed local structural inspection, the user explicitly approved
[the exact donor/payment/audit proposal](task-28-schema-proposal.md). Approval
covers three donor types, nullable address storage, independent exact payment
facts with explicit currency/date, archive/version state, stable user attribution,
protected field-level before/after audit, migration grants and synthetic integration
tests. No new dependency is required. Historical aggregate meanings, tax attribution,
matching, source adapter contracts, real data processing and production remain gated.

## CONFIRMED — Task #29 execution (2026-11-07)

The user instructed pushing the completed #28 branch and proceeding to #29 under
the Trello plan. Shared manual-entry contracts require type, display name and
locality, validate supplied Polish postcodes, reject unknown fields and return
Polish errors. Nullable read addresses remain distinct from manual form policy;
international editing/import policy is not inferred. See
[the delivery notes](task-29-donor-contracts.md). No dependencies or migrations added.

## CONFIRMED — Task #30 execution (2026-11-07)

The user instructed proceeding to #30 on a branch based on #29. Delivery follows
the planned authorized donor REST API, parameterized persistence, paginated reads,
version-conflict handling and transactional field audit. PUT replaces the editable
profile and omitted optional values clear to null; no-op edits retain their version.
See [delivery details](task-30-donor-api.md). No dependency/schema changes or
production/source-processing approval is inferred.

## CONFIRMED — Task #31 execution (2026-11-07)

The user instructed proceeding to #31, the donor-list UI on a branch based on #30.
Delivery includes Polish name/type/locality/status display, submitted search,
immediate filters, sortable headers, bounded pagination and explicit loading/error/
session states. Request IDs reject late responses and leaving the screen clears
donor data. See [delivery details](task-31-donor-list.md). No dependency, schema,
source-processing or production scope is added.

## CONFIRMED — Task #32 execution (2026-11-07)

The user instructed proceeding to #32 on a branch based on #31. Delivery adds the
donor card/edit form and read-only payment/change-history screens, with shared
Polish validation, captured edit versions, explicit conflict handling and data
cleanup. The existing protected history DTO adds the actor's current display name
alongside its stable actor ID for readable attribution. See
[delivery details](task-32-donor-details.md). No dependency or schema change.

## CONFIRMED — Task #33 execution (2026-11-07)

The user instructed continuing to #33 on a branch based on #32. Delivery adds a
developer-only command for the planned deterministic 20-profile/30-payment synthetic
dataset, existing selected actor attribution, local target checks, atomic creation
audit and repeat/conflict protection. See [task-33-synthetic-data.md](task-33-synthetic-data.md).
No account, dependency, migration, workbook mapping, production access or general
seed-reset mechanism is introduced.

## CONFIRMED — Task #34 exact schema and retry policy (2026-11-07)

The user explicitly approved [the import foundation proposal](task-34-import-foundation-proposal.md).
One permanent `import_files` identity owns the unique SHA-256; processing attempts
and events are retained separately. Ordinary identical uploads are duplicates even
after renaming or source relabelling. Explicit versioned retries create a successor
to the latest failed attempt without deleting history. Reimport after undo follows
the same identity model but is not activated before #39's approved workflow.

Approval includes the batch/event/staging metadata migration, protected grants,
bounded streaming fingerprinting, authenticated reservation/failure/retry services
and synthetic tests. It does not approve parser dependencies, source payload fields,
financial deduplication rules, real processing or deployment.

## CONFIRMED — Milestone 1 approval (2026-10-25)

The user explicitly approved all decisions in section 9 of the Milestone 1
proposal and instructed implementation. This approval covers the proposed exact
dependencies, Jetty, plain EDN configuration with explicit overrides/protected
secret files, host JVM/Node plus Compose PostgreSQL, same-origin assets/API,
explicit migrations and separate database roles, infrastructure-only schema,
built-in tests with test.check/PostgreSQL/Node, and GitHub Actions without deployment.
The user separately approved `process@0.11.10` after the browser release build
identified React's process shim requirement. No domain implementation is authorized.

Exact dependency pins are in `deps.edn`, `package.json` and `package-lock.json`.
JDK Temurin 25.0.5+8, Node 24.20.0 and Clojure CLI 1.12.5.1664 are the reproducible
toolchain target. PostgreSQL 18.6 is pinned by multi-platform digest in Compose.
Rationale and workflow are in [development.md](development.md). The selected
versions resolved successfully; cross-platform compilation and foundation tests
provide compatibility evidence, not a guarantee for future feature dependencies.

Remaining proposals in this document and other architecture sections retain
their prior status. Production topology, domain schema, authentication mechanics,
workbook mappings and privacy/operational policy values remain unapproved.

## CONFIRMED — development helpers without Python

At the user's request, local secret initialization and smoke-response checks use
Node built-in APIs instead of Python. Node is already required by the approved
frontend toolchain; no additional npm dependency is introduced. Launch and test
instructions are included directly in the README.

## CONFIRMED — Babashka development automation

The user approved replacing Bash/Node developer helpers with Babashka. Pin
**1.12.218**, matching the installed and verified release. This supersedes the
Node helper choice above. `bb.edn` declares tasks; `dev/alma_spei/dev/tasks.clj`
uses built-in filesystem, cryptography, process, HTTP and JSON facilities.
No extra Clojure/npm dependencies are needed. CI verifies the pinned archive
checksum. Node remains the frontend build/test runtime.

Tasks cover initialization, database start/stop, migration, backend, frontend,
checks, integration and smoke verification. Local secret defaults are injected
into child processes while preserving explicit overrides. The old `scripts/`
helpers and leftover Python cache are removed; production infrastructure and
business scope are unchanged.

## CONFIRMED — REPLy and backend reload-on-save

The user approved a development entry point matching `clojure -M:repl`, with
REPLy, nREPL, cider middleware and automatic namespace reload. Exact development
pins are `reply/reply` 0.5.1, `nrepl/nrepl` 1.8.0, `cider/cider-nrepl` 0.63.1,
and `org.clojure/tools.namespace` 1.5.1. They are scoped to the `:repl` alias.

A development-only polling watcher refreshes backend/shared source namespaces
and rebuilds application components in the existing JVM. Syntax errors leave the
REPL/watcher available and the backend stopped until a successful retry. State
inside rebuilt components may reset; database contents are preserved. The nREPL
binds only to loopback and writes its ephemeral port to ignored `.nrepl-port`.
No API/schema, production deployment, authentication or domain scope changes.

## CONFIRMED — CI Java setup correction

The user requested fixing the Java setup failure. Both CI jobs now use
`actions/setup-java` v5 pinned to commit
`b6effb05e454b25005698d916606bdc6ffcbf961`. The exact Temurin version selector is
`25.0.5+8.0.LTS`, matching the provider's available version identifier; the earlier
abbreviated `25.0.5+8` selector did not resolve. This corrects the selection of the
same approved JDK release. The README and development prerequisite list use the
full identifier. GitHub-hosted Ubuntu runners provide the Node 24 action runtime;
no application dependency or schema changes are involved.

## CONFIRMED — Linux CI PostgreSQL initialization fix

The failed integration run reported migration-role password authentication errors.
A Linux ownership reproduction showed PostgreSQL could not read host-owned 0600
role secrets, while command substitutions inside psql arguments hid the read
failures and roles were created without passwords. The development/CI container
now copies secrets into a PostgreSQL-owned private tmpfs before dropping privileges.
Host permissions remain private. Role initialization explicitly checks reads and
empty values and enables psql ON_ERROR_STOP. The health check authenticates the
runtime account over TCP after initialization. No application/schema/dependency
changes are required; existing database volumes are not silently modified.


## CONFIRMED — Milestone 2A authentication approval (2026-10-25)

The user explicitly approved [the technical proposal](milestone-2-auth.md) and
instructed implementation. Approval includes `buddy/buddy-hashers` 2.0.167 with
Argon2id, the security schema/API, Polish account UI, bootstrap command and tests.

Confirmed workflows: assigned, unique, case-insensitive immutable usernames;
editable display names; equal staff CRM capabilities and separate account
administration with multiple administrators; server command for the first account;
one-time temporary passwords requiring first-use change; administrator resets;
30-minute idle / eight-hour absolute sessions without persistent login; current
password required for own changes; password changes/reset revoke other sessions;
deactivation revokes all sessions while retaining audit attribution; last active
administrator cannot be deactivated or demoted.

The user chose an eight-character minimum without spaces, with uppercase letter,
number and symbol. Approved implementation bounds passwords at 128 Unicode code
points and treats whitespace conservatively across JVM/JavaScript. No email,
self-registration, SSO or MFA was added. Only local development/test runtime is
configured. Remaining Milestone 2 donor/discovery decisions and all production
privacy/operational gates retain their prior status.

## CONFIRMED — task 35 dependency and implementation approval

The user explicitly approved the [task 35 proposal](task-35-bank-parser-proposal.md)
before implementation. It authorizes data.csv 1.1.1, poi-ooxml 6.0.0 and the bounded
synthetic bank CSV/XLSX staging/upload implementation. No schema migration was
needed. Production formats, currency, financial overlap/payment identity, negative
payment treatment, retention and operational containment remain OPEN. The delivered
startup recovery assumes a single application process, with no rolling multi-instance
deployment claim. No approval of real personal-data processing is implied.

## CONFIRMED — task 37 execution

The user instructed proceeding with the planned persisted review queue after #36.
The [delivery](task-37-review-queue.md) adds protected bank-batch/comparison reads,
manual donor search/preview and URL-based batch/page resumption. Server counts own
progress; browsing writes no decisions or canonical changes. Existing approved
source/profile fields are reused without inferring sender structure or matching
rules. No dependency or schema change. Attributed decision writes, multi-user write
conflicts, preview/approval and unresolved financial policy remain #38 and later
approval packages.

## CONFIRMED — task 38 schema and workflow approval

On 2026-11-15 the user explicitly approved the [concrete task 38 proposal](task-38-review-decisions-proposal.md)
with “apply”. The five-table additive migration, whole-batch optimistic concurrency,
active existing targets, reusable manually entered proposals, explicit currency and
financial evidence/disposition, and immutable version-bound previews are approved
for synthetic development. No new dependency. Invalid rows and negative amounts
block readiness; profile/financial identity remains separate from correspondence.
A preview leaves the batch in `review`, writes no canonical records and grants no
commit authority. Real overlap/evidence standards, refunds, privacy/retention and
production remain OPEN; task 39 requires its own commit/undo approval package.

## CONFIRMED — task 39 execution approval

On 2026-11-15 the user approved the [task 39 proposal](task-39-import-commit-undo-proposal.md)
with “apply”: catalogue-bound financial review and v2 previews, six additive execution/
compensation tables, atomic canonical commit with typed provenance, explicitly enabled
synthetic backup receipts, latest-ever-only undo and fresh-attempt reimport. No new
dependency. This supersedes the card's destructive undo wording: retain batches,
audit and original payments, append payment reversals, and archive only unchanged
import-created donors after dependency preflight. No walking backward to earlier
imports after undoing the latest. Real backup providers/policy, financial evidence
standards and production/privacy readiness remain OPEN. The test adapter creates
no real backup and cannot authorize real-data processing.

## CONFIRMED — task 40 UI and read API approval

The user approved [task 40](task-40-import-summary-proposal.md) with “apply” on
2026-11-15: explicit final synthetic confirmation, history/outcome/effect pages,
confirmed conflict-safe undo, fresh-file reimport, and transient exact-request
recovery after uncertain outcomes. Small protected capability/uploader-label reads
are approved; no schema or dependency change. The capability uses the same server
provider predicate as backup/commit. Current staff display labels do not replace
stable actor IDs. Real backup/provider, source and operational/privacy approvals
retain their OPEN status. No automatic mutation retry or production enablement.

## CONFIRMED — task 50 compatibility approval and current QA ownership

On 2026-11-15 the user approved [task 50](task-50-windows-file-permissions-proposal.md):
capability-based POSIX/verified ACL private files, safe repeat initialization, LF
shell attributes and regression tests. No new dependency, schema or financial rule.
Babashka ACL types are unavailable, so the approved helper-reuse implementation uses
a lean JVM init command with the existing Clojure version rather than duplicating
security policy or requiring a Windows shell tool. Native Windows validation remains
OPEN under [the checklist](windows-verification.md); macOS/mock evidence is limited.

A fresh board read found task 41 in Done with a closing note transferring external
QA to cards 47–49 in `AntoniLenart/alma-spei-tests`; existing application tests stay
with feature branches. The earlier plan/count of one remaining task 41 is superseded.
No duplicate #41 implementation or external-QA completion is authorized/inferred.
Task 50 is the next identified open application blocker, with no assigned co-authors.

## CONFIRMED — guided workspace first slice

The user explicitly approved the [UI redesign outline](ui-redesign.md): shell and
sidebar, task-focused home, clearer upload/analysis, and shared visual foundations.
No dependency, schema, API or domain-rule change is approved or needed. Later
review/detail/confirmation layout redesign remains outside this first slice.

## CONFIRMED — guided import review and realistic fictional data

The user approved the [second UI slice](guided-import-review.md) and requested a
separate branch: donor choice before payment checks, confirmed save-and-next,
actionable blockers, clearer summary/confirmation/history and plausible fictional
Polish seed names/addresses with positive happy-path samples. No schema, API,
dependency or financial-rule change. Existing seeds are never overwritten;
execution remains explicitly disabled by default.

## CONFIRMED — automatic reconciliation replaces manual-first import

The user explicitly corrected the workflow and requested a new branch implementing
automatic preparation with summary and ambiguity-only review. The
[implementation contract](automatic-reconciliation.md) uses exact full identity,
explicit file currency/type settings and conservative duplicate candidates. It
adds staged transactional analysis and identity-resolution APIs with no schema or
dependency change. Human decisions remain preserved; canonical application still
requires the immutable preview and explicit approval. Production sender conventions,
stable bank payment identity, refunds and operational/privacy approvals remain OPEN.

## CONFIRMED — currency selection (#93)

New bank import settings and payment decisions support PLN, EUR, USD, GBP and
CHF. Staff explicitly select the file currency. Historic recorded currency
codes remain readable; accepting a new code requires an approved list change.
Legacy uploads without a currency parameter remain supported for existing API
clients, but any supplied currency is validated before an import is reserved.
