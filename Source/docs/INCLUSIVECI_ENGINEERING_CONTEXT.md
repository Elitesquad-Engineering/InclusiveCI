# InclusiveCI Engineering Context

Status date: November 25, 2026. Team-facing engineering context for CMPE 272 Team Elitesquad (Praneeth Kalangi, Arti Nalawade, Navya Illa, Andrew Byi). This is not a professor submission and not a certification of implemented behavior.

## 0. How to read this document

### Sources and precedence

| Source | Date | Role in this document |
| --- | --- | --- |
| InclusiveCI Project Handoff, Revision 2 | November 22, 2026 | Latest consolidated project guidance |
| InclusiveCI Final Project Blueprint | September 15, 2026 | Historical target architecture, semester scope, acceptance scenarios |
| InclusiveCI v2 Technology and Architecture Decision (Guide 01) | September 14, 2026 | Historical stack, module, data model, and reliability rationale |
| Repository inspection | November 25, 2026 | Implementation status (section 9) |
| Explicit user instructions | November 25, 2026 | Delivery priority (section 11), free-only and coding-standard requirements |

Precedence follows the handoff (section 13 of that document), by domain:

- Grading obligations come from current professor and Canvas sources. None of those sources are present in this repository. The professor requirements quoted here are second-hand, reported by the handoff, and must be confirmed against the original files.
- Product and scope preferences come from the latest explicit user or team decision.
- Implementation status comes from inspected code and executed tests only.
- The handoff comes next. The two September documents come last. They call themselves "canonical" and "approved", but that does not override newer evidence.

When sources at the same level disagree, this document flags the conflict instead of choosing silently.

### Labels used

| Label | Meaning |
| --- | --- |
| **Professor (reported)** | Course requirement as reported by the handoff; original not inspected here |
| **User requirement** | Explicit instruction from the team or user |
| **Engineering decision (proposed)** | Team engineering choice from the design documents, not yet confirmed in code or by the whole team |
| **Implemented (repo-verified)** | Present in the repository at the recorded commit |
| **Historical test evidence** | Test result recorded by an earlier session; not re-executed for this document |
| **Unverified** | Claimed, planned, or assumed, with no repository or test evidence |

## 1. Problem and scope

### What InclusiveCI does

InclusiveCI is an accessibility regression quality gate for shared web components. For a pull request, it:

1. scans the exact base and head Git revisions of a controlled component harness under identical conditions,
2. detects selected axe-core findings and failures of explicitly authored Playwright keyboard scenarios,
3. classifies findings as New, Existing, or Resolved,
4. applies a policy,
5. publishes one GitHub Check with the decision and reasons, and
6. preserves the evidence for audit.

The team owns deterministic execution, evidence normalization, matching, policy, workflow, integration, persistence, and the review experience. The team does not build a browser or an accessibility rule engine.

### Why the comparison matters

Mature codebases carry existing accessibility debt. A plain scan of the current version mixes that old debt with what the current pull request introduced, so developers either fix unrelated issues or start ignoring the gate. Shared components make this worse: one defective release reaches every application that upgrades. Comparing base and head makes the pull request responsible only for what it introduced, while old debt stays visible.

### Target users (from the blueprint)

| User | Need |
| --- | --- |
| Component developer | Know what the current change broke |
| Design-system team | Stop a defect at the shared source before release |
| Application team | Receive safer library upgrades |
| Accessibility or governance lead | Consistent policy with scoped, expiring exceptions |
| Engineering director | Searchable decisions and audit history |
| End users (screen-reader, keyboard-only, low-vision, motor, temporary injury) | Fewer tested barriers escaping from shared components |

### Accessibility regression examples

Each example maps to a fixture in `Source/examples/component-harness/`:

| Regression | Who is affected | Detection | Harness fixture |
| --- | --- | --- | --- |
| Icon payment button loses `aria-label="Pay now"`; it looks and clicks the same | Screen-reader users hear only "button" | axe `button-name` | `/?fixture=button-name` |
| Email input loses its programmatic label | Screen-reader and voice-control users | axe `label` | `/?fixture=field-label` |
| Tooltip opens on hover but not on keyboard focus | Keyboard-only users | Authored Playwright scenario (axe does not detect this) | `/?fixture=tooltip-keyboard` |
| Dialog becomes non-modal, so focus escapes | Keyboard and screen-reader users | Authored Playwright scenario | `/?fixture=modal-focus` |
| Harmless wrapper `div` added around the button | Nobody; must not create a false New finding | Fingerprint stability | `/?fixture=wrapper` |
| Tested target removed | Coverage gap; must not count as "fixed" | Coverage check (incomplete, not Resolved) | `/?fixture=missing-target` |
| Existing unlabeled input (old debt) | Must stay visible as Existing, not block | Comparison | `/?legacy=1`, `/?fixture=button-name&legacy=1` |

