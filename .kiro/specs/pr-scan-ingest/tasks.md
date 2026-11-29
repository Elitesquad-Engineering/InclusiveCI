# Implementation Plan: pr-scan-ingest

## Overview

Build the Local Ingester and the locally drafted scan workflow template under `Source/tools/ingest/`, with no changes to `Source/backend`, `Source/scanner`, `Source/contracts`, `Source/examples`, the root `.github` file, or `.kiro/project_context`. Each task is coding-only, builds on the prior tasks, and ends by wiring new code into the orchestrator. All tests run offline through the injectable `GitHubGateway` and a fake backend. No GitHub writes, pushes, Actions runs, or paid infrastructure.

## Tasks

- [x] 1. Scaffold ingester package, config, and GitHub gateway
  - [x] 1.1 Create package scaffold, config loader, and gateway interface
    - Create `Source/tools/ingest/package.json` (`type: module`, `test` script `node --test`, `typecheck` script, `typescript` pinned to the scanner's version) and `tsconfig.json` mirroring `Source/scanner`; no new runtime dependencies.
    - Implement `src/config.ts` (`IngestConfig`, `ReasonCode` union, `loadConfig` accepting a backend URL only when its scheme is `http` and its host is written exactly as `127.0.0.1` or `[::1]` (any port; reject `localhost`, alternate spellings such as `127.1` or `[0:0:0:0:0:0:0:1]`, userinfo, and every other host with `NON_LOOPBACK_BACKEND`), and an operator-header-file path that is never logged), `src/github/gateway.ts` (`GitHubGateway` interface), `src/github/gh-gateway.ts` using `execFile("gh", ["api", ...])` with argument arrays only, and `test/support/fake-gateway.ts`.
    - _Requirements: 2.1, 2.2, 2.3, 2.4, 2.5, 2.6, 2.7_
  - [x] 1.2 Write property test for loopback-only backend acceptance
    - **Property 1: Loopback-only backend acceptance**
    - Add `test/support/prng.ts` (small seeded 32-bit PRNG, no dependencies) for use by all property tests.
    - Using `node:test` and `node:assert/strict` only (no new npm dependencies, no fast-check), iterate the design's table of rejected URLs (including `http://localhost:8080`, `http://127.1`, `http://[0:0:0:0:0:0:0:1]`, `https://127.0.0.1`) plus at least 100 seeded generated hosts and ports; assert acceptance only for `http://127.0.0.1:<port>` and `http://[::1]:<port>`. Record the fixed seed and include seed and iteration index in failure messages.
    - **Validates: Requirements 2.6**

- [x] 2. Draft the scan workflow template and its static test
  - [x] 2.1 Write the workflow template
    - Write `Source/tools/ingest/sandbox/inclusiveci-scan.yml` meeting every structural requirement; look up current action release SHAs read-only via `gh api` and record each `tag → 40-hex SHA` in a comment. Do not place the file in any `.github` directory and do not touch the root `.github` file.
    - _Requirements: 1.1, 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 1.8, 1.9, 1.10, 1.11, 1.12, 1.13_
  - [x] 2.2 Write static workflow-template test
    - Parse the YAML as text and assert `permissions` is `contents: read` only, no `secrets.`, no `pull_request_target` or `workflow_run`, `persist-credentials: false`, and every `uses:` pinned to a 40-hex SHA.
    - _Requirements: 1.3, 1.4, 1.5, 1.6_

- [x] 3. Implement metadata, PR, path, and artifact validators
  - [x] 3.1 Implement the four pre-artifact and artifact validators
    - Implement `src/validate/metadata.ts`, `src/validate/pr.ts` (merge-base via compare API and STALE check), `src/validate/paths.ts` (paginated changed files), and `src/validate/artifact.ts` (single non-expired named artifact, length and sha256 vs digest), each returning a typed `ReasonCode` on failure.
    - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5, 3.6, 3.9, 5.1, 5.2_
  - [x] 3.2 Write property tests for the metadata, conclusion, PR, staleness, protected-path, and artifact gates
    - Use `node:test` with deterministic generated cases only (table-driven single-field mutations plus seeded loops from `test/support/prng.ts`, at least 100 cases per property); no new npm dependencies.
    - **Property 2: Workflow metadata gate** — **Validates: Requirements 3.1**
    - **Property 3: Conclusion gate blocks publication** — **Validates: Requirements 3.2, 5.1, 5.2**
    - **Property 4: Pull request state gate** — **Validates: Requirements 3.3**
    - **Property 5: Staleness comparison** — **Validates: Requirements 3.4, 4.6**
    - **Property 6: Protected-path rejection** — **Validates: Requirements 3.5**
    - **Property 7: Artifact byte and digest integrity** — **Validates: Requirements 3.6**

- [x] 4. Implement the strict in-memory ZIP parser
  - [x] 4.1 Implement `src/zip/parse.ts`
    - Read the central directory in memory; enforce the allowlist, duplicate/directory/symlink/traversal/backslash/absolute-path/encryption/compression checks, per-entry and total decompression limits via `zlib.inflateRaw` with `maxOutputLength`, CRC32 verification, and local-header consistency; write nothing to disk.
    - _Requirements: 3.7, 3.9_
  - [x] 4.2 Write property tests for ZIP safety and round-trip
    - Use `node:test` with deterministic generated cases only: a table of ZIP defect kinds plus seeded loops from `test/support/prng.ts` producing at least 100 ZIPs per property, built in-test with `node:zlib` (`deflateRawSync`) and a hand-written CRC32/ZIP writer in `test/support/`; no new npm dependencies.
    - **Property 8: ZIP safety rejection** — **Validates: Requirements 3.7, 3.9**
    - **Property 9: ZIP round-trip for allowlisted evidence** — **Validates: Requirements 3.7**

- [x] 5. Implement runId and evidence-document validation
  - [x] 5.1 Implement runId and document validator
    - Implement `src/runid.ts` (UUIDv5 over the fixed documented namespace and name `"<repository_id>:<run_id>"`) and `src/validate/documents.ts` checking every cross-field of `scan-result.json`, `provenance.json`, and `identity.json` against ingester-computed values, returning `DOC_MISMATCH` on any disagreement.
    - _Requirements: 3.8_
  - [x] 5.2 Write property test for evidence document cross-field agreement
    - **Property 10: Evidence document cross-field agreement**
    - Use `node:test` with deterministic generated cases only (one table entry per checked field, mutated with seeded values from `test/support/prng.ts`, at least 100 cases); no new npm dependencies.
    - **Validates: Requirements 3.8**

- [x] 6. Implement registration, upload, state, lock, and orchestration
  - [x] 6.1 Implement registrar, uploader, state, lock, orchestration, and CLI
    - Implement `src/register.ts` (register from GitHub facts; handle `Created`/`TokenRotated`/`Conflict`, using only the newest token), `src/upload.ts` (BASE then HEAD multipart via `fetch` to loopback), `src/state.ts` (Run_Key state file plus `O_EXCL` single-instance lock), `src/ingest.ts` (ordered orchestration), and `src/cli.ts` wiring config and the real gateway.
    - _Requirements: 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 5.1, 5.2_
  - [x] 6.2 Write property test for state idempotence
    - **Property 11: State idempotence**
    - Use `node:test` with deterministic generated cases only (seeded loops from `test/support/prng.ts` over at least 100 generated state files and Run_Keys); no new npm dependencies.
    - **Validates: Requirements 4.5**
  - [x] 6.3 Write integration tests for acceptance scenarios A–H against the fake gateway and a fake backend
    - A valid metadata+artifact registers then uploads BASE then HEAD; B wrong digest rejected; C wrong HEAD SHA or PR number rejected; D wrong scanner revision rejected; E unsafe ZIP rejected; F stale skipped, duplicate skipped via state, concurrent instance blocked by lock; G protected-path rejected; H missing evidence or failed run gives no registration and never PASS.
    - _Requirements: 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 5.1, 5.2_

- [x] 7. Write documentation, snapshot plan, and run the full test suite
  - [x] 7.1 Write README and snapshot plan
    - Write `Source/tools/ingest/README.md` (operating instructions, trust limitation, failure handling, free-usage prerequisites, remaining GitHub/Linux-only verification gaps) and `Source/tools/ingest/docs/snapshot-plan.md` (documentation-only commit M and PR #2 sequence; PR #1 and Check 141165504889 preserved).
    - _Requirements: 6.1, 6.2, 6.3, 6.4, 7.1, 7.2, 7.3_
  - [x] 7.2 Run the full test suite and report
    - Run the ingester `node --test` suite (all property, unit, static-template, and acceptance A–H tests; none skipped).
    - Re-run the scanner unit tests: `npm test` in `Source/scanner`.
    - Re-run the backend build on Java 21 in `Source/backend`: `export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"; ./mvnw clean verify` (acceptance scenario I).
    - Report exact totals for each suite (tests run, passed, failed, skipped/errors) and the final exit status. Fix only ingester code if a check fails.
    - _Requirements: 7.1_

- [x] 8. Integration documentation and demonstration evidence
  - [x] 8.1 Write demonstration evidence and runbook documentation
    - Update `Source/backend/README.md`: replace the outdated statement (around line 165) that no live GitHub Check has been published with an accurate account of the three verified live Checks (IDs `141165504889`, `141187038054`, `141189556312`) on the private sandbox, and keep the remaining setup guidance. Documentation-only; no backend code changes.
    - Update the "Remaining verification" section of `Source/tools/ingest/README.md`: mark as verified on `ubuntu-24.04` the items demonstrated by runs `46211399877` and `46212353075` (Node 26.12.1 linux-x64, `npm ci` from committed lockfiles, Playwright Chromium 159.0.8154.6 with `--with-deps`, canonical clean-tree check, `git archive` builds, GNU staging steps, `upload-artifact` v7.0.2 ZIP accepted by the strict parser with matching digest, private checkout without persisted credentials). Keep as unverified: real `poll` output from `gh`, the INCOMPLETE-scan exit 2 publication gap, and the `poll` newest-100 limit.
    - Create `Source/docs/DEMO_EVIDENCE.md`: a portable evidence manifest (Check IDs, run IDs, SHAs, digests, versions) containing no secrets, tokens, or operator header contents.
    - Create `Source/docs/DEMO_RUNBOOK.md`: the complete operator-invoked workflow on a clean machine, from prerequisites through backend start, ingester `poll`/ingest, and Check verification.
    - _Requirements: 6.1, 6.2, 6.3, 6.4, 7.1, 7.2, 7.3, 7.4_

## Notes

- Every task and sub-task is required, including all test sub-tasks. Local acceptance tests A–I must all be implemented and run; none may be skipped.
- Property tests use Node's built-in `node:test` with deterministic generated cases (table-driven and seeded loops); no new npm dependencies.
- Each task references specific requirements for traceability.
- The backend is unchanged; scenario I (existing scanner and backend suites still pass) is covered by task 7.2.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1.1"] },
    { "id": 1, "tasks": ["1.2", "2.1", "3.1", "4.1", "5.1"] },
    { "id": 2, "tasks": ["2.2", "3.2", "4.2", "5.2", "6.1"] },
    { "id": 3, "tasks": ["6.2", "6.3"] },
    { "id": 4, "tasks": ["7.1"] },
    { "id": 5, "tasks": ["7.2"] },
    { "id": 6, "tasks": ["8.1"] }
  ]
}
```
