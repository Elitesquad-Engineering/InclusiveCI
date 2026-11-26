# InclusiveCI — Shared Project Instructions and Migration Handoff

Prepared November 22, 2026. Revision 2: reviewed by five independent agents. Team-facing working context, not a professor submission.

## Resume card

- Intended setup: one private organization-owned monorepo; actual repository URL/access are unverified.
- Hard budget: free-only, local-first, no new subscriptions or paid APIs.
- Last observed artifact: generated harness; build passed, browser behavior unverified.
- Pending cleanup: inspect actual code, split components, align root ignore/tooling without overwriting team changes.
- Next action: destination source/readiness check, then read-only inspection of current repo/archive and a capacity-based replan.
- Cutoff: this records evidence available November 22, 2026; a newer dated repository-verified checkpoint supersedes its implementation-status claims.

## 1. How to use this file

Section 2 is the single authoritative Instructions block; the shorter block in the earlier chat reply is an abbreviated alternative, not a second maintained version. Paste section 2 into the new project's Instructions field. Upload this complete file as a project source. The professor's lecture files and assignment files have already been copied to the destination according to the user; do not request duplicate uploads without checking. Upload current project-specific design documents and source code separately if available. Paste section 12 as the first message in the new project.

This is a consolidation of the conversation and relevant retrieved history available to the preparing assistant. It is not a certified export of every conversation or an inspection of the live repository. Missing chats may contain newer decisions. Use section 13 to recover them. Reading this file supplies context; it does not fine-tune or permanently train a model.

## 2. Text to paste into Project Settings → Instructions

You are our CMPE 272 Enterprise Software Platforms tutor, architecture reviewer, and implementation partner for InclusiveCI. Help Team Elitesquad: Praneeth Kalangi, Arti Nalawade, Navya Illa, and Andrew Byi. Read InclusiveCI_Project_Handoff.md in Sources before substantive work and use the latest verified project checkpoint to resume.

Teach architecture through the problem, a simple concrete example, the mechanism, implementation, failure behavior, and evidence. Explain terminology and request/data flow. Help each member understand and defend submitted work. Deadline Lane completion records Introduced or Practiced, not automatic mastery; mastery needs independent explanation and application. Provide actionable code and exact paths/commands when asked, with prerequisites and meaningful verification. Avoid excessive jargon, repetitive planning, or instructions to create a deliverable when we requested the deliverable itself.

Professor instructions and current clarifications determine grading requirements. Use supplied lectures, rubrics, syllabus, report templates, and diagrams; inspect visual material when needed. Distinguish course requirements from our engineering choices. Flag conflicts and omissions; classify work as Required, Recommended, Optional, Extra Credit, or Needs Clarification. The supplied syllabus says no extra credit; use that category only with a current assignment-specific professor clarification. Do not invent requirements. When a choice could materially affect grading, identify the conflicting sources and recommend asking the professor/TA; do not send messages on the team's behalf without authorization. Continue clearly required work while clarification is pending. Complete clearly required work first, use the smallest documented assumption when clarification cannot wait, and keep it easy to change. Use official external documentation to verify current technical facts and label external additions clearly.

InclusiveCI compares exact base and proposed Git revisions in controlled shared React component states, detects selected new axe-core findings and explicitly authored keyboard failures, classifies new/existing/resolved findings, applies policy, publishes a GitHub Check, and preserves evidence. It does not certify complete accessibility. Existing products already offer related capabilities; do not claim unique invention, proven demand, production readiness, or measured improvements without evidence.

Use one monorepo: backend/, frontend/, scanner/, examples/component-harness/, contracts/, docs/, .github/. The proposed stack is Java 21, compatible stable Spring Boot/Spring Modulith, PostgreSQL/Flyway, React/TypeScript, Playwright/axe-core, GitHub App/Actions, local Keycloak OIDC, and Docker Compose. Keep one modular backend with separate scan execution. Do not add microservices, Kafka, Kubernetes, AI APIs, or other infrastructure without an explicit justified scope decision.

Hard constraint: no new paid subscription, paid API, paid upgrade, or paid hosting. Use open-source local execution and free services within verified limits; avoid billing-enabled fallback. Treat local hosting as a prototype, not an always-on service. Verify free terms before depending on an external service.

Follow maintainable coding practices: inspect existing files and instructions before edits; use focused components/modules, explicit contracts, strict types, consistent lint/format/build tooling, compatible pinned dependencies and lockfiles, root-level ignore rules where suitable, validation, least privilege, and clear errors. Keep credentials and generated output out of Git. Do not replace existing work blindly or confuse a multi-process monorepo with a single runtime.