### Limitations (must be stated in product language)

- A passing Check means no new blocking finding was detected in the selected, completed test states under the recorded configuration. It does not mean the component is accessible.
- It does not prove WCAG conformance or replace manual keyboard testing, assistive-technology testing, or inclusive user testing.
- Keyboard coverage exists only where the team wrote a scenario.
- Visual and layout regression (padding, alignment, screenshots) is out of scope.
- Related products exist (Deque Axe Watcher baselines, Chromatic, Storybook accessibility testing, Playwright snapshots). Do not claim unique invention, proven demand, lower cost, enterprise scale, or production readiness.
- A plain GitHub Action running axe is the baseline alternative and is enough for a small, clean repository.

## 2. Agreed architecture

The stack below is agreed across all three documents. Specific versions in the September documents (for example "Spring Boot 3") are proposals; the handoff says to select compatible stable versions and verify support instead of installing older releases.

| Technology | Purpose |
| --- | --- |
| Java 21, Spring Boot | Control-plane APIs, lifecycle, transactions, authorization, integration |
| Spring Modulith (plus ArchUnit where it adds coverage) | Enforce and test the four backend module boundaries |
| PostgreSQL, Flyway | Durable relational evidence and state; versioned schema migrations |
| React, TypeScript | Minimal review dashboard and the component harness under test |
| Playwright, axe-core, @axe-core/playwright | Browser execution, authored keyboard scenarios, automated rule checks |
| GitHub App, webhooks, Checks API | Repository event correlation and developer feedback |
| GitHub Actions | Ephemeral scan jobs and CI, within the free allowance |
| Keycloak, OIDC (Authorization Code + PKCE) | Local human identity; roles enforced by the backend |
| OpenAPI 3.1, JSON Schema | HTTP API and scanner evidence contracts |
| Docker Compose | Reproducible local dependencies and demo |

Architecture shape:

- One modular Spring Boot backend (modular monolith) with four modules sharing one process and one PostgreSQL database. Each module owns its tables.
- Browser scanning runs outside the backend, in GitHub Actions, because it is slow, resource-heavy, and executes repository code under a different trust boundary.
- The monorepo contains several separate applications and processes. "Modular monolith" describes only the backend.
- Not in scope without an explicit, justified scope decision: microservices, Kafka or RabbitMQ, Kubernetes, service mesh, Redis, CQRS, event sourcing, a database per module, vector databases, and AI or LLM APIs.

License notes from earlier verification (recheck before distribution): Playwright is Apache-2.0; axe-core and @axe-core/playwright are MPL-2.0. No paid Deque product is required. The team has not yet selected a project license.

## 3. Actual repository structure

Observed on November 25, 2026. Remote: `https://github.com/Elitesquad-Engineering/InclusiveCI.git`. Local branch `Praneeth_dev` at `af0acc9` ("code for component-harnness", November 24, 2026), matching `origin/Praneeth_dev`. `main` and `origin/main` are at `ea6fe34` (November 16, 2026).

The handoff described a root layout (`backend/`, `frontend/`, ...). The real repository places these under `Source/`. Keep the `Source/` layout; do not move folders.

```text
InclusiveCI/
  .github                      0-byte FILE, not a directory (see section 10)
  .gitignore                   Root ignore rules (Java and Node patterns)
  README.md                    One-line project description
  .kiro/specs/component-harness-file-fixes/   Existing bug-fix spec (not started)
  Source/
    backend/                   Empty. Java control plane (planned)
    contracts/                 Empty. OpenAPI, result schema, target manifest (planned)
    docs/                      This file
    frontend/                  Empty. React review dashboard (planned)
    scanner/                   Empty. Trusted Playwright/axe scanner (planned)
    examples/component-harness/  Application under test (implemented starter)
      .gitignore               Nested ignore rules (node_modules, dist, test-results, .env)
      README.md, index.html, package.json, package-lock.json
      playwright.config.ts, tsconfig.json
      src/main.tsx             Four components and fixture selection in one file
      src/styles.css, src/vite-env.d.ts
      tests/harness.spec.ts    11 fixture-verification tests
```

