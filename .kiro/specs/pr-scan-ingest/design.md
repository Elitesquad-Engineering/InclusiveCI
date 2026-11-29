# Design Document: pr-scan-ingest

## Overview

This design implements a pull-request scan ingestion path using the team-approved Option B architecture. A sandbox GitHub Actions `pull_request` workflow runs the trusted scanner from a reviewed base commit and uploads evidence as an artifact. A trusted Local Ingester on the operator workstation reads the workflow metadata and artifact through the operator's existing `gh` session, validates every claim against authoritative GitHub API facts and the trusted contract constants, and only then registers the run with the existing localhost backend and uploads the BASE and HEAD evidence. Existing backend evaluation, outbox, and the GitHub App Check publisher finish the flow unchanged.

The design touches only new files under `Source/tools/ingest/` and a locally drafted workflow template. It makes no changes to `Source/backend`, `Source/scanner`, `Source/contracts`, `Source/examples`, the repository root `.github` file, or `.kiro/project_context`, and it performs no GitHub writes.

### Trust model and scope

Option B is a team engineering choice for a controlled sandbox repository. It is explicitly **not** a claim of production artifact authenticity. The workflow is PR-controlled, so its evidence is not cryptographically authentic. Two defenses reduce (but do not eliminate) the risk from a malicious same-repo author:

1. The scanner source, manifest, and policy are never selected by the PR. The workflow checks out the scanner at the PR **base** SHA (reviewed main commit M), and policy lives only in the local backend.
2. The Local Ingester rejects any PR that changes a Protected_Path (`.github/`, `Source/scanner/`, `Source/contracts/`), and validates all facts against fresh GitHub API reads rather than artifact claims.

Residual risk, Linux-only verification gaps, and free-usage prerequisites are recorded in `Source/tools/ingest/README.md`.

## Architecture

```
GitHub Actions (sandbox)                 Operator workstation (trusted)                 Localhost
┌───────────────────────────┐            ┌───────────────────────────────────┐          ┌──────────────────┐
│ pull_request: scan         │            │ Local Ingester (Node 26 TS)        │          │ Backend 127.0.0.1 │
│  - checkout base SHA        │  artifact  │  GitHubGateway (gh api, execFile)  │  gh api  │  :8080            │
│  - fetch head SHA           │  ────────▶ │  Validator (metadata/PR/paths/zip) │ ───────▶ │  POST /runs       │
│  - canonical BASE + HEAD    │            │  Registrar + Uploader (fetch)      │  fetch   │  PUT  .../sides   │
│  - upload inclusiveci-      │            │  StateStore + single-instance lock │ ───────▶ │  PostgreSQL       │
│    evidence (if: always())  │            └───────────────────────────────────┘          │  outbox→publisher │
└───────────────────────────┘                                                              └──────────────────┘
```

Data flow is strictly one-directional and outbound from the workstation: the ingester only reads from GitHub (via `gh api`) and only writes to the loopback backend (via `fetch`). The ingester never passes any artifact-derived value to a shell and never prints the operator or upload tokens.

### Module layout (`Source/tools/ingest/`)

