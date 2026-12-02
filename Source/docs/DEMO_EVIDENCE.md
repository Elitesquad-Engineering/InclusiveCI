# InclusiveCI demonstration evidence

This file records the identifiers, digests and versions from the live InclusiveCI demonstration on a private sandbox
repository. It contains no secrets, tokens, private keys, operator header contents, or database passwords. Every value
can be re-checked with the read-only commands in [`DEMO_RUNBOOK.md`](DEMO_RUNBOOK.md) section 9.

Dates are UTC as reported by GitHub. The demonstration took place on 2026-11-28 local time (2026-11-29 UTC).

## What the demonstration shows

- A pull request event in the sandbox starts the GitHub Actions scan automatically.
- The operator then runs the Local Ingester (`Source/tools/ingest`) by hand. It validates the run and artifact against
  GitHub API reads and trusted constants, registers the run with the localhost backend, and uploads BASE and HEAD.
- The backend evaluates, writes an outbox row, and its GitHub App publishes one `InclusiveCI accessibility` Check on
  the registered head SHA.

**Artifact ingestion is operator-invoked. There is no unattended ingestion.** The scan workflow is installed only in
the sandbox repository; in the team repository the root `.github` is still a 0-byte file.

## Fixed identifiers

| Item | Value |
|---|---|
| Sandbox repository | `praneeth77777/inclusiveci-sandbox` (private), repository ID `1476027539` |
| GitHub App | `inclusiveci-sandbox-checks`, App ID `5971812` |
| App installation | `186969224`; permission Checks read/write only; selected repository only; no webhook |
| Check name | `InclusiveCI accessibility` |
| Trusted manifest sha256 | `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac` |
| Configuration hash | `a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd` |

## Sandbox commit history

| Commit | Role |
|---|---|
| `3bf22cf69354ef137f188f35fcee3fc352c72fab` | Harness-only root commit, copied from team commit `2bf8956` without `.DS_Store`. Base of PR #1. |
| `d3c5d7523596dbbf41dfc56f29f725cdb170021b` | PR #1 head: button-name regression. |
| `81dd270a399b701bf893063b019ed8b3d8bab6e0` (M) | Sandbox `main`, tree `0562d5bbd6808d255801af5fa903367adc50df62`. Adds `.github/workflows/inclusiveci-scan.yml` (blob `bed306f9f033db002f944402d8bf2bd3e919c95c`) and a source-only snapshot of `Source/scanner` and `Source/contracts` from team commit `16d93b61170fe1c71cad05c729f1e5cfe7724dd5`. Built per `Source/tools/ingest/docs/snapshot-plan.md` with team approval. Base of PR #2. |
| `13e04ad273a4a97f20217808a7bb9561c0d3c217` (HEAD1) | PR #2 commit 1: removes the payment button `aria-label`. |
| `21956006b499661b1e965251af97bafd9d83e2bd` (HEAD2) | PR #2 commit 2: restores the `aria-label` and adds one README sentence. |

## Path A: operator-invoked scans on macOS (PR #1)

| Item | Value |
|---|---|
| Pull request | #1 (Draft), BASE `3bf22cf…`, HEAD `d3c5d75…` |
| runId | `a17dc23f-715c-48de-9f52-ae8cb11cc781` |
| Scanner revision | `16d93b6` |
| Result | BLOCK: `button-name` NEW (critical); `label` EXISTING |
| Check | `141165504889`, conclusion `failure`, completed 2026-11-29T00:09:04Z |
| Duplicates | none after several publisher cycles and one backend restart |

The scans ran on the operator's workstation and the operator registered the run and uploaded both sides. No GitHub
Actions run was involved.

## Path B: automatic Actions scan, operator-invoked ingestion (PR #2)

Pull request #2 (Draft), branch `demo-regression-fix`, base M.

| Item | HEAD1 | HEAD2 |
|---|---|---|
| Head SHA | `13e04ad273a4a97f20217808a7bb9561c0d3c217` | `21956006b499661b1e965251af97bafd9d83e2bd` |
| Actions run | `46211399877`, attempt 1, `ubuntu-24.04`, `success`, 57 s | `46212353075`, attempt 1, `ubuntu-24.04`, `success`, 66 s |
| Artifact | `15289778879`, 6952 bytes | `15289984810`, 6894 bytes |
| Artifact digest | `sha256:578e9cfd16bb235f103396901a3fe71141828c7013fc57e17c5ad0a6cba827a6` | `sha256:38f4aa4be99638cc2d8bb641ed49e47c2225b3e26a6e0132c374efc86eb29d03` |
| Artifact expires | 2026-12-02T01:30:09Z | 2026-12-02T01:42:41Z |
| runId | `e42aae57-a495-52a3-b3ae-7c66e05d403c` | `e6945c8f-50f6-51e7-8b5c-e9326ea95eee` |
| Comparison status | `COMPARABLE_COMPLETE` | `COMPARABLE_COMPLETE` |
| Findings | `button-name` NEW CRITICAL (`NEW_AXE_BLOCKING_IMPACT`); `label` EXISTING CRITICAL UNCHANGED | NEW 0; `label` EXISTING |
| Outcome | BLOCK | PASS |
| Check | `141187038054`, `failure`, completed 2026-11-29T01:34:48Z | `141189556312`, `success`, completed 2026-11-29T01:45:31Z |