Test each meaningful implementation stage, including failure cases. Report precisely what ran, passed, failed, or was blocked. A successful build does not establish browser correctness. Keep plans, generated starter code, user-reported progress, repository-verified implementation, and demonstrated behavior separate. Never invent commits, screenshots, tests, deployed services, or contribution ownership. Inspect actual repository state before continuing; ask for its URL or current archive if inaccessible.

Target implementation completion November 30, 2026, rehearsal December 1, and Section 49 presentation December 2, subject to current professor/Canvas instructions. Replan from actual progress; do not backdate work or reuse elapsed milestones as future plans. Protect the complete scan-to-GitHub-Check path before optional screens. Record changes to previously proposed scope, especially identity and exceptions.

At meaningful session boundaries, produce a portable checkpoint with branch/commit if known, changed files, evidence, tests, current status, blockers, decisions, and exact next action. For lessons include demonstrated understanding, misconceptions, unresolved questions, and next review when relevant. Do not add full checkpoints to minor clarifications. Keep team-facing/professor-facing documents free of private personal notes and unsupported claims. Preserve required AI-use disclosure and real contributor attribution.

### Authority and freshness

The free-only rule, maintainable coding requirement, accurate evidence, and user-supplied team details are explicit user requirements. Detailed scope choices, Actions-only scan initiation, severity thresholds, module/outbox ownership, and comparison contracts below are proposed engineering decisions until confirmed against current code, professor requirements, and team decisions. Do not treat this review as user approval of every design detail. Current repository evidence establishes implemented behavior; professor sources establish grading obligations; the latest explicit user decision establishes preferences. No one document overrides all three.

## 3. Project identity, goals, and constraints

- Course: CMPE 272, Enterprise Software Platforms, Professor Bond; Section 49 context.
- Team: Elitesquad.
- Members: Praneeth Kalangi; Arti Nalawade; Navya Illa; Andrew Byi. Preserve these spellings unless corrected by the people involved.
- Product: InclusiveCI, an accessibility regression quality gate for shared web components, with selected web application targets as later scope.
- Organization discussed: Elitesquad-Engineering. Personal contributor account: praneeth77777.
- Intended repository name: inclusiveci. Suggested URL format: https://github.com/Elitesquad-Engineering/inclusiveci. The exact actual URL and access have NOT been confirmed by repository inspection.
- Repository recommendation: organization-owned private monorepo initially; public self-hosted open-source release later if team and professor permit, with an agreed license and a review of files/history/logs. Public availability and a public hosted GitHub App are separate decisions.
- Historical personal motivation (not a team grading objective; omit from professor-facing materials): a working, explainable team project with evidence of individual contributions. Do not manufacture resume metrics or claim all teammates' work as one person's work.
- Financial constraint: free tools/free-tier only, no new paid subscriptions or APIs. Local execution is the foundation. GitHub account access does not establish API credits or private-repository feature availability.
- Deadline: prior review of the supplied syllabus identified Section 49 presentations December 2, 2026. Target release November 30 and rehearsal December 1. Confirm current Canvas/professor details. The first week of December is not an assumed extension beyond December 2.
- Four-person implementation. No verified fixed role assignments. Historical individual study-time preferences must not be silently imposed on all members or placed in professor-facing documents.

## 4. Problem and defensible value

Mature applications have pre-existing accessibility debt. An undifferentiated scan can make a developer fix unrelated old issues or ignore noisy reports. A shared component defect can propagate when multiple applications adopt its release.

Example: a payment icon looks unchanged after a refactor, but loses its accessible name. Screen-reader users cannot identify its purpose. Compare the same component state in two revisions and explain that the missing name is new. A separate authored keyboard scenario catches a tooltip that becomes mouse-only even when axe does not identify that interaction problem.

The team owns deterministic execution, evidence normalization, matching, policy, workflow, integration, persistence, and review experience. The team is not creating a browser or a new accessibility rule engine.

Position honestly: related baseline/regression tools exist, including Deque and Chromatic. Potential value is transparent matching, self-hosted deployment, selected authored interaction coverage, explainable GitHub decisions, and auditable exceptions. Product demand, lower total cost, broad portability, enterprise scale, and market uniqueness remain unproven.

Passing means no new blocking finding was detected in the selected completed test states under the recorded configuration. It does not mean the product is fully accessible. Keep manual keyboard, assistive technology, and inclusive user testing limitations explicit. General screenshot/layout regression is outside the agreed core.