- `src/config.ts` — load and validate ingester configuration; enforce a Backend URL of scheme `http` with host exactly `127.0.0.1` or `[::1]` (any port); resolve operator header file path (never logged).
- `src/github/gateway.ts` — `GitHubGateway` interface; all GitHub reads.
- `src/github/gh-gateway.ts` — real implementation calling `gh api` through `execFile` with argument arrays.
- `src/validate/metadata.ts` — workflow-run metadata gate (event/path/status/repo ids/conclusion).
- `src/validate/pr.ts` — PR-state gate (open, number in run, base ref main, merge base, STALE check).
- `src/validate/paths.ts` — protected-path rejection over paginated changed files.
- `src/validate/artifact.ts` — artifact resolution plus byte-length and sha256/digest check.
- `src/zip/parse.ts` — strict in-memory central-directory ZIP parser with decompression limits.
- `src/validate/documents.ts` — evidence document cross-field agreement against computed values.
- `src/runid.ts` — UUIDv5 computation over the fixed namespace.
- `src/register.ts` — registration against backend using GitHub facts; token-rotation handling.
- `src/upload.ts` — BASE/HEAD multipart uploads.
- `src/state.ts` — Run_Key state file and single-instance lock (`O_EXCL`).
- `src/ingest.ts` — orchestration: gateway → validate → register → upload → record state.
- `src/cli.ts` — entry point wiring config and the real gateway.
- `sandbox/inclusiveci-scan.yml` — the workflow template (drafted locally, not installed here).
- `README.md` — operating and trust documentation.
- `docs/snapshot-plan.md` — snapshot and demo plan (documentation only).
- `test/**` — `node --test` suites using fixtures and a fake gateway; a static workflow-template test.

## Components and Interfaces

### Configuration (`config.ts`)

```typescript
export interface IngestConfig {
  repositoryFullName: string;        // "praneeth77777/inclusiveci-sandbox"
  repositoryId: number;              // 1476027539
  installationId: number;            // 186969224
  workflowPath: string;              // ".github/workflows/inclusiveci-scan.yml"
  trustedRevision: string;           // reviewed scanner/contract commit M (40-hex)
  trustedManifestSha256: string;     // 80fe...2ac
  trustedConfigurationHash: string;  // a625...3fd
  backendUrl: string;                // must be http://127.0.0.1[:port] or http://[::1][:port]
  operatorHeaderFile: string;        // path to one-line "Authorization: Bearer ..." (never logged)
  statePath: string;                 // Run_Key state file
  lockPath: string;                  // single-instance lock file
  limits: { maxArtifactBytes: number; maxEntryBytes: number; maxTotalBytes: number };
}

export type ConfigResult =
  | { ok: true; config: IngestConfig }
  | { ok: false; reason: ReasonCode };

export function loadConfig(raw: unknown): ConfigResult; // rejects non-loopback backendUrl
```

Loopback check parses `backendUrl` with the WHATWG `URL` class and admits it only when `url.protocol === "http:"` and `url.hostname` is exactly `127.0.0.1` or `[::1]` (the bracketed form `URL` reports for IPv6). Any port is allowed. Because `URL` normalizes some alternate spellings (for example `127.1`, `0x7f.0.0.1`, and `2130706433` become `127.0.0.1`, and `[0:0:0:0:0:0:0:1]` becomes `[::1]`), the check also matches the raw configured string against `^http://(127\.0\.0\.1|\[::1\])(:[0-9]{1,5})?(/.*)?$`, so the host must be written literally as `127.0.0.1` or `[::1]`. Everything else yields `reason: "NON_LOOPBACK_BACKEND"`, including `localhost`, `https:`, other `127.x.y.z` addresses, alternate IPv4 or IPv6 spellings, unparseable URLs, and URLs with userinfo. Numeric-only hosts avoid any dependence on DNS or `/etc/hosts` resolution of `localhost`.

```typescript
const LOOPBACK_HOSTS = new Set(["127.0.0.1", "[::1]"]);
const LITERAL_LOOPBACK = /^http:\/\/(127\.0\.0\.1|\[::1\])(:[0-9]{1,5})?(\/.*)?$/;
function isLoopbackBackendUrl(raw: string): boolean {
  if (!LITERAL_LOOPBACK.test(raw)) return false;
  let url: URL;
  try { url = new URL(raw); } catch { return false; } // also rejects ports > 65535
  return url.protocol === "http:" && url.username === "" && url.password === ""
    && LOOPBACK_HOSTS.has(url.hostname);
}
```

### GitHub gateway (`github/gateway.ts`)