Registering the HEAD2 run marked the HEAD1 run superseded in the database. The Check already published on HEAD1 was
not changed and stays attached to HEAD1 only.

Both artifact ZIPs are kept outside Git at `~/inclusiveci-evidence/` on the operator workstation (directory mode 700,
files mode 400, with a `SHA256SUMS` file). Their sha256 values were checked against the digests above.

## Toolchain

| Where | Versions |
|---|---|
| GitHub runner (`ubuntu-24.04`) | Node 26.12.1 linux-x64, Playwright 1.65.1 with Chromium 159.0.8154.6, axe-core 4.14.1 |
| Operator workstation (macOS) | Java Eclipse Temurin 21.0.13.1, Maven 3.10.2 (wrapper), PostgreSQL 17.12 (Homebrew), Node 26.12.1 |

Pinned workflow actions (from the template): `actions/checkout` v7.0.1, `actions/setup-node` v7.1.0,
`actions/upload-artifact` v7.0.2, each pinned to a full commit SHA.

## Evidence by source

### (a) GitHub API verification

Read with `gh api --method GET` (read-only):

- Check runs `141165504889`, `141187038054`, `141189556312`: name `InclusiveCI accessibility`, head SHA, conclusion,
  `completed_at` and `external_id` (`inclusiveci:<runId>:1`) as listed above.
- Exactly one InclusiveCI Check per head SHA (`commits/<sha>/check-runs?check_name=InclusiveCI%20accessibility`).
- Actions runs `46211399877` and `46212353075`: event `pull_request`, path `.github/workflows/inclusiveci-scan.yml`,
  attempt 1, conclusion `success`, head SHAs HEAD1 and HEAD2.
- Artifacts `15289778879` and `15289984810`: name `inclusiveci-evidence`, size, `digest`, expiry.
- Pull requests #1 and #2: Draft, open, base and head SHAs as listed above.

### (b) PostgreSQL verification

Read on the local development database with read-only sessions (`default_transaction_read_only`), after the demo:

- 3 rows in `comparison_run`, 6 in `side_upload`, 3 in `evaluation`.
- 3 rows in `check_publication`, all `PUBLISHED`, with the three Check Run IDs above; 0 unfinished rows.
- 3 rows in `check_publication_audit`, each action `CREATE` with outcome OK.
- Evaluation details per run as in the Path A and Path B tables (comparison status, findings, outcome).
- A repeated `ingest --run` for an ingested run returned `already-done`, and the counts did not change.

### (c) Tests executed by Kiro

| Suite | Result | When |
|---|---|---|
| Local Ingester (`Source/tools/ingest`, `node --test`) | 290 passed of 290 | 2026-11-28 |
| Scanner (`Source/scanner`, `npm test`) | 162 passed of 162 | 2026-11-28 |
| Contracts (`Source/contracts`) | 39 passed of 39 | 2026-11-28 |
| Backend (`Source/backend`, `./mvnw clean verify`) | 879 tests, 0 failures | earlier run |

Final pre-commit verification: see commit message.

### (d) Previously reported results

- Path A (PR #1, Check `141165504889`) was carried out and reported before the PR #2 demo; its values above were
  re-read from the GitHub API, not re-run.
- The backend total (879 tests, 0 failures) comes from an earlier run and was not repeated for this document.

### Not tested

- The live `poll` mode of the ingester was deferred for safety. Only `ingest --run` was used.

## Limitations

- Results cover selected automated axe rules and authored keyboard scenarios for one component harness. They are not
  a WCAG certification or a conformance claim, and a PASS does not prove the code is accessible.
- There is no complete unattended ingestion. Scans are automatic; ingestion is started by the operator.
- A scan with `runStatus` `INCOMPLETE` or `ERROR` exits 2, the Actions job fails, and no InclusiveCI Check is
  published. The red job is the only signal (fail-safe gap).
- Trust rests on a controlled repository. Evidence from a PR-controlled workflow is not cryptographically authentic;
  protected-path rejection mitigates but does not prevent a malicious author with write access.
- `poll` mode was not tested live.
- The Actions artifacts expire on 2026-12-02. Local copies are kept in `~/inclusiveci-evidence/` with `SHA256SUMS`.

## Attribution and AI-use disclosure

Team Elitesquad (CMPE 272): Praneeth Kalangi, Arti Nalawade, Navya Illa, Andrew Byi. Commits in this repository on the
`Praneeth_dev` branch were authored by Praneeth Kalangi.

The implementation, tests and documentation for this work were produced with assistance from the Kiro AI coding
assistant, under the direction and review of the team member. All results reported here come from executed commands
and GitHub API or database reads recorded in this document.