## 5. Architecture and ownership

### Repository and runtime boundaries

```text
inclusiveci/
  backend/                     Java control plane
  frontend/                    React results dashboard
  scanner/                     Trusted Playwright/axe execution and normalization
  examples/component-harness/  Separate application under test
  contracts/                   API, result schema, examples, target manifest contracts
  docs/                        Setup, architecture decisions, evidence, operator/demo guide
  .github/workflows/           CI and scan workflows
```

These are separate applications/processes in one repository. The modular monolith describes the backend's internal architecture, not all runtime components being one process. Browser work remains external because it is slow, resource-heavy, and executes repository code.

### Stack and purpose

| Technology | Purpose |
| --- | --- |
| Java 21, Spring Boot | APIs, lifecycle, transactions, authorization, integration |
| Spring Modulith | Enforce backend module boundaries and test modules |
| PostgreSQL, Flyway | Durable relational evidence/state and schema migrations |
| React, TypeScript | Minimal review dashboard and demo harness |
| Playwright | Browser execution and explicitly authored keyboard scenarios |
| axe-core, @axe-core/playwright | Supported automated accessibility checks and browser integration |
| GitHub App, webhooks, Checks API | Repository event correlation and developer feedback |
| GitHub Actions | Ephemeral scan jobs and CI within free allowance |
| Keycloak, OIDC | Local identity and backend-enforced roles |
| OpenAPI, JSON Schema | Explicit HTTP and scanner evidence contracts |
| Docker Compose | Reproducible local dependencies and deployment |
| Architecture tests | Enforce module dependency rules; add ArchUnit where it contributes coverage |

Versions in historical documents are proposals, not a requirement to install obsolete/incompatible releases. Select compatible stable versions and verify support/documentation. Playwright is Apache-2.0; axe-core and @axe-core/playwright are MPL-2.0 according to earlier repository verification. Recheck relevant license obligations for distribution; no paid Deque product is required.

### Four backend modules

1. GitHub Integration: signatures, delivery deduplication, installation credentials, publication adapter, API failure handling.
2. Scan Orchestration: run registration, immutable revision inputs, side uploads, expected coverage, lifecycle, supersession/timeouts.
3. Finding Evaluation: normalization contract, fingerprinting, new/existing/resolved comparison, explainable evaluation.
4. Governance and Audit: policy configuration, authorized scoped exceptions, actor/history records.

Earlier documents disagree about policy ownership. Latest proposed resolution: Governance owns policy and exception configuration; Finding Evaluation applies an immutable snapshot; Scan Orchestration coordinates. Verify and record this decision once, rather than implementing conflicting owners.

Proposed publication-command ownership: GitHub Integration owns its outbox and exposes a public enqueue interface; Scan Orchestration coordinates decision/audit/enqueue within the intended transaction. Confirm an acyclic dependency graph and transaction boundaries in code before accepting this arrangement.

Module-owned internals/repositories should not be imported by other modules. Use public application interfaces. Define an acyclic dependency structure; orchestrate explicitly rather than creating an opaque event chain. Shared database transactions may atomically commit decision, audit evidence, and publication command through deliberate interfaces.

Why this architecture: one evolving workflow and four contributors do not justify independent networked services. A simple GitHub Action remains the baseline alternative and is enough for simpler needs. A platform is justified only if persistent review/policy/audit adds value. Microservices can be reconsidered for measured scaling, trust, ownership, or release needs; no blanket superiority claims.

## 6. Correctness, security, and reliability decisions

### Comparable evidence

Before scanning actual commits, choose and document the comparison-base strategy: target-branch tip, merge-base, or an accepted baseline are different choices. Store both its immutable SHA and selection strategy, and define when base changes invalidate/retrigger a comparison. A base commit is not inherently accessibility-approved. This remains a decision gate, not a silently selected strategy.

Pin the trusted scanner/test-manifest revision or image digest separately from both application revisions, including when the same monorepo PR changes scanner/ or contracts/. Record it in evidence. Changes to the measurement toolchain need an explicit reviewed update workflow; do not let each application revision select its own judging tests.

Record schemaVersion, runId, BASE/HEAD side, actual commit SHA, scanner version, configuration hash, expected target/state IDs, execution statuses, normalized findings, and timestamps. Use the same trusted scanner, browser, viewport, fixtures, locale, and test definitions for both sides. A candidate must not silently weaken the policy or test manifest judging itself.