Observations that affect future work:

- Git does not track empty directories. `Source/backend`, `contracts`, `frontend`, `scanner`, and `docs` (before this file) exist only locally and are not in any commit. A fresh clone will not contain them.
- `.github` is an empty tracked file, so `.github/workflows/` cannot be created until the file is replaced by a directory. That change needs team agreement because a teammate created the file (commit `ea6fe34`, "Added Github file").
- `.DS_Store` files are tracked at the root, `Source/`, `Source/examples/`, and the harness folder. The root `.gitignore` does not ignore them.
- Workflow paths, Docker Compose paths, and documentation must use `Source/...` paths. GitHub requires workflows at the repository root in `.github/workflows/`, not under `Source/`.

## 4. Backend boundaries

Four Spring Modulith modules inside one backend under `Source/backend/`.

| Module | Owns | Must not |
| --- | --- | --- |
| GitHub Integration | Webhook HMAC verification, delivery inbox and deduplication, installations and installation tokens, Check publication adapter, GitHub API error and rate-limit handling | Evaluate findings or policy; read other modules' repositories |
| Scan Orchestration | Run registration, immutable revision inputs, side (BASE/HEAD) uploads, expected coverage, state machine, supersession, timeouts; coordinates the main workflow | Know axe rule semantics; call GitHub directly |
| Finding Evaluation | Normalization contract, versioned fingerprints, New/Existing/Resolved comparison, explainable evaluation against a policy snapshot | Own authentication, webhooks, or exception approval |
| Governance and Audit | Policy configuration, scoped exceptions, approvals, expiry, append-only audit records | Run browsers or parse raw webhook payloads |

Rules for all modules (engineering decision, proposed):

- Each module owns its tables and repositories. Other modules use its public application interfaces only, even though the database is shared.
- The module dependency graph must be acyclic and checked by Spring Modulith verification tests in CI.
- The critical scan workflow uses explicit orchestration by Scan Orchestration, not a chain of anonymous event handlers. Events are for secondary effects such as audit projection or notification.
- No unowned `common` package.

Conflicts between sources, with the handoff's proposed resolution (still to be confirmed in code):

| Topic | Guide 01 (Sep 14) | Blueprint (Sep 15) | Handoff proposal (Nov 22) |
| --- | --- | --- | --- |
| Policy ownership | Governance "decides merge policy" | Finding Evaluation produces "explainable policy decision" | Governance owns policy and exception configuration; Finding Evaluation applies an immutable snapshot; Scan Orchestration coordinates |
| Publication outbox | Governance owns the effect outbox | Not assigned | GitHub Integration owns its outbox and exposes an enqueue interface; Scan Orchestration commits decision, audit, and enqueue in one transaction |

## 5. End-to-end workflow

Engineering decision (proposed). Nothing in this section is implemented (see section 9).

