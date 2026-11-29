# Requirements Document

## Introduction

This feature adds a pull-request scan ingestion path for InclusiveCI using an engineering-team-approved architecture (Option B). An unprivileged GitHub Actions `pull_request` workflow in a controlled sandbox repository runs the trusted scanner from a reviewed base commit, produces accessibility evidence, and uploads it as a workflow artifact. A trusted, outbound-only Local Ingester running on the operator's macOS workstation then reads the workflow metadata and artifact through the operator's existing `gh` session, validates every claim against authoritative GitHub API facts and the trusted contract values, and only then registers the run with the existing localhost backend and uploads the BASE and HEAD evidence. The backend's existing evaluation, outbox, and GitHub App Check publisher complete the flow.

This spec covers only new planning and code artifacts under `Source/tools/ingest/` plus a workflow template drafted locally. It makes no changes to `Source/backend`, `Source/scanner`, `Source/contracts`, `Source/examples`, the repository root `.github` file, or `.kiro/project_context`. It performs no GitHub writes, pushes, pull requests, settings changes, or Actions runs.

This architecture is a team engineering choice for a controlled sandbox repository, not a claim of production artifact authenticity. PR-controlled workflow evidence is not cryptographically authentic; protected-path rejection mitigates but does not eliminate the risk of a malicious same-repo author.

## Glossary

- **Local_Ingester**: The trusted Node 26 TypeScript program under `Source/tools/ingest/` that runs on the operator workstation, reads GitHub data through `gh api`, validates it, and talks only to the Backend at a Loopback_Backend_URL.
- **Scan_Workflow**: The GitHub Actions workflow defined by the template `Source/tools/ingest/sandbox/inclusiveci-scan.yml`, triggered by `pull_request` in the sandbox repository.
- **Backend**: The existing InclusiveCI Spring Boot service reachable only at `http://127.0.0.1:8080`.
- **Evidence_Artifact**: The workflow artifact named `inclusiveci-evidence` containing `BASE/scan-result.json`, `BASE/provenance.json`, `HEAD/scan-result.json`, `HEAD/provenance.json`, and `identity.json`.
- **Trusted_Revision**: The reviewed scanner/contract commit M (supplied by the operator) that the scanner source must have been checked out from.
- **Trusted_Manifest_Sha256**: The expected target-manifest sha256 `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`.
- **Trusted_Configuration_Hash**: The expected configuration hash `a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd`.
- **Protected_Path**: Any changed file path under `.github/`, `Source/scanner/`, or `Source/contracts/`.
- **Run_Key**: The pair `(workflow_run_id, run_attempt)` used by the Local_Ingester state file to identify an ingestion attempt.
- **Reason_Code**: A stable machine-readable string explaining why a run was rejected or skipped (for example `STALE`, `PROTECTED_PATH_CHANGED`, `DIGEST_MISMATCH`).
- **Loopback_Backend_URL**: A Backend URL whose scheme is `http` and whose host is written exactly as the numeric loopback address `127.0.0.1` or `[::1]`, with any port. The host name `localhost` and all other hosts are not loopback for this feature.
- **GitHub_Gateway**: The injectable interface abstracting all GitHub reads so tests can substitute a fake with no network access.

## Requirements

### Requirement 1: Unprivileged scan workflow template

**User Story:** As an InclusiveCI operator, I want a locally drafted unprivileged scan workflow template, so that the sandbox repository can produce trustworthy evidence without granting the pull request any privileged capability.

#### Acceptance Criteria

1. THE Scan_Workflow template SHALL be written to `Source/tools/ingest/sandbox/inclusiveci-scan.yml` and SHALL NOT be placed in any `.github` directory of the team repository.
2. THE Scan_Workflow template SHALL declare `on: pull_request` with types `opened`, `synchronize`, and `reopened` and branches `[main]`.
3. THE Scan_Workflow template SHALL declare a top-level `permissions` block granting only `contents: read`.
4. THE Scan_Workflow template SHALL omit any use of secrets, environments, `pull_request_target`, and `workflow_run`.
5. THE Scan_Workflow template SHALL set `persist-credentials: false` on the repository checkout step.
6. THE Scan_Workflow template SHALL pin every third-party `uses:` reference to a 40-character hexadecimal commit SHA and SHALL record the corresponding tag in a comment.
7. THE Scan_Workflow template SHALL declare a concurrency group keyed per pull request with `cancel-in-progress: true`.
8. THE Scan_Workflow template SHALL check out the scanner source at the pull request base SHA `github.event.pull_request.base.sha` with `fetch-depth: 0` and SHALL fetch the pull request head SHA into the same repository.
9. THE Scan_Workflow template SHALL compute the run context with `runId` as UUIDv5 over a fixed documented namespace and name `"<repository_id>:<run_id>"`, `attempt` as `github.run_attempt`, `baseSelection` as `MERGE_BASE`, `baseSha` as `git merge-base <base.sha> <head.sha>`, and `headSha` as `github.event.pull_request.head.sha`.
10. THE Scan_Workflow template SHALL run canonical BASE then HEAD scans with `--expect-manifest-sha256` using Node 26.12.1 and `npm ci` in `Source/contracts` and `Source/scanner`.
11. THE Scan_Workflow template SHALL write an untrusted `identity.json` containing `run_id`, `run_attempt`, pull request number, head SHA, base SHA, merge base, and `runId`.
12. THE Scan_Workflow template SHALL upload the Evidence_Artifact with `if: always()` containing only the BASE and HEAD `scan-result.json`, `provenance.json`, and `identity.json`, with a retention of 3 days.
13. IF any scan step exits with a nonzero status OR any required evidence file is missing, THEN THE Scan_Workflow template SHALL cause the job to fail visibly and SHALL NOT report success.