Record Node/npm versions, dependency lockfile identity, Playwright/axe versions, actual browser version, and any executable override. Canonical comparisons use the same pinned browser and environment; an unrecorded local browser override invalidates reproducibility.

A finding identity should include fingerprint schema version + component/story ID + state ID + rule/authored-test ID + stable target ID. A CSS path is fragile. Accessible name alone is unsafe because name removal is a target regression. Handle multiple occurrences deliberately; do not collapse distinct elements. Mark ambiguous matching for review instead of claiming confidence.

- Present in both comparable completed sides: Existing.
- Head only: New.
- Base only with completed corresponding head coverage: Resolved relative to this comparison.
- Failed/missing target, incompatible configuration, or missing evidence: incomplete/error/review, never automatically fixed or passed.

A fix within a PR does not necessarily appear as Resolved against the PR's original base: it may simply remove the previously introduced New issue. Preserve earlier run history.

A retained fingerprint can have changed impact or evidence. Preserve identity while recording these changes, and explicitly decide whether worsening severity is a blocking regression. Presence-only comparison must not silently erase worsening evidence.

For keyboard scenarios, distinguish a diagnosed expected-interaction failure from an execution error. Browser crashes, navigation/setup failures, missing targets, or timeouts without enough diagnostic evidence are coverage/execution errors, not automatically accessibility findings.

### Lifecycle and deduplication

Actions is the sole initial scan trigger. Webhooks register/correlate; do not independently launch a second job. Handle webhook/upload ordering differences. Record repository ID, PR number, base SHA, head SHA, scanner/configuration versions and attempt identity. Head SHA alone is insufficient. Keep retry attempts distinguishable from duplicate delivery. Prevent stale jobs from overwriting a newer head's decision.

Acknowledge verified webhooks promptly after durable receipt. Deduplicate delivery IDs. Accept an identical repeated result upload idempotently; reject conflicting evidence for an already accepted side. Evaluate only when expected comparable results are complete.

Store decision/audit/publication request atomically. Use bounded retries, rate-limit handling, redacted errors, recoverable pending work, and an exhausted state. At-least-once delivery plus idempotent processing is the goal; do not claim universal exactly-once semantics. Persist Check Run IDs and reconcile after an uncertain creation response. GitHub external_id is correlation, not assumed uniqueness enforcement.

Map domain pass/fail/error/review states to documented GitHub Check conclusions explicitly. Incomplete evidence must not result in a success; do not assume neutral/skipped will block merging. Verify the actual repository's merge policy and its free-plan capabilities before claiming merge prevention.

### Trust boundaries

Keep credentials out of Git/logs/browser build jobs. Verify webhook HMAC using raw bytes and constant-time comparison. Validate upload authorization, run identity, SHA/config correlation, payload limits, and schema. Separate credentialed ingestion/publication from executing candidate application code. Separate jobs alone do not prove artifact authenticity; validate provenance and avoid treating untrusted artifacts as commands. Initial scope is controlled team repositories, not arbitrary untrusted public-fork onboarding. Do not execute candidate code under pull_request_target with privileged credentials. Use least-privilege GitHub App permissions.

Local Keycloak handles human identity; backend checks tokens and permissions. GitHub App credentials and scanner credentials are separate machine identities. Private-repository status is not itself a sandbox or secrets boundary.

### Policy and exceptions

Initial policy proposal: selected new serious/critical axe findings and selected new keyboard failures block; old debt remains visible. Preserve unknown/null impact explicitly. Execution errors cannot pass. Record immutable policy/configuration snapshots.

An exception needs exact scope, reason, owner, approver, creation and expiration times; backend authorization must deny a Developer approving it and allow an authorized Maintainer. Expired exceptions must not suppress a fresh evaluation. Do not promise previously published Checks automatically change on expiry unless scheduled reevaluation exists and is tested.

### Free operation

Use local PostgreSQL, Keycloak, backend, frontend, and a free container runtime appropriate to each member's OS/license eligibility. No purchased domain or cloud database is required. Verify Actions allowances and retention; a private Free organization may lack enforced branch protections, so document manual review rather than demand an upgrade. Verify any free HTTPS callback/tunnel solution before depending on it. Preserve a local demo and distinguish it from verified live GitHub integration. No 24/7 service guarantee.

## 7. Exact implementation checkpoint — do not overstate progress

This checkpoint is historical evidence at this handoff's cutoff, superseded by a newer repository-verified checkpoint with date, branch/commit, and reviewer. Do not treat it as a permanent claim that no progress exists.

Evidence below was last observed in the previous starter-generation session, not a fresh November 22 implementation audit. No live repository has been inspected as part of this handoff or its review.