```typescript
export interface GitHubGateway {
  getWorkflowRun(runId: number): Promise<WorkflowRun>;
  getPullRequest(number: number): Promise<PullRequest>;
  listChangedFiles(number: number): Promise<string[]>;      // paginated
  compareCommits(base: string, head: string): Promise<{ mergeBaseSha: string }>;
  listRunArtifacts(runId: number): Promise<Artifact[]>;
  downloadArtifactZip(artifactId: number): Promise<Uint8Array>;
}
```

The real implementation (`gh-gateway.ts`) invokes `execFile("gh", ["api", ...])` with argument arrays only. Tests inject a `FakeGateway` that returns fixture records, so no suite touches the network.

### Reason codes

A single enumerated `ReasonCode` union drives all rejection and skip outcomes, including `NON_LOOPBACK_BACKEND`, `METADATA_INVALID`, `SCAN_FAILED`, `PR_INVALID`, `STALE`, `PROTECTED_PATH_CHANGED`, `ARTIFACT_INVALID`, `DIGEST_MISMATCH`, `ZIP_UNSAFE`, `DOC_MISMATCH`, `REGISTRATION_CONFLICT`, `BACKEND_ERROR`, `SUPERSEDED`, and `LOCK_HELD`. The ingester never prints token material in any outcome.

### Strict ZIP parser (`zip/parse.ts`)

```typescript
export interface ZipEntry { name: string; data: Uint8Array; }
export type ZipResult =
  | { ok: true; entries: ZipEntry[] }
  | { ok: false; reason: "ZIP_UNSAFE"; detail: string };

export function parseEvidenceZip(bytes: Uint8Array, limits: {
  maxEntryBytes: number; maxTotalBytes: number; allowlist: readonly string[];
}): ZipResult;
```

The parser reads the End of Central Directory record, walks central-directory headers, and enforces, before any inflation: entry names are exactly in the allowlist with no duplicates; no directory or symlink entries (checked via external attributes and trailing `/`); no absolute, `..`, or backslash path segments; compression method is stored (0) or deflate (8) only; general-purpose bit flag has no encryption bit set; local header matches the central directory. Inflation uses `zlib.inflateRaw` with `maxOutputLength` set to the per-entry limit and a running total guard; CRC32 of the inflated bytes is verified. Nothing is written to disk.

### Orchestration (`ingest.ts`)

Steps execute in order and short-circuit on the first failure with a Reason_Code:

1. Acquire single-instance lock (`O_EXCL`); `LOCK_HELD` if already held.
2. If Run_Key already recorded done in state, skip with a no-op (no gateway or backend calls).
3. Fetch and validate workflow metadata; gate on event/path/status/repo ids and conclusion.
4. Fetch and validate PR; gate on open/number/base ref; compute merge base; STALE check.
5. Reject protected-path changes.
6. Resolve the single non-expired `inclusiveci-evidence` artifact; download; verify length and sha256 vs digest.
7. Parse the ZIP strictly in memory; obtain the five allowlisted documents.
8. Validate every document's cross-fields against ingester-computed values.
9. Register using GitHub facts; handle `Created` / `TokenRotated` / `Conflict`.
10. Upload BASE then HEAD with the current (possibly rotated) upload token.
11. Record the Run_Key outcome; on any backend error, report and leave the Run_Key not done.

## Data Models

### Evidence documents (consumed, defined by the scanner contract)

`scan-result.json` top-level fields used for validation: `runId`, `attempt`, `repository.{id,fullName}`, `pullRequestNumber`, `side`, `commitSha`, `comparison.{baseSelection,baseSha,headSha}`, `scanner.{name,version,revision}`, `manifest.sha256`, `configurationHash`, `runStatus`. `provenance.json` fields used: `mode` (must equal `canonical`), `scanner.trustedTreeClean` (must be true). `identity.json` fields used: `run_id`, `run_attempt`, PR number, head SHA, base SHA, merge base, `runId`.

### Backend registration (produced, existing endpoint)