### Requirement 2: Trusted outbound-only local ingester

**User Story:** As an InclusiveCI operator, I want a trusted outbound-only local ingester, so that GitHub data is read safely and never leaks operator credentials.

#### Acceptance Criteria

1. THE Local_Ingester SHALL be implemented as Node 26 TypeScript run by native type stripping under `Source/tools/ingest/`, following the conventions of `Source/scanner`, with no new npm runtime dependencies and tests runnable via `node --test`.
2. THE Local_Ingester SHALL perform every GitHub read by invoking `gh api` through `execFile` with argument arrays and SHALL NOT invoke a shell.
3. THE Local_Ingester SHALL send network requests only to the configured Loopback_Backend_URL using `fetch`.
4. THE Local_Ingester SHALL read the operator header file from a configured path and SHALL NOT print or log the operator token or upload token.
5. THE Local_Ingester SHALL read a configuration that includes repository full name, repository id `1476027539`, installation id `186969224`, workflow path `.github/workflows/inclusiveci-scan.yml`, Trusted_Revision, Trusted_Manifest_Sha256, Trusted_Configuration_Hash, Backend URL, state file path, and size limits.
6. IF the configured Backend URL does not use scheme `http` with a host of exactly `127.0.0.1` or `[::1]` (numeric loopback only, any port; `localhost` and every other host name or address rejected), THEN THE Local_Ingester SHALL refuse to run and SHALL report Reason_Code `NON_LOOPBACK_BACKEND`.
7. THE Local_Ingester SHALL expose all GitHub reads behind a GitHub_Gateway interface that tests can replace with a fake.

### Requirement 3: Strict pre-registration validation

**User Story:** As an InclusiveCI operator, I want strict validation of all workflow metadata, PR state, paths, artifact bytes, and evidence documents before any registration, so that only trustworthy evidence is ingested.

#### Acceptance Criteria

1. WHEN the Local_Ingester evaluates a workflow run, THE Local_Ingester SHALL fetch fresh metadata and SHALL require event `pull_request`, workflow path equal to the configured path, status `completed`, `repository.id` equal to the configured repository id, and `head_repository.id` equal to `repository.id`.
2. IF a workflow run conclusion is not `success`, THEN THE Local_Ingester SHALL report `scan failed - no publication` and SHALL NOT register the run.
3. WHEN the Local_Ingester validates pull request state, THE Local_Ingester SHALL fetch fresh pull request data and SHALL require the pull request open, the pull request number present in `run.pull_requests`, base ref `main`, and the merge base computed from the compare API.
4. IF the current pull request `head.sha` does not equal `run.head_sha`, THEN THE Local_Ingester SHALL report Reason_Code `STALE` and SHALL skip the run.
5. IF any changed file reported by the paginated pull request files endpoint is a Protected_Path, THEN THE Local_Ingester SHALL report Reason_Code `PROTECTED_PATH_CHANGED` and SHALL NOT register the run.
6. WHEN the Local_Ingester resolves the Evidence_Artifact, THE Local_Ingester SHALL require exactly one non-expired artifact named `inclusiveci-evidence` whose `workflow_run.id` and `head_sha` match the run, whose `size_in_bytes` is at most 5 MiB, and whose downloaded byte length and sha256 equal the declared size and `digest`.
7. WHEN the Local_Ingester reads the Evidence_Artifact ZIP, THE Local_Ingester SHALL parse the central directory in memory, SHALL admit only the allowlisted entry names with no duplicates, no directories, no symlinks, and no absolute, parent-relative, or backslash paths, SHALL admit only stored or deflate compression with no encryption, SHALL enforce each uncompressed entry at most 1 MiB and total at most 5 MiB during inflation, and SHALL verify CRC32 and local-header consistency.
8. WHEN the Local_Ingester reads each evidence document, THE Local_Ingester SHALL require valid JSON whose `runId` (recomputed as UUIDv5), `attempt` equal to `run_attempt`, repository id and full name, pull request number, `side`, `commitSha` (BASE equal to merge base, HEAD equal to pull request head), comparison base and head, `scanner.revision` equal to Trusted_Revision, manifest sha256 equal to Trusted_Manifest_Sha256, `configurationHash` equal to Trusted_Configuration_Hash, provenance `mode` equal to `canonical`, `scanner.trustedTreeClean` true, and `runStatus` present all match the Local_Ingester-computed values.
9. IF any validation in this requirement fails, THEN THE Local_Ingester SHALL report a Reason_Code and SHALL NOT execute or extract artifact content to disk before validation completes.