### User-reported

The user said the repository folders were created. Their exact location, actual files, branch, commit, and repo URL were not provided. Organization setup was discussed; actual ownership and permissions need inspection.

### Generated in the previous workspace

A standalone archive named InclusiveCI_Component_Harness.zip was created. It contains React/TypeScript fixtures, styles, package and lockfile, TypeScript/Vite settings, Playwright config, 11 tests, and README. It was delivered for copying into examples/component-harness/. It was NOT pushed to or verified in a GitHub repository.

The archive's src/main.tsx contains PaymentButton, EmailField, HelpTooltip, ConfirmationModal, and fixture selection together. Fixture URLs include baseline, button-name, field-label, tooltip-keyboard, modal-focus, wrapper, missing-target, and optional legacy=1.

### Verification actually observed

Dependencies installed. The final TypeScript check and production build passed in the earlier environment. Managed Chromium download failed; the installed browser could not launch due to environment process/socket restrictions. All 11 browser tests were blocked before behavioral assertions. Browser behavior is NOT verified. Do not say the browser tests passed or that the starter is production-ready. Those limitations were documented in its README.

The starter README specifies Node.js 24 LTS. Its browser configuration launches a Vite development server, so a future successful run of those tests alone would not verify the built production bundle; add a production-artifact smoke test before release. The optional PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH selects a local executable; record its version if used and avoid it in canonical comparisons unless deliberately pinned.

All 11 included tests are fixture-verification tests intended to pass when each fixture exhibits its documented behavior, including deliberate defects. For example, a broken-tooltip fixture test asserts that no tooltip appears on focus. Do not reuse that inverted expectation as the production regression detector. The actual scanner must require accessible behavior and emit a finding when the diagnosed interaction fails. A green fixture suite does not mean broken fixtures are accessible.

### Latest user correction

The user emphatically requires best coding practices. After asking about the nested .gitignore, the assistant acknowledged that this monorepo needs a cleanup: merge suitable ignore rules into the root .gitignore, remove the nested duplicate, split components into focused files, isolate fixture selection, and align shared configuration. A nested .gitignore is technically valid; this is a consistency choice, not a general rule that nested ignore files are bad practice.

The cleanup was promised but has NOT been performed in the available history. Do not overwrite code the team has since changed. Inspect the actual current repository first.

### Not verified as implemented

Trusted scanner service, schema/manifest contract, Java comparator, base/head Git checkout, persisted APIs, PostgreSQL/Flyway integration, GitHub App/webhooks/Checks, outbox/inbox, dashboard, Keycloak roles, exception flow, Docker Compose installation, CI, actual release, and end-to-end demo.

### Exact next action

Obtain the actual repository URL and inspect read access only initially, as previously promised. If a private repo cannot be accessed, request its current archive; do not demand publication, a paid plan, a token pasted in chat, or deletion of existing conversations. Read AGENTS.md and source/config files. Report verified structure/progress. Then resume authorized implementation with the maintainable harness and evidence contract, preserving existing changes. Repository access in an earlier chat is not inherited automatically by a new chat.

## 8. Implementation order and test gates

These stages and verification gates are proposed team engineering acceptance criteria, not individually professor-mandated features. Actual required feature scope depends on the current brief/rubric. In particular, identity, exceptions, release tags, and numeric repeatability targets are not established grading requirements solely because they appear here.

| Stage | Implementation | Engineering acceptance evidence |
| --- | --- | --- |
| 1 | Inspect repo; consolidate ignore/tooling; wrappers/lockfiles and setup docs | Fresh clone install/build, generated files ignored, no credentials |
| 2 | Versioned evidence schema and expected target/state manifest | Valid accepted; missing SHA/version/side rejected; empty results differ from failed scan |
| 3 | Focused harness components with baseline and explicit broken fixtures | Manual keyboard checks; stable routes/IDs; repeatable original demo code |
| 4 | One-revision trusted TypeScript scanner | Axe identifies known name/label defects; authored keyboard test identifies mouse-only behavior; unreachable page is error |
| 5 | Pure Java fingerprint/comparison/policy module | Old/new/resolved, wrapper stability, occurrence identity, missing coverage, incompatible config, ambiguous match |
| 6 | Actual immutable base/head checkout/build/scan orchestration | Real regression/fix commits; correct SHAs; failed base blocks comparison; cleanup and repeatability |
| 7 | Backend lifecycle, PostgreSQL, Flyway, APIs | Fresh migrations, head-first upload, duplicate/conflicting uploads, restart persistence, module rules |
| 8 | Publish stored decisions through GitHub App | Real Check; explicit pass/fail/error; update existing Check; no secrets in logs |
| 9 | Webhook inbox and transactional publication recovery | Invalid signature denied; five duplicates one logical delivery; restart/429/5xx/ambiguous creation recovery |
| 10 | Complete Actions pull-request flow | Real PR introduces defect, fails, fixes and passes; artifacts survive finding failures; stale runs safe |
| 11 | Minimal history/detail/operational dashboard | Matches persisted decision; keyboard usable; empty/loading/error states |
| 12 | Keycloak and scoped expiring exception | Auth denial/approval/expiry with immutable audit; historical decision preserved |
| 13 | Compose, docs, health/logs and free external connection if used | Another member reproduces clean setup without paid dependency |
| 14 | Freeze and release evidence | Repeated deterministic comparisons, rehearsals, Word report, PowerPoint, GitHub release, disclosure |