1. **Pull request event.** GitHub Actions is the only initial scan trigger. A webhook to the backend registers and correlates the event but must not launch a second scan. (Guide 01 shows the webhook creating the run before Actions executes. The handoff's Actions-only trigger supersedes that as a proposal.)
2. **Exact revisions.** The workflow records repository ID, PR number, the immutable base SHA and the base selection strategy (open decision 10.1), head SHA, scanner revision or image digest, configuration hash, and attempt identity. Head SHA alone is not a sufficient key.
3. **Deterministic scanning.** The same trusted scanner checks out and builds each revision separately and scans the same expected target and state IDs. It uses the same pinned browser, viewport (1280x800 in the current harness), locale (`en-US`), fixtures, axe and Playwright versions, and test definitions on both sides. It records Node and npm versions, lockfile identity, tool versions, and the actual browser version. An unrecorded local browser override (for example `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH`) invalidates a canonical comparison. The candidate revision must not be able to change the tests, manifest, or policy that judge it.
4. **Result ingestion.** The scanner uploads one normalized result per side containing `schemaVersion`, `runId`, side, actual commit SHA, scanner version, configuration hash, expected targets and states, per-target execution status, normalized findings, and timestamps. Scan Orchestration validates authorization, run and SHA correlation, payload size, and schema. Results can arrive in either order. Webhook-versus-upload ordering must also be handled.
5. **Finding classification.** Starts only after both sides are complete and comparable. Rules:
   - Present on both completed sides: **Existing**.
   - Head only: **New**.
   - Base only, with completed head coverage of the same target and state: **Resolved** (relative to this comparison).
   - Failed or missing target, incompatible configuration, or missing evidence: **incomplete / error / review**. Never "fixed" or "passed".
   - Low-confidence match after structural change: **review** (the blueprint calls this "Uncertain"). Never silently confident.
   - A keyboard scenario that diagnoses the expected interaction failing is a finding. A crash, navigation failure, missing target, or timeout without diagnosis is an execution error.
6. **Policy evaluation.** Finding Evaluation applies an immutable policy snapshot. Initial proposal: selected New serious/critical axe findings and selected New keyboard failures block; Existing debt stays visible; unknown or null impact is preserved explicitly; execution errors cannot pass. Result: pass, fail, error, or review, with reasons.
7. **Evidence persistence.** The decision, audit record, and publication command commit in one PostgreSQL transaction. The scan state machine (from the blueprint) is `RECEIVED → QUEUED → RUNNING → ANALYZING → POLICY_EVALUATED → PASSED | FAILED | ERROR | CANCELLED`. Illegal or stale transitions are rejected with optimistic concurrency. A stale run must not overwrite the decision for a newer head SHA.
8. **GitHub Check publication.** An outbox worker creates or updates one Check Run, persists the Check Run ID, and updates the same Check on retry.

## 6. Security and reliability

Engineering decisions (proposed), not yet implemented.

### Webhook signature validation

- Verify `X-Hub-Signature-256` (HMAC-SHA256) over the exact raw request bytes before parsing JSON or persisting anything. Compare in constant time.
- Reject invalid or missing signatures without side effects. Do not log signatures, secrets, or full payloads.

### Duplicate-event safety

- The webhook inbox stores the unique GitHub delivery ID (unique constraint), commits, then acknowledges quickly (pilot target in Guide 01: 99% under 500 ms while PostgreSQL is healthy). Processing happens afterward.
- A repeated delivery returns the earlier acknowledgement and starts no second logical run. Acceptance gate: five copies of one delivery produce one logical outcome.
- Keep retry attempts (a new attempt identity) distinct from duplicate deliveries (the same delivery ID).

### Idempotent ingestion

- One accepted result per run and side. Proposed unique key components: repository, base SHA, head SHA, configuration hash, scanner version, and side. (Guide 01 keys the scan run on repository, head SHA, configuration hash, and scanner version; the blueprint adds base SHA and side for uploads. Reconcile both in the schema.)
- An identical repeat upload is accepted idempotently, for example by comparing payload hashes. A conflicting upload for an already accepted side is rejected.
- An empty finding list from a completed scan is different from a failed scan.

### Transactional outbox

- Decision, audit entry, and `PUBLISH_GITHUB_CHECK` command commit atomically. This closes the database-to-GitHub dual-write gap.
- The goal is at-least-once delivery with idempotent processing. Do not claim exactly-once.

### Safe retries

- Short timeouts. Classify transient errors (429, 5xx, network) separately from permanent ones (401, 403, 404, validation).
- Honor `Retry-After` and rate-limit headers. Use capped exponential backoff with jitter and a bounded number of attempts, then mark the item exhausted (`DEAD`) with a redacted error code.
- After an ambiguous create response (timeout after send), reconcile first: look up the existing Check Run before creating another. `external_id` is for correlation; GitHub does not enforce its uniqueness.

### Recovery

- Inbox and outbox rows stay claimable after a crash. Leases expire so another worker can resume without duplicating an effect.
- Exhausted items remain visible and support an audited, controlled redrive.
- Acceptance gate: a restart, a simulated 429/503, and an ambiguous creation each still produce exactly one eventual visible Check.

### Trust boundaries

- No credentials in Git, logs, or browser build jobs. Use environment variables or GitHub Secrets.
- Credentialed ingestion and publication run separately from jobs that execute candidate code. Never run candidate code under `pull_request_target` with privileged credentials. Separate jobs alone do not prove artifact authenticity, so validate provenance and never treat uploaded artifacts as commands.
- Initial scope is controlled team repositories, not untrusted public forks.
- GitHub App permissions follow least privilege. GitHub App credentials, the scanner upload credential, and Keycloak human identities are separate identities.
- A private repository is not a sandbox or a secrets boundary.

## 7. Engineering standards

**User requirement.** The user explicitly requires best coding practices and maintainable code.

- **Inspect before editing.** Read existing files and team changes first. Do not replace or reformat team work blindly. Preserve contributor attribution in Git history.
- **Modular code.** Focused components and modules, explicit contracts at boundaries, no cross-module internals.
- **Strict types.** TypeScript `strict: true` (already set in the harness). Explicit Java types and validated DTOs.
- **Dependencies.** Compatible, stable, exactly pinned versions with committed lockfiles (`package-lock.json` for npm; a Maven or Gradle wrapper with locked versions for Java). Verify compatibility and support before upgrading.
- **Tooling.** Consistent lint, format, and build tooling. Prefer root-level ignore rules where suitable. A nested `.gitignore` is valid; consolidating it is a consistency choice, not a correctness fix.
- **Tests at every stage, including failure cases.** Report exactly what ran, passed, failed, or was blocked. A successful build does not prove browser behavior. The harness's Playwright `webServer` starts the Vite dev server, so a separate smoke test of the production build is needed before release.
- **Fixture tests are not the detector.** The 11 harness tests check that each fixture behaves as documented, including deliberate defects (for example, asserting the broken tooltip does not open on focus). The production scanner must require accessible behavior and emit a finding when it fails.
- **Secure configuration.** Secrets only in environment variables or GitHub Secrets, with `.env.example` templates. Validate input at trust boundaries and use parameterized queries.
- **Preserve stable identifiers.** Keep the fixture URLs, `data-component-id` values (`payment-button`, `email-field`, `help-tooltip`, `confirmation-modal`, `legacy-debt`), `data-testid` values (`payment-button`, `payment-status`, `email-input`, `tooltip-trigger`, `modal-trigger`, `outside-dialog`, `legacy-input`), and the `html[data-harness-ready="true"]` readiness signal unchanged. Scanners and fingerprints depend on them.
- **Honest evidence.** Never invent commits, test results, screenshots, deployments, or contribution ownership.
- **AI disclosure.** Professor (reported): students must explain submitted work and disclose AI use, including prompts and model. Engineering decision (proposed): keep `Source/docs/ai-use.md` going forward with date, tool and model, prompts or prompt references, affected work, and human review. Record unknown history as unknown.

## 8. Free-only constraint

**User requirement (hard constraint).**

- No new paid subscriptions, paid APIs, paid upgrades, paid hosting, or purchased domains.
- No billing-enabled fallbacks: do not configure any service that can start charging when a free limit is exceeded.
- Use open-source local execution: PostgreSQL, Keycloak, backend, and frontend under Docker Compose, using a free container runtime that each member's OS and license allow.
- Check free terms before depending on an external service. That includes GitHub Actions minutes and artifact retention on the organization's plan, and any HTTPS tunnel for webhook callbacks.
- A private repository on a Free organization plan may not enforce branch protection or required checks. If so, document manual review rather than buying an upgrade, and do not claim merge prevention.
- Local hosting is a prototype, not an always-on service. Keep a local demo and present it separately from verified live GitHub integration.

## 9. Verified implementation checkpoint

Checkpoint date: November 25, 2026. Branch `Praneeth_dev`, commit `af0acc9`. Inspected read-only by the assistant (Kiro). No tests were re-executed for this document. This checkpoint supersedes the implementation-status claims in the November 22 handoff.

### Implemented (repo-verified)

| Item | Evidence |
| --- | --- |
| Component harness application | Committed in `af0acc9` under `Source/examples/component-harness/` |
| Four components and fixture selection | `src/main.tsx`: `PaymentButton`, `EmailField`, `HelpTooltip`, `ConfirmationModal`, URL-based fixture selection, readiness attribute |
| Fixtures | `baseline`, `button-name`, `field-label`, `tooltip-keyboard`, `modal-focus`, `wrapper`, `missing-target`, plus `legacy=1`. Unknown values fall back to `baseline` |
| Fixture-verification tests | 11 tests in `tests/harness.spec.ts` using Playwright and `@axe-core/playwright` |
| Pinned dependencies | `package.json` pins exact versions: react/react-dom 19.3.1, @playwright/test 1.65.1, @axe-core/playwright 4.14.0, typescript 7.0.2, vite 8.3.8, @types/* |
| Lockfile | `package-lock.json` is tracked in `af0acc9` |
| Playwright configuration | Chromium, 1280x800, `en-US`, dev server on 127.0.0.1:4173 with `--strictPort`, no server reuse, zero retries |

### Historical test evidence (not re-run)

| Evidence | Source | Result |
| --- | --- | --- |
| Earlier session (before Nov 22): dependencies installed, `tsc` and production build passed; browser launch blocked, so all 11 browser tests were blocked | Handoff section 7; harness README "Starter verification status" | Browser behavior not verified at that time |
| November 24 investigation: `tsc --noEmit` and `npm run build` succeeded; Playwright ran in Chromium, 10 of 11 passed, 1 failed | `.kiro/specs/component-harness-file-fixes/bugfix.md` | Failing: "modal contains keyboard focus and restores it after Escape". After Shift+Tab from Cancel, Confirm was not focused |
| Local Playwright output dated Nov 24, 15:25 | `test-results/.last-run.json` (status `failed`, 1 failed test) and `error-context.md` (git-ignored, not committed) | Consistent with the line above |
| Local `dist/` dated Nov 24, 15:25 | Git-ignored build output | Consistent with a successful build at that time |

The harness README still states that browser execution was blocked and that all tests are expected to pass. Both statements are stale or contradicted by the November 24 evidence.

### Known harness defects and drift (recorded, not being fixed here)

The existing bug-fix spec covers these. All of its tasks are unchecked. This document does not start them.

- Modal focus test failure (above).
- README startup path says `cd examples/component-harness`. The real path is `Source/examples/component-harness`.
- README says Node.js 24 LTS; `package.json` `engines` says `>=22.12.0`.
- README verification status is stale.
- The spec lists `package-lock.json` as missing. The lockfile is now tracked in `af0acc9`, so that item appears resolved by newer repository evidence. Confirm that `npm ci` succeeds from a clean clone.
- Pending cleanup from the handoff, not done: split `src/main.tsx` into focused component files, isolate fixture selection, decide on root versus nested `.gitignore`, align shared tooling, and stop tracking `.DS_Store`.

### Proposed, not implemented (no repository evidence)

Trusted scanner (`Source/scanner/`), evidence schema and target manifest (`Source/contracts/`), Java backend and all four modules (`Source/backend/`), fingerprinting and comparison, base/head checkout and build orchestration, PostgreSQL and Flyway, REST APIs and OpenAPI, GitHub App, webhook inbox, Checks publication, outbox, Actions workflows, CI, React dashboard (`Source/frontend/`), Keycloak and roles, exception flow, Docker Compose, `ai-use.md`, release, and end-to-end demo.

### Unverified

- Whether `npm ci`, `npm run build`, and `npm test` pass on a clean clone on each member's machine today.
- Whether other team members have unpushed work or branches beyond `main` and `Praneeth_dev`.
- GitHub organization settings, plan, Actions allowance, branch protection, and App installation.
- Production-build browser behavior.

## 10. Open decisions

None of these are decided. Each needs an explicit, recorded team decision before the code that depends on it.

1. **Comparison-base strategy.** Options: target-branch tip at PR time, merge-base of base and head, or an accepted stored baseline. They produce different "New" sets. Record the strategy and the immutable base SHA with every run. Decide when a base change invalidates or retriggers a comparison. A base commit is not accessibility-approved just because it was merged.
2. **Trusted scanner provenance.** How to pin the scanner and manifest revision or image digest independently of both application revisions. This matters when one monorepo PR changes `Source/scanner/` or `Source/contracts/` as well as the harness. Also decide the reviewed workflow for updating the measurement toolchain and how the backend verifies that an upload came from the trusted scanner (scoped upload credential now; GitHub OIDC token exchange later).
3. **Fingerprint stability.** Proposed identity: fingerprint schema version + component or story ID + state ID + rule ID or authored-test ID + stable target ID (from `data-testid` or element ID). Never a CSS path alone, and never the accessible name alone, because losing the name is itself the regression. Undecided: how to keep multiple occurrences distinct, how to mark ambiguous matches for review, and whether a worsened impact on an Existing finding blocks.
4. **Incomplete evidence.** Exact treatment of a missing side, failed target, missing or removed target, incompatible configuration, and timeouts. Undecided: which produce `error` and which produce `review`, and what the GitHub Check shows. The agreed rule is that incomplete evidence never yields success.
5. **GitHub Check semantics.** Map domain results to Check conclusions explicitly. GitHub Check Run conclusions include `success`, `failure`, `neutral`, `cancelled`, `skipped`, `timed_out`, and `action_required` (external fact; verify against current GitHub docs). Proposed: pass → `success`; fail → `failure`; error and incomplete → a non-success conclusion. `neutral` and `skipped` may not block merging. Also decide the Check name, summary and annotation content, and behavior when a newer head SHA supersedes a run. Merge blocking depends on repository rules that the free plan may not enforce.
6. **Remaining implementation scope.** The blueprint lists Keycloak roles, an expiring exception, and a dashboard as semester scope. The handoff says any scope change must be recorded and checked against professor requirements, not silently dropped. Decide, from the professor's current requirements, what is in, cut, or stretch for November 30.
7. **Repository hygiene.** Whether to replace the 0-byte `.github` file with a `.github/workflows/` directory, how to make the empty `Source/` folders survive a clone (README or `.gitkeep` files), whether to keep the nested harness `.gitignore`, and whether to untrack `.DS_Store`. Each touches a teammate's commit, so the team should agree first.
8. **Other unresolved conflicts between sources.** Policy and outbox ownership (section 4). Scan-time target: 5 minutes (blueprint) versus 10 minutes (Guide 01). Classification vocabulary: Existing versus "unchanged", and the "Removed target" and "Uncertain" categories. Node version: 24 LTS versus `>=22.12.0`.
9. **Free-tier facts to verify.** Organization plan, Actions minutes and artifact retention for private repositories, and a free HTTPS tunnel for webhook delivery to a local backend, or a documented local-only fallback.

## 11. Delivery priorities

**User requirement (November 25, 2026):** complete the scan-to-GitHub-Check flow first.

Professor (reported via the handoff's reading of the syllabus, pages 3 and 8): Word report 3%, PowerPoint 3%, live demo 12%, GitHub features/code submission 15%; "No extra credit"; Section 49 presentations on December 2, 2026. Confirm against the current syllabus and Canvas. Team targets (engineering decision): implementation complete November 30, rehearsal December 1. As of November 25, five calendar days remain before November 30.

Order of work. Stop adding breadth before the path below works end to end.

1. **Minimal shared contracts** in `Source/contracts/`: versioned result schema with side, SHA, scanner and config identity, expected targets and states, execution status, and findings. Plus the target manifest for the existing harness IDs.
2. **One-revision trusted scanner** in `Source/scanner/` that emits the contract and treats unreachable targets as errors.
3. **Pure Java comparison and policy**: fingerprint, New/Existing/Resolved, incomplete handling, unit tests for the seeded cases.
4. **Backend core**: run registration, idempotent per-side ingestion (identical repeat accepted, conflict rejected), evaluation when both sides are complete, PostgreSQL and Flyway, and decision plus audit plus outbox command in one transaction.
5. **GitHub Check publication** via GitHub App with durable outbox recovery: persisted Check Run ID, update instead of duplicate, bounded retry on 429/5xx, reconciliation after ambiguous creation, exhausted state.
6. **Minimum duplicate safety**: HMAC-verified webhook inbox with delivery-ID deduplication.
7. **Actions workflow** that scans exact base and head revisions and uploads both results.
8. **Demonstration evidence**: a real PR introduces a defect and fails; the fix passes; old debt stays Existing; a wrapper causes no false New; missing evidence is an error; duplicates and temporary publication failures recover to one Check.

Only after that path works: dashboard, Keycloak roles, exceptions, broader Compose packaging, and determinism measurements (blueprint targets: 20 repeat comparisons without drift and three clean rehearsals). Report actual measurements only. If time runs short, cut UI breadth before the comparator or the GitHub path, and record the cut against professor requirements.