`POST /api/v1/runs` body: `repositoryId`, `repositoryFullName`, `installationId`, `pullRequestNumber`, `runId` (lowercase UUID), `attempt`, `baseSelection` (`MERGE_BASE`), `baseSha` (merge base), `headSha` (PR head), `manifestSha256`, `configurationHash`, `scannerRevision`. Responses, confirmed against `RunRegistrationService`/`RunRegistrationController`: `201 {uploadToken}` for a new run (`Result.Created`); `200 {uploadToken}` for a byte-identical repeat with a **rotated** token that invalidates the previous token (`Result.TokenRotated`); `409` for a conflicting registration (`Result.Conflict`); `422` on manifest mismatch. A new registration for the same PR supersedes older runs and marks their pending outbox rows SUPERSEDED in the same transaction; nothing is deleted. The ingester therefore uses only the newest token returned and, when state is lost, is safe to re-run sequentially (identical registration → rotated token → identical uploads returning `200`; outbox `ON CONFLICT`).

### Upload (produced, existing endpoint)

`PUT /api/v1/runs/{runId}/attempts/{attempt}/sides/{BASE|HEAD}` multipart parts `scanResult` and `provenance` (1 B..1 MiB) with the upload bearer token → `201` stored / `200` identical / `409` conflict / `401` unauthorized. Evaluation and outbox enqueue occur on the second side.

### Run context and UUIDv5 (`runid.ts`)

`runId` is UUIDv5 over a fixed namespace constant (documented here as a frozen literal UUID stored in `runid.ts`) and the name `"<repository_id>:<run_id>"`, matching the workflow computation. The ingester recomputes it from GitHub facts and rejects any document whose `runId` differs.

### State file (`state.ts`)

A JSON map from `"<workflow_run_id>:<run_attempt>"` to an outcome record `{ outcome: "DONE" | "<ReasonCode>", at: ISO8601 }`. Only `DONE` suppresses reprocessing. The lock file is separate and created with `O_EXCL`.

## Error Handling

- Every validation failure returns a typed `ReasonCode`; nothing is thrown across the gateway boundary for expected rejections.
- Artifact content is never executed and never extracted to disk before validation completes.
- A failed or cancelled workflow run yields `SCAN_FAILED` and no registration; the red Actions job stays visible on GitHub. Missing or incomplete evidence never produces a PASS outcome.
- Backend non-2xx responses yield `BACKEND_ERROR`; the Run_Key is not marked done, so a later run can retry safely.
- Token material is never written to logs or outcome messages.

## Testing Strategy

Dual approach. Property tests cover universal predicates and the ZIP parser across generated inputs (minimum 100 generated cases each, tagged `Feature: pr-scan-ingest, Property {n}: {text}`). Example and integration tests, using a `FakeGateway` and a fake backend, cover ordering, token rotation, locking, and end-to-end acceptance scenarios A–I. Every test task is required; acceptance scenarios A–I must all run locally and none may be skipped.

Property tests use only Node's built-in `node:test` and `node:assert/strict`. No new npm dependencies are added (no fast-check, no other property-testing library). Inputs come from deterministic generators: table-driven cases for enumerable mutations (for example, one case per metadata field, per protected-path prefix, per ZIP defect kind) combined with seeded loops driven by a small in-repo pseudo-random generator (for example a 32-bit mulberry32 or xorshift function in `test/support/prng.ts`) with a fixed seed recorded in each test file. Each failing assertion message includes the seed and iteration index so a failure reproduces exactly. The loopback property, for instance, iterates a fixed table of rejected URLs (`http://localhost:8080`, `http://LOCALHOST`, `http://127.0.0.2`, `http://127.1`, `http://0x7f.0.0.1`, `http://2130706433`, `http://0.0.0.0`, `http://[0:0:0:0:0:0:0:1]`, `http://[::ffff:127.0.0.1]`, `http://example.com`, `https://127.0.0.1`, `http://user@127.0.0.1`) plus seeded random ports and hosts, and asserts acceptance only for `http://127.0.0.1:<port>` and `http://[::1]:<port>` with valid ports. A static workflow-template test parses `inclusiveci-scan.yml` as text and asserts its security properties. The existing scanner `npm test` and backend `./mvnw clean verify` must continue to pass unchanged. All tests run offline with fixtures; GitHub access is abstracted behind `GitHubGateway`.

## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid executions of a system — essentially, a formal statement about what the system should do. Properties serve as the bridge between human-readable specifications and machine-verifiable correctness guarantees.*

### Property 1: Loopback-only backend acceptance

For any configuration whose backend URL does not have scheme `http` and host exactly `127.0.0.1` or `[::1]` (including `localhost` and any other host), `loadConfig` rejects with reason `NON_LOOPBACK_BACKEND`; for any configuration identical except with backend URL `http://127.0.0.1:<port>` or `http://[::1]:<port>` for any valid port, `loadConfig` accepts.

**Validates: Requirements 2.6**

### Property 2: Workflow metadata gate

For any workflow-run metadata record that differs from the required shape in any single field (event not `pull_request`, workflow path not the configured path, status not `completed`, `repository.id` not configured, or `head_repository.id` not equal to `repository.id`), metadata validation rejects; a record conforming in all fields is accepted.

**Validates: Requirements 3.1**

### Property 3: Conclusion gate blocks publication

For any workflow-run conclusion other than `success`, the ingester reports `scan failed - no publication` (`SCAN_FAILED`) and performs no registration call.

**Validates: Requirements 3.2, 5.1, 5.2**

### Property 4: Pull request state gate

For any pull request record violating any required condition (not open, number absent from `run.pull_requests`, or base ref not `main`), PR validation rejects; a record satisfying all conditions is accepted.

**Validates: Requirements 3.3**

### Property 5: Staleness comparison

For any pair of a current PR head SHA and a `run.head_sha` that are unequal, the ingester reports `STALE` and performs no registration; when they are equal, the stale check passes.

**Validates: Requirements 3.4, 4.6**

### Property 6: Protected-path rejection

For any set of changed file paths containing at least one path under `.github/`, `Source/scanner/`, or `Source/contracts/`, path validation rejects with `PROTECTED_PATH_CHANGED`; for any set containing none, the path check passes.

**Validates: Requirements 3.5**

### Property 7: Artifact byte and digest integrity

For any downloaded artifact bytes whose length differs from the declared `size_in_bytes` or whose sha256 differs from the declared `digest`, artifact validation rejects with `DIGEST_MISMATCH`; bytes matching both are accepted.

**Validates: Requirements 3.6**

### Property 8: ZIP safety rejection

For any ZIP byte input containing a disallowed entry name, a duplicate name, a directory or symlink entry, an absolute, parent-relative, or backslash path, an encrypted entry, an unsupported compression method, or an entry or total whose uncompressed size exceeds the configured limit, `parseEvidenceZip` rejects with `ZIP_UNSAFE` and writes nothing to disk.

**Validates: Requirements 3.7, 3.9**

### Property 9: ZIP round-trip for allowlisted evidence

For any mapping of the allowlisted entry names to byte contents within the per-entry and total limits, building a stored-or-deflate ZIP of those entries and parsing it with `parseEvidenceZip` yields exactly the original entry set with identical bytes.

**Validates: Requirements 3.7**

### Property 10: Evidence document cross-field agreement

For any evidence document whose checked field disagrees with the ingester-computed value (`runId`, `attempt`, repository id or full name, pull request number, `side`, `commitSha`, comparison base or head, `scanner.revision`, manifest sha256, `configurationHash`, provenance `mode`, `scanner.trustedTreeClean`, or presence of `runStatus`), document validation rejects with `DOC_MISMATCH`; a document agreeing on every checked field is accepted.

**Validates: Requirements 3.8**

### Property 11: State idempotence

For any state file recording a Run_Key as `DONE`, reprocessing that Run_Key is a no-op that performs no gateway reads and no backend calls.

**Validates: Requirements 4.5**