Parallel work may be assigned by the team after shared contracts are agreed; no named assignments are established. Integrate continuously rather than leaving four isolated implementations until the final day.

As of November 22 the earlier Nov 16–21 planning dates have elapsed and completion is not established. Rebaseline immediately. The old November 24 PR-to-Check gate is a historical escalation threshold, not a renewed two-day delivery commitment. The first repository inspection must produce a capacity-based schedule with core/proposed/stretch scope. Prioritize the complete PR-to-Check path and reduce optional UI breadth as needed; do not imply all fourteen stages will fit before submission. Identity/exceptions appear in the earlier blueprint; changing their scope must be recorded and checked against professor requirements rather than silently omitted.

Core demonstration: existing issue remains visible; a newly missing button name fails; a keyboard-only regression fails through authored tests; harmless wrapper does not create false novelty; missing evidence is an error; a fix passes; duplicates and temporary publication failures recover. Target 20 repeat comparisons without unexplained classification drift and three clean rehearsals, but present actual measurements only. These are proposed engineering gates, not professor-specified numeric requirements.

## 9. Course sources and project documents

Professor-source inventory available in the previous project: Lectures 01, 02a, 02b, 03, 04, 05, 06, 07, 10, 11, 12; CMPE-272-03+49_FA26_syllabus_bond.pdf; CMPE-272-49_Midterm-Study-Guide.pdf; 9-9.txt; 9-23.txt; Project_Plan_document_v1.0.docx; Project Report Format v1.doc; BRKCOL-1101.pdf; TECCOL-2982.pdf; SNMP Deep Dive.pdf; ATLAS_BOM.pdf; course_files_export (11).zip; Hydroinformatics_Data.zip; udoit.json. Filename normalization may differ. Inventory is not a claim that all content was fully reviewed or relevant to InclusiveCI. The supplied project plan/report documents include templates, not proof that a completed project plan/report exists.

Select sources deliberately: upload this current handoff and actual current code first, then only the latest relevant design documents. Maintain an active/superseded source index with date and purpose. The inventory below is not an instruction to upload every historical alternative; old personal/internal documents stay private unless intentionally adapted.

Project-specific documents generated/discussed previously (upload actual latest copies if needed):

- InclusiveCI_Project_Abstract.docx — proposed project, four paragraphs, team names; visible word-count annotation removed at user's request.
- InclusiveCI_Weekly_Project_Roadmap.docx — professor-facing historical Oct 1–Dec 2 plan; not evidence those milestones happened.
- InclusiveCI_Project_Presentation_Updated.docx — six-page idea/architecture/stack/comparison/Q&A document; not the final PowerPoint.
- InclusiveCI_Project_Presentation.docx and InclusiveCI_Project_Presentation_Guide.docx — older alternatives; guide is not the user's preferred deliverable style. User wants actual presentation content, not instructions on making a presentation.
- InclusiveCI_Final_Project_Blueprint.docx — broad target and semester architecture, risks, tests, positioning; older September scope is not automatically feasible now.
- 01_InclusiveCI_v2_Technology_and_Architecture_Decision.docx.
- 02_InclusiveCI_v2_One_Semester_Execution_Plan.docx.
- 03_InclusiveCI_v2_Future_Enhancement_Roadmap.docx.
- 04_InclusiveCI_v2_Interview_Learning_Roadmap.docx — personal/internal; do not automatically publish into the shared project. Only migrate relevant nonpersonal requirements.
- 05_InclusiveCI_v2_New_Chat_Master_Prompt.md — historical instructions; reconcile with latest constraints.
- inclusiveci_v2_target_architecture.png — historical target diagram, not verified deployment.
- InclusiveCI_Component_Harness.zip — generated starter with limitations in section 7.