### Requirement 4: Idempotent registration and upload

**User Story:** As an InclusiveCI operator, I want idempotent and safe registration and upload, so that re-runs never corrupt backend state or lose evidence.

#### Acceptance Criteria

1. WHEN all validation passes, THE Local_Ingester SHALL register the run using GitHub API facts rather than artifact claims and SHALL then upload the BASE side and the HEAD side.
2. WHILE the Local_Ingester is running, THE Local_Ingester SHALL hold a single-instance lock file created with exclusive-create semantics and SHALL refuse to start a second concurrent instance.
3. WHEN the Local_Ingester registers a run that is byte-identical to an existing registration, THE Local_Ingester SHALL treat the rotated upload token as current and SHALL use only the newest token for subsequent uploads.
4. IF registration reports a conflict, THEN THE Local_Ingester SHALL report Reason_Code `REGISTRATION_CONFLICT` and SHALL NOT mark the Run_Key done.
5. THE Local_Ingester SHALL record each Run_Key outcome in the configured state file and SHALL skip a Run_Key that is already recorded as done.
6. IF a run is stale or superseded, THEN THE Local_Ingester SHALL NOT register the run.
7. IF a Backend request returns an error, THEN THE Local_Ingester SHALL report the error and SHALL NOT mark the Run_Key done.

### Requirement 5: No pass without validated evidence

**User Story:** As an InclusiveCI operator, I want missing or failed evidence to never produce a passing result, so that a green Check can never be published without validated evidence.

#### Acceptance Criteria

1. IF the Evidence_Artifact is missing, incomplete, or belongs to a failed workflow run, THEN THE Local_Ingester SHALL report the outcome and SHALL NOT register the run.
2. WHEN a workflow run fails, THE Local_Ingester SHALL leave the failed Actions job result visible and SHALL NOT produce a PASS outcome.

### Requirement 6: Documented snapshot and demo plan

**User Story:** As an InclusiveCI operator, I want a documented snapshot and demonstration plan, so that a reviewer can create the sandbox commit and demo pull request deliberately with team approval.

#### Acceptance Criteria

1. THE snapshot plan SHALL be documentation only, SHALL require team approval, and SHALL NOT be executed by this spec.
2. THE snapshot plan SHALL describe creating sandbox commit M as a child of `3bf22cf69354ef137f188f35fcee3fc352c72fab` containing `.github/workflows/inclusiveci-scan.yml` plus source-only trees of `Source/scanner` and `Source/contracts` from `16d93b6`, using git plumbing with no history, no `node_modules` or `out`, and the noreply author `66330949+praneeth77777@users.noreply.github.com`.
3. THE snapshot plan SHALL describe a pull request `#2` sequence from branch `demo-regression-fix`: a first commit that removes the payment button accessible name expecting a BLOCK result, and a second commit that restores it plus an accessibility-neutral change expecting a PASS result on the new HEAD.
4. THE snapshot plan SHALL state that the first result is attached to the first HEAD SHA only and SHALL state that pull request `#1` and Check `141165504889` are preserved and untouched.

### Requirement 7: Operating and trust documentation

**User Story:** As an InclusiveCI operator, I want operating and trust documentation, so that future users understand the limitations and prerequisites.

#### Acceptance Criteria

1. THE Local_Ingester documentation SHALL be written to `Source/tools/ingest/README.md`.
2. THE Local_Ingester documentation SHALL describe operating instructions, failure handling, free-usage prerequisites including the absence of a payment method or a zero budget, and the remaining GitHub-only and Linux-only verification gaps.
3. THE Local_Ingester documentation SHALL state the trust limitation that PR-controlled workflow evidence is not cryptographically authentic, is acceptable only for controlled repositories, and that protected-path rejection mitigates but does not prevent a malicious same-repo author.
4. THE demonstration documentation SHALL record the verified live Checks and workflow runs in `Source/backend/README.md`, `Source/tools/ingest/README.md`, `Source/docs/DEMO_EVIDENCE.md`, and `Source/docs/DEMO_RUNBOOK.md` as documentation-only changes containing no secrets, and SHALL list each still-unverified item as unverified.
