# InclusiveCI Local Ingester

The Local Ingester takes accessibility evidence produced by an unprivileged GitHub Actions `pull_request` scan in the
controlled sandbox repository, checks every claim in it against fresh GitHub API reads and trusted constants, and only
then registers the run with the localhost InclusiveCI backend and uploads the BASE and HEAD evidence. The backend's
existing evaluation, outbox, and GitHub App Check publisher do the rest.

Read [Trust limitation](#trust-limitation) before using it. This is a team engineering choice (Option B) for a
controlled sandbox repository. It does not provide production-grade evidence authenticity.

## Architecture

```
GitHub (sandbox repository)                 Operator workstation (macOS)                Localhost
pull_request event                          Local Ingester (this package)               Backend 127.0.0.1:8080
  └─ inclusiveci-scan.yml job                 reads GitHub only through `gh api`          POST /api/v1/runs
       contents: read, no secrets             validates metadata, PR, paths,             PUT  .../sides/BASE|HEAD
       scanner from PR base SHA               artifact digest, ZIP, documents            PostgreSQL + outbox
       BASE + HEAD canonical scans   ───────▶ registers + uploads over fetch    ───────▶ Check publisher
       uploads `inclusiveci-evidence`         (loopback only)                              └─ GitHub App Check
       artifact (if: always())                                                               on the PR head SHA
```

- The workflow runs with a read-only `GITHUB_TOKEN`, `persist-credentials: false`, no secrets, no environments, and
  no `pull_request_target` or `workflow_run`. It checks out the scanner, contracts, and target manifest at the PR
  **base** SHA, never at PR-selected code. Template: [`sandbox/inclusiveci-scan.yml`](sandbox/inclusiveci-scan.yml)
  (installed in the sandbox as `.github/workflows/inclusiveci-scan.yml`; never in this team repository).
- The ingester is outbound-only. It reads GitHub through the operator's existing `gh` session
  (`execFile("gh", ["api", "--method", "GET", ...])`, argument arrays, no shell) and writes only to the backend at a
  numeric loopback URL. Nothing listens on the workstation for GitHub, and GitHub never calls the workstation.
- The only GitHub write in the whole path is the backend's GitHub App publishing the Check Run named
  `InclusiveCI accessibility` on the registered head SHA.

Source layout: `src/config.ts` (config and reason codes), `src/github/` (gateway interface and `gh` implementation),
`src/validate/` (metadata, PR, paths, artifact, documents), `src/zip/parse.ts` (strict in-memory ZIP parser),
`src/runid.ts` (UUIDv5 run id), `src/register.ts`, `src/upload.ts`, `src/state.ts` (state file and lock),
`src/ingest.ts` (orchestration), `src/cli.ts` (entry point).

## Prerequisites

- **Node 26.12.1.** The `.ts` sources run through Node's native type stripping; there is no build step and no runtime
  npm dependency. `npm ci` is only needed for `npm run typecheck` (TypeScript and `@types/node` are dev dependencies).
- **`gh` authenticated** (`gh auth status`) as an account that can read the sandbox repository, its Actions runs, and
  its artifacts (a private repository needs the `repo` scope). The ingester never prints or stores this token.
- **Backend running on `127.0.0.1:8080`** (`cd Source/backend && ./mvnw spring-boot:run`, see
  `Source/backend/README.md`) with PostgreSQL, `INCLUSIVECI_OPERATOR_TOKEN` (at least 32 characters), and the GitHub
  App settings (`INCLUSIVECI_GITHUB_APP_ID`, `INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH`) configured.
- **Operator header file**: a file outside the repository containing exactly one line
  `Authorization: Bearer <operator token>`, where the token equals the backend's `INCLUSIVECI_OPERATOR_TOKEN`. Create it
  with mode 600 (for example `umask 077` before creating it, then write the line with an editor so the token stays out
  of shell history). The ingester reads it only after every validation has passed, and neither its path nor its
  contents appear in any output.
- **Sandbox commit M on `main`**: the sandbox's `main` must be the reviewed commit M that contains the workflow and the
  trusted scanner and contracts snapshot. How M is built is described in
  [`docs/snapshot-plan.md`](docs/snapshot-plan.md). The scanner records the commit it was checked out from as
  `scanner.revision`, and that is the PR base SHA, so `main` must still equal M when the PR event fires.

## Configuration

The configuration is a JSON file passed with `--config <file>` or through the environment variable
`INCLUSIVECI_INGEST_CONFIG`. Example (contains no secrets; replace `<M>` with the 40-hex SHA of commit M and the
paths with your own):

```json
{
  "repositoryFullName": "praneeth77777/inclusiveci-sandbox",
  "repositoryId": 1476027539,
  "installationId": 186969224,
  "workflowPath": ".github/workflows/inclusiveci-scan.yml",
  "trustedRevision": "<M>",
  "trustedManifestSha256": "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac",
  "trustedConfigurationHash": "a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd",
  "backendUrl": "http://127.0.0.1:8080",
  "operatorHeaderFile": "/Users/<you>/.config/inclusiveci/operator.header",
  "statePath": "/Users/<you>/.local/state/inclusiveci/ingest-state.json",
  "lockPath": "/Users/<you>/.local/state/inclusiveci/ingest.lock",
  "limits": { "maxArtifactBytes": 5242880, "maxEntryBytes": 1048576, "maxTotalBytes": 5242880 }
}
```

Rules enforced by `loadConfig` (`src/config.ts`):

- `backendUrl` must be `http://127.0.0.1[:port]` or `http://[::1][:port]`, written literally. `localhost`, `https`,
  other `127.x.y.z` addresses, alternate spellings (`127.1`, `0x7f.0.0.1`, `[0:0:0:0:0:0:0:1]`), and userinfo are
  rejected with `NON_LOOPBACK_BACKEND`. This check runs first.
- `trustedRevision` must be 40 lowercase hex characters (the `<M>` placeholder itself is rejected), the two hashes 64
  lowercase hex characters, and `workflowPath` a `.github/workflows/<name>.yml` path.
- `statePath` and `lockPath` must differ. Their directory must exist.
- `limits` is optional. Each value may only be lowered: artifact and total at most 5 MiB, each entry at most 1 MiB.

## Commands

Run from `Source/tools/ingest`:

```sh
node src/cli.ts ingest --config <file> --run <workflow_run_id> [--break-stale-lock]
node src/cli.ts poll   --config <file> [--break-stale-lock]
npm test          # offline test suite (node --test)
npm run typecheck # needs npm ci first
```

- `ingest --run <id>` processes the latest attempt of one workflow run. Use it for deliberate, one-run-at-a-time
  operation (the demo in `docs/snapshot-plan.md` uses it).
- `poll` lists the newest 100 completed `pull_request` runs of the configured workflow and ingests the newest run per
  pull request. Older runs of the same pull request are reported `SUPERSEDED` without further reads.
- `--break-stale-lock` removes an existing lock only when it is provably stale. See
  [Single-instance lock](#single-instance-lock).

Both commands hold the single-instance lock for their whole duration. stdout gets one JSON object per run, for example
`{"workflowRunId":1,"runAttempt":1,"status":"ingested","reason":null,"registration":"created","uploadedSides":["BASE","HEAD"]}`,
or `{"status":"error","reason":...}` when nothing could be processed. `status` is `ingested`, `already-done`, or
`rejected`; `registration` is `created`, `token-rotated`, or `null`. stderr gets one human-readable line per run.
Neither stream contains the operator token, the upload token, or the operator header file path.

### Exit codes

| Code | Meaning |
|---|---|
| 0 | `ingest`: run ingested or already done. `poll`: every candidate processed without a backend error or registration conflict. |
| 1 | `ingest`: run rejected or skipped (reason code on stdout). `poll`: at least one `BACKEND_ERROR` or `REGISTRATION_CONFLICT`; other per-run rejections are normal during polling and are only reported. |
| 2 | Usage or configuration error (`CONFIG_INVALID`, `NON_LOOPBACK_BACKEND`). |
| 3 | Another instance holds the lock (`LOCK_HELD`). |
| 4 | Unexpected failure: GitHub listing failure in `poll`, unreadable or corrupt state file, or an internal error. Nothing further was registered. |

## Validation order

`src/ingest.ts` runs these steps in order and stops at the first failure with a reason code. No step before 10
contacts the backend, and artifact bytes are never written to disk or executed.

1. **Lock.** Acquire the single-instance lock (`LOCK_HELD`).
2. **State.** If the Run_Key `<workflow_run_id>:<run_attempt>` is recorded `DONE`, stop as `already-done`. With
   `poll` the attempt is known, so this happens before any GitHub read; with `ingest` it happens right after the
   workflow-run read.
3. **Workflow metadata** (fresh `GET actions/runs/{id}`): run id matches, `event` is `pull_request`, `path` equals
   `workflowPath`, `status` is `completed`, `repository.id` and `full_name` match the config, `head_repository.id`
   equals `repository.id` (fork runs are refused), `head_sha` is 40-hex. Then the conclusion must be `success`,
   otherwise `SCAN_FAILED` ("scan failed - no publication"). A requested attempt older than the current one is
   `SUPERSEDED`.
4. **Pull request** (fresh `GET pulls/{n}`): the number is listed in `run.pull_requests` (exactly one PR when the
   caller did not name one), the PR is open, its base ref is `main`, and its current `head.sha` equals `run.head_sha`
   (otherwise `STALE`). The merge base comes from the compare API (`base.sha...head.sha`).
5. **Protected paths**: every changed file across all pages of `pulls/{n}/files`, including the previous name of
   each rename, must lie outside `.github/`, `Source/scanner/`, and `Source/contracts/`. Malformed paths are treated
   as protected. More than 3000 files (the endpoint's cap) fails closed.
6. **Artifact**: exactly one non-expired artifact named `inclusiveci-evidence` whose `workflow_run.id` and
   `head_sha` match the run, `size_in_bytes` between 1 byte and `maxArtifactBytes`, and a `digest` of the form
   `sha256:<hex>`. The ZIP is downloaded into memory (download size is bounded) and its length and sha256 must equal
   `size_in_bytes` and `digest`.
7. **ZIP** (`src/zip/parse.ts`): exactly the five entries `BASE/scan-result.json`, `BASE/provenance.json`,
   `HEAD/scan-result.json`, `HEAD/provenance.json`, `identity.json`, each once; no directories, symlinks, absolute,
   `..`, backslash, or control-character names; stored or deflate only; no encryption; per-entry and total
   uncompressed limits enforced during inflation; CRC32 and local-header consistency verified; no gaps, prefixes,
   or trailing bytes.
8. **Documents** (`src/validate/documents.ts`): every checked field must equal the value the ingester computed from
   GitHub facts and config: `runId` (UUIDv5 recomputed from `"<repository_id>:<run_id>"`), `attempt`, repository id
   and full name, PR number, `side`, `commitSha` (BASE = merge base, HEAD = PR head), comparison base and head,
   `scanner.revision` = `trustedRevision`, manifest sha256, `configurationHash`, provenance `mode` = `canonical`,
   `scanner.trustedTreeClean` = `true`, and `runStatus` present (`COMPLETE`, `INCOMPLETE`, or `ERROR`). The
   `identity.json` claims are checked the same way.
9. **Re-read** the run and the PR immediately before registering: a newer attempt gives `SUPERSEDED`, a moved PR head
   gives `STALE`, a closed PR or changed base gives `PR_INVALID`.
10. **Register** `POST /api/v1/runs` with a body built only from GitHub facts and trusted config, never from the
    artifact. The operator header file is read here; an unreadable or malformed file gives `CONFIG_INVALID`.
11. **Upload** BASE, then HEAD, with the upload token from the newest registration response. The uploaded bytes are
    exactly the validated artifact bytes.
12. **Record** `DONE` for the Run_Key.

### Reason codes

| Code | Where | Meaning |
|---|---|---|
| `CONFIG_INVALID` | config load, step 10 | Configuration file unreadable, not JSON, or a field invalid; or the operator header file is unreadable or not one `Authorization: Bearer <token>` line. |
| `NON_LOOPBACK_BACKEND` | config load | `backendUrl` is not a literal numeric loopback `http` URL. |
| `METADATA_INVALID` | step 3, 9 | Workflow-run metadata wrong (event, path, status, repository, fork, SHA) or the run could not be read. |
| `SCAN_FAILED` | step 3 | Conclusion is not `success` ("scan failed - no publication"). Nothing is registered. |
| `PR_INVALID` | steps 4, 5, 9 | PR not in `run.pull_requests`, not open, base not `main`, compare or files read failed, or file list possibly truncated. |
| `STALE` | steps 4, 9 | The PR head moved since the run; the run describes an old commit. |
| `PROTECTED_PATH_CHANGED` | step 5 | The PR changes `.github/`, `Source/scanner/`, or `Source/contracts/` (or has a malformed path). |
| `ARTIFACT_INVALID` | step 6 | No, several, or an expired `inclusiveci-evidence` artifact; wrong run or head SHA; size out of range; no digest; list or download failed. |
| `DIGEST_MISMATCH` | step 6 | Downloaded length or sha256 differs from the declared `size_in_bytes` or `digest`. |
| `ZIP_UNSAFE` | step 7 | The archive breaks any rule of the strict parser, including missing or extra entries. |
| `DOC_MISMATCH` | step 8 | Invalid JSON or any checked field differs from the computed value. |
| `REGISTRATION_CONFLICT` | step 10 | Backend `409`: this run attempt is already registered with different values. |
| `BACKEND_ERROR` | steps 10, 11 | Any other backend failure: network error, timeout, `400`, `401`, `413`, `422`, `500`, or an unexpected response. |
| `SUPERSEDED` | steps 3, 9, `poll` | A newer attempt of the run, or (in `poll`) a newer run for the same PR, exists. |
| `LOCK_HELD` | step 1 | Another instance holds the lock, or a lock could not be proven stale. |

Every rejection with a known Run_Key is written to the state file for the operator's record. Only `DONE` suppresses
later processing, so a rejected run is re-evaluated in full the next time it is requested.

## Failure handling

- **Duplicates.** A Run_Key recorded `DONE` is a no-op (`already-done`, exit 0) with no backend call. If the state
  file is lost, re-running is safe: the identical registration returns `200` with a rotated token, both uploads return
  `200` (byte-identical), and the backend's outbox insert is idempotent.
- **Stale runs.** If the PR head moved after the run started, the run is `STALE` and never registered. The run for the
  new head is the one to ingest.
- **Superseded runs.** A re-run attempt replaces the older attempt; `poll` ingests only the newest run per PR. On the
  backend, a new registration for a PR marks older runs of that PR superseded and their unpublished outbox rows
  `SUPERSEDED`. Checks already published stay on their own head SHA; nothing is deleted.
- **Failed scans.** A failed or cancelled workflow run is `SCAN_FAILED`: no registration, no upload, no Check from
  InclusiveCI. The red Actions job stays visible on the PR. The ingester never turns a failed job into a result.
- **Missing or incomplete evidence.** A missing, expired, or incomplete artifact stops at `ARTIFACT_INVALID` or
  `ZIP_UNSAFE`, and inconsistent documents stop at `DOC_MISMATCH`; none of them is registered. Evidence that passes
  validation but has `runStatus` other than `COMPLETE` is evaluated by the backend as `INCONCLUSIVE`, which publishes
  a Check with conclusion `failure`. No path produces a PASS without complete, validated BASE and HEAD evidence.
- **Backend errors.** `BACKEND_ERROR` and `REGISTRATION_CONFLICT` leave the Run_Key not done, so the run can be
  retried after the cause is fixed. If BASE was stored and HEAD failed, a retry re-registers (rotating the token),
  BASE returns `200` identical, and HEAD is stored.
- **Artifact retention.** Artifacts expire after 3 days. A run not ingested within that time cannot be ingested; push
  a new commit or re-run the workflow.

## Upload token rotation and the single-instance lock

The backend returns the upload token once per registration and stores only its SHA-256. A byte-identical repeat
registration returns `200` with a **new** token that invalidates the previous one (`Source/backend/README.md`,
"Register a run"). The ingester therefore uses only the token from its own newest registration and keeps it in memory
only, wrapped so it cannot reach logs or JSON output.

Rotation is why only one ingester may run at a time. If two instances processed the same run concurrently, the
second registration would invalidate the first instance's token, and the first instance's next upload would fail with
`401`. The data would stay consistent (uploads are idempotent and the Run_Key would not be marked done), but the
outcome would be confusing. Concurrent read-modify-write of the state file could also lose a record; a lost `DONE`
only causes a harmless re-run.

### Single-instance lock

The lock file is created with `O_CREAT|O_EXCL` (mode 600) and holds `{pid, hostname, startedAt, nonce}`. A second
instance exits with `LOCK_HELD` (exit 3) and reports the holder. Release removes the file only while it still carries
the instance's own nonce. Nothing removes a lock automatically.

`--break-stale-lock` removes an existing lock only when it was written on this host by a process that no longer
exists, or when it is unreadable and older than 60 seconds. It then retries the exclusive create once. A lock whose
PID is alive (including a reused PID) or that came from another host is never broken; delete such a lock by hand only
after confirming no instance is running.

**Known race.** Breaking a stale lock is a check-then-remove sequence. The ingester re-reads the lock and compares the
nonce just before deleting it, but a window remains between that re-read and the delete. If two operators (or two
scripts) run `--break-stale-lock` at the same moment, or someone deletes the lock by hand while a breaker runs, one
breaker can delete the lock the other has just created, and both instances then run. The consequences are the ones
described above (a `401` upload failure from token rotation and a possibly lost state record), not corrupted backend
data. Use `--break-stale-lock` only from one terminal, after checking that no other ingester is running or starting.

## Trust limitation

Evidence produced by a workflow that runs on a pull request is **not cryptographically authentic**. The workflow job
runs code influenced by the PR author, and the artifact is plain JSON that the job writes itself. In particular, the
scanner runs `npm ci` and `npm run build` for the PR's component harness on the same runner and as the same user that
writes the evidence, so a malicious PR can change the evidence before it is uploaded. The ingester cannot detect a
consistent forgery: it can only check that the evidence agrees with GitHub's facts about the run and with the trusted
constants.

Two measures reduce the risk without removing it:

- The scanner, contracts, manifest, and workflow come from the PR **base** commit (reviewed commit M), and policy
  lives only in the local backend.
- The ingester rejects any PR that changes `.github/`, `Source/scanner/`, or `Source/contracts/`, rejects fork runs,
  and checks run, PR, artifact, and document identity against fresh GitHub API reads instead of artifact claims.

These measures do not prevent a malicious author who has write access to the same repository. Such an author can, for
example, ship a PR whose build step rewrites the evidence, or change `main` directly. This setup is acceptable only
for a controlled repository where every person with write access is trusted. It makes no claim of production-grade
evidence authenticity, and a passing Check from it is not proof that the scanned code is accessible.

## Free-usage prerequisites

The sandbox is intended to run at no cost. For a private repository on GitHub Free, confirm on the account's billing
page before enabling the workflow:

- The plan includes $12 of Actions compute per month and 500 MB of artifact storage.
- Either no payment method is on file, so usage beyond the included amount is blocked rather than billed, or an
  Actions budget of $0 is set with usage stopped when the budget is reached.
- Artifacts are kept for 3 days (`retention-days: 3` in the workflow). Evidence artifacts are a few kilobytes to at
  most 5 MiB, so storage use stays small.
- Each run installs dependencies and Chromium and builds and scans the harness twice. Check the billable time of the
  first run before running more.

The ingester and backend run on the workstation and use no paid infrastructure.

## Remaining verification (GitHub and Linux only)

The offline test suite runs on macOS with fixtures, a fake GitHub gateway, and a fake backend. The live PR #2 demo
in the private sandbox (base M `81dd270a399b701bf893063b019ed8b3d8bab6e0`) then exercised the GitHub and Linux side.
Identifiers, digests and versions are recorded in [`Source/docs/DEMO_EVIDENCE.md`](../../docs/DEMO_EVIDENCE.md);
the operator steps are in [`Source/docs/DEMO_RUNBOOK.md`](../../docs/DEMO_RUNBOOK.md).

**Verified on `ubuntu-24.04`** by Actions runs `46211399877` (HEAD1, BLOCK, Check `141187038054`) and `46212353075`
(HEAD2, PASS, Check `141189556312`), both attempt 1, conclusion `success`, each ingested once with `ingest --run`:

- `actions/setup-node` v7.1.0 provided Node 26.12.1 linux-x64.
- `npm ci` from the committed lockfiles succeeded in `Source/contracts` and `Source/scanner`.
- Playwright 1.65.1 installed Chromium 159.0.8154.6 with `--with-deps`, and the canonical BASE and HEAD scans
  (axe-core 4.14.1) completed on the runner.
- The canonical clean-tree check passed (`scanner.trustedTreeClean` true), and `scanner.revision` equalled M, which
  matched `trustedRevision`.
- The `git archive` builds of BASE and HEAD and the GNU coreutils staging steps worked as written.
- The ZIP produced by `actions/upload-artifact` v7.0.2 was accepted by the strict parser in `src/zip/parse.ts`, and
  the artifact API returned a `sha256:` `digest` that matched the downloaded bytes (artifacts `15289778879` and
  `15289984810`).
- `actions/checkout` v7.0.1 checked out the private repository with `persist-credentials: false`.
- A repeated `ingest --run` for an ingested run returned `already-done`.

**Still unverified:**

- `poll` has not been run live. The real `gh` output shape for `listCompletedPullRequestRuns` (the workflow-runs list
  reduced with `--jq`) is tested only against fixture output shaped after GitHub's documented responses. The live
  `poll` test was deferred for safety; the demo used `ingest --run` only.
- `poll` reads only the newest 100 completed runs of the workflow. Older runs are never candidates. This limit has not
  been exercised.
- A scan whose `runStatus` is `INCOMPLETE` or `ERROR` makes the scanner exit with code 2, which fails the job. The
  ingester then reports `SCAN_FAILED` and InclusiveCI publishes no Check for that head SHA; the only visible signal is
  the red Actions job. This fail-safe publication gap has not been closed or exercised live.
- `scanner.revision` is the PR base SHA the job checked out. Evidence matches `trustedRevision` only while the
  sandbox `main` still equals M. After `main` moves, update `trustedRevision` only after reviewing the new commit.
- There is no unattended ingestion. Actions scans start automatically on PR events, but every ingestion in the demo
  was started by the operator.