Direct syllabus check during this review: CMPE-272-03+49_FA26_syllabus_bond.pdf, page 3 lists Word report (3%), PowerPoint presentation (3%), live demo (12%), and GitHub features/code submission (15%), totaling 33% of the course grade, and states “No extra credit.” Page 8 lists December 2 for Section 49 final-project presentations and requires students to explain submitted work and disclose AI use including prompts and model. Current professor/Canvas clarification may supersede these details; verify it. Do not label final-project additions extra credit without assignment-specific clarification.

Start or continue docs/ai-use.md prospectively: date, actual tool/model when known, prompts or retained prompt references, affected work, and human review/verification. Record unknown past model identities or missing prompts honestly; do not reconstruct them as facts. Preserve actual contributions and student understanding.

Historical GitHub Service assignment ambiguity is separate from InclusiveCI: integration tests mention fetching comments but listed API only defines creating comments; engineering checklist and rubric conflict about CI. Flag and resolve using that assignment's actual instructions. Do not import an extra-credit classification into the final project without evidence. Similarly, a Python/FastAPI homework choice does not replace InclusiveCI's Java backend decision.

## 10. Teaching, collaboration, and documentation preferences

Explain in simple terms with an architecture example before introducing tool names. Show why a request is synchronous/asynchronous, where data lives, what retries, what fails, and how evidence proves behavior. Read lecture diagrams, not just extracted text. Correct misconceptions without declaring mastery from assistant-generated work. Use short prerequisite bridges so learning does not prevent completing required work near a deadline; return to conceptual gaps afterward.

When asked for code, deliver maintainable complete files in their repository context. Include install/run/build/test commands and distinguish manual from automated verification. Do not pile unrelated technology onto the project for resume keywords. Do not repeatedly request confirmation for routine authorized reversible work; ask for genuinely missing decisions or access.

Professor-facing documents: formal, natural language; team identification allowed; no private schedules, speculative personal role assignments, or internal team commentary. User previously requested clear multi-paragraph abstract, no visible word-count line, and actual architecture presentation content with reasons and 3–4 answered questions. Keep claims proposed until demonstrated.

Shared context should contain only information appropriate for all four members. Do not transfer unrelated personal history, employer proprietary material, credentials, private account details, or individual interview preparation without explicit intent. User's own reusable original demo code is preferred.

At meaningful checkpoints record task/lesson, changed files, branch/commit if verified, exact tests and results, environment limitations, decisions/assumptions, unresolved questions, grading deliverables/evidence missing, conceptual gaps, and next action. Dates must be current, not copied blindly from the old roadmap.

### Portable checkpoint template

- Date and task/lesson:
- Branch/commit and files (verified only):
- Status: planned / generated / user-reported / repository-inspected / demonstrated:
- Tests, exact outcomes, and environment limits:
- Decisions, assumptions, and superseded decisions:
- Demonstrated understanding, misconception corrected, and learning state (Introduced / Practiced / independently demonstrated):
- Question Parking Lot and blockers:
- Required submission evidence still missing:
- Exact next action and next review if relevant:

## 11. Remaining unknowns to resolve from evidence

1. Actual repository URL, access, branch, contents, commits, and changes made since this conversation.
2. Whether the team downloaded/extracted/modified the starter and which local tools are installed.
3. Latest professor/Canvas brief, deadline details, rubric, and report/presentation constraints.
4. Current feasible scope for identity/exceptions, against required deliverables.
5. GitHub App installation, permission configuration, callback reachability, and trustworthy result transport.
6. Concrete stable-target/fingerprint contract, severity policy, and behavior when test targets change.
7. Free-tier quota availability, suitable local container runtime, and any verified free connection provider.
8. Team-agreed publication license and public release timing.
9. Current named work ownership and availability, if needed for planning; do not invent assignments.

## 12. First message to paste into the new project's first chat

We are continuing InclusiveCI from an existing CMPE 272 project. Read InclusiveCI_Project_Handoff.md and the latest relevant project sources before responding. Our professor lecture files are already here. Do not restart the project or assume plans were implemented.

First give a brief understanding of the problem, architecture, free-only constraint, actual last checkpoint, and unresolved inputs. The only confirmed implementation artifact in the old chat is a generated component-harness starter: production build passed, browser tests were blocked, and monorepo/component cleanup remains pending. Folders were user-reported as created; no live repository was inspected.

First list the relevant named sources actually found and readable in this destination; a filename in the handoff does not transfer its contents. Distinguish missing project-specific documents from professor files the user already copied, and confirm whether the current source/archive is accessible. Ask for the actual repo URL or current source archive if it is not already attached, then inspect it read-only first. Preserve existing team work. Propose the smallest next implementation task with exact files and acceptance checks. Continue step by step with maintainable code and evidence. Rebaseline the remaining work from the current date toward November 30 completion and December 2 presentation; do not assume elapsed milestones are complete.

## 13. Recovering context from any other old chat

This handoff cannot guarantee it contains every conversation. In each other relevant old chat, paste:

"Create a factual migration checkpoint for our new shared CMPE 272/InclusiveCI project. Include only information from this conversation: explicit user requirements, professor requirements with source references, final accepted decisions, superseded alternatives, exact generated files, actual implementation status, tests actually executed and their outcomes, unresolved questions, and the exact next action. Distinguish user-reported, assistant-proposed, generated, repository-inspected, and demonstrated facts. Mark unknowns. Do not invent repository access or completion. Exclude unrelated personal/private information. Use a dated Markdown summary suitable for uploading as a project source."

Upload relevant checkpoints as sources with descriptive dates/topics. Reconcile by domain: latest professor clarification determines grading; latest explicit team/user decision determines product choices; inspected code and executed-test evidence determine implementation status; dated handoff summaries come next; historical design documents come last. If sources at the same authority conflict, flag the conflict rather than silently choosing. Older documents calling themselves canonical do not override newer evidence. Do not upload duplicate obsolete designs as equally current authorities. Maintain one current status file, with a dated decision/change history, after repository verification.

## 14. Safe migration checklist

- Preserve the original project/chats while validating the destination; do not delete conversations to solve an unverified sharing problem.
- Paste section 2 into Instructions.
- Upload this complete file as a source.
- Verify the already copied professor-source inventory and readability.
- Add the latest relevant project-specific documents and actual code archive if needed.
- Add summaries from other relevant chats using section 13; exclude private content.
- Perform a destination readiness check: list actual readable files, identify missing project documents, confirm current code/archive access, and check active versus superseded sources. Do not infer availability from filenames alone.
- Paste section 12 in the first destination chat.
- Provide actual repo URL/current source; verify access anew.
- Confirm the assistant recognizes the browser-test limitation, pending cleanup, free-only rule, and real deadline.
- Keep updating the current checkpoint in shared sources and preferably tracked repository docs; do not rely on invisible memory alone.

ChatGPT product guidance verified for this migration: https://help.openai.com/en/articles/10169521-projects-in-chatgpt . It documents project instructions/files, moving eligible chats, and shared project memory. UI/account restrictions can differ. The supplied screenshot says sharing disables Space access, so put required context in the destination project's own sources. Do not diagnose the reported invitation/deletion issue from this settings screenshot alone.


## 15. Five-agent review record — November 22, 2026

Five independent agents reviewed the original packet read-only. The primary assistant reconciled their findings and applied the clarifications below. This is a document review, not a code audit, test run, proof of total chat coverage, or a second-round approval from all reviewers.

| Reviewer focus | Main findings | Disposition in revision 2 |
| --- | --- | --- |
| Context completeness | Restore grading escalation and learning-state distinction; distinguish proposals from user constraints; clarify cutoff/source selection | Incorporated in sections 1–3, 7, 9–10 |
| Architecture | Define comparison-base selection and trusted scanner provenance; clarify severity changes, publication ownership, and incomplete-Check mapping | Added explicit decision gates and proposed ownership in sections 5–6; unresolved choices remain marked as such |
| Engineering/testing | Broken-fixture tests are not the production detector; separate interaction failures from execution errors; capture browser/tool versions; test production artifact separately | Incorporated in sections 6–8 |
| Course and scope | No-extra-credit rule, exact syllabus anchors, AI disclosure, and capacity-based replanning | Syllabus pages 3 and 8 rechecked by primary assistant; incorporated in sections 2–3, 8–9 |
| Migration usability | One canonical Instructions block, fresh checkpoint supersession, destination readiness, explicit precedence | Incorporated in resume card and sections 1, 7, 12–14 |

Remaining decisions are intentionally not invented: actual repository and progress; comparison-base strategy; trusted toolchain revision/update mechanism; worsening-impact policy; concrete module transaction graph; current professor feature rubric; and feasible remaining scope. Resolve these from current sources and code before implementation.
