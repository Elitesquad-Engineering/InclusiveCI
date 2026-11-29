# InclusiveCI demonstration runbook

This runbook takes an operator from a clean macOS machine to a published `InclusiveCI accessibility` Check on a pull
request in a controlled sandbox repository. It is the procedure behind the results recorded in
[`DEMO_EVIDENCE.md`](DEMO_EVIDENCE.md).

How the pieces run:

- **GitHub Actions scans are automatic.** Opening, reopening or pushing to a pull request against `main` in the
  sandbox starts the `inclusiveci-scan.yml` workflow, which uploads an `inclusiveci-evidence` artifact.
- **Artifact ingestion is operator-invoked.** The operator runs the Local Ingester for one workflow run at a time.
  **There is no unattended ingestion.** Nothing polls on a schedule, and GitHub never calls the workstation.
- The backend, PostgreSQL and the ingester run only on the operator workstation and listen only on loopback. The only
  GitHub write is the Check created by the backend's GitHub App.
- The scan workflow is installed only in the sandbox repository. It is **not** installed in the team repository,
  where the root `.github` is still a 0-byte file.

Never paste a token, password or private key into a command line, a chat, an issue or a commit. Files below are named
with their required permissions only; their contents are never shown in this document.

## 1. Prerequisites

| Tool | Version used in the demo | Notes |
|---|---|---|
| Java | Eclipse Temurin 21 (21.0.13.1) | The backend enforcer accepts Java `[21,22)` only. |
| Maven | 3.10.2 through `Source/backend/mvnw` | The wrapper downloads it; no separate install. |
| Node | 26.12.1 | Runs the ingester's `.ts` files through native type stripping. |
| PostgreSQL | 17 (17.12 from Homebrew) | Listening on 127.0.0.1 / ::1 only. |
| GitHub CLI | `gh`, authenticated | Needs read access to the sandbox repository, its Actions runs and artifacts (`repo` scope for a private repository). |
| GitHub account | Free plan | Actions budget set to $0 with usage stopped at the limit, or no payment method on file. See `Source/tools/ingest/README.md`, "Free-usage prerequisites". |

You also need a checkout of this repository that contains `Source/backend`, `Source/contracts` and
`Source/tools/ingest`.

Set Java 21 in each terminal that runs Maven:

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"
java -version
node --version          # v26.12.1
gh auth status
```

## 2. PostgreSQL roles and databases

Follow `Source/backend/README.md`, "Database setup (outline)". In short, as a PostgreSQL superuser on the local
server:

1. Create a migrator login role and an application login role, both with SCRAM-SHA-256 passwords.
2. Create a development database and a separate test database, both owned by the migrator role.
3. In each database create schema `inclusiveci` owned by the migrator role. Grant the application role `USAGE` on the
   schema plus default privileges `SELECT, INSERT, UPDATE, DELETE` on tables and `USAGE, SELECT` on sequences created
   by the migrator. Do not grant it `CREATE`.
4. In `pg_hba.conf` allow these roles only for their own databases, only from 127.0.0.1/::1, with `scram-sha-256`.
   Confirm `listen_addresses` is localhost only.

Flyway creates the tables when the backend first starts.

## 3. GitHub App

Create the App under the account that owns the sandbox repository (Settings → Developer settings → GitHub Apps):

1. Repository permission **Checks: Read and write**. No other repository, organization or account permissions.
2. Webhook **off** (no webhook URL, no webhook secret).
3. Install it on **Only select repositories** and choose the sandbox repository only.
4. Note the App ID and the installation ID (from the installation's settings URL). These IDs are not secrets.
5. Generate a private key. GitHub downloads it as a PKCS#1 PEM. Convert it to PKCS#8 and store it outside the
   repository:

   ```sh
   umask 077
   mkdir -p "$HOME/.config/inclusiveci"
   openssl pkcs8 -topk8 -nocrypt -in <downloaded-key>.pem -out "$HOME/.config/inclusiveci/github-app.pkcs8.pem"
   chmod 600 "$HOME/.config/inclusiveci/github-app.pkcs8.pem"
   ```

   Then delete the downloaded PKCS#1 file securely.

The demo App is `inclusiveci-sandbox-checks` (App ID `5971812`, installation `186969224`).

## 4. Protected local files

All of these live outside Git. Create them with `umask 077` and write their contents with an editor, so values stay
out of shell history. This document lists names, permissions and setting names only.

| Path | Mode | Contains (names only) |
|---|---|---|
| `~/.config/inclusiveci/` | 700 | directory for the files below |
| `~/.config/inclusiveci/backend-db.env` | 600 | the eight `INCLUSIVECI_DB_*` keys from `Source/backend/README.md` |
| `~/.config/inclusiveci/backend-operator.properties` | 600 | one key, `INCLUSIVECI_OPERATOR_TOKEN` (at least 32 characters) |
| `~/.config/inclusiveci/backend-github.properties` | 600 | two keys, `INCLUSIVECI_GITHUB_APP_ID` and `INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH` (absolute path to the PKCS#8 key) |
| `~/.config/inclusiveci/github-app.pkcs8.pem` | 600 | the GitHub App private key, PKCS#8 |
| `~/.config/inclusiveci/operator.header` | 600 | one line `Authorization: Bearer <operator token>`, same token as the backend setting |
| `~/.config/inclusiveci/ingest-sandbox.json` | 600 | ingester configuration (format in `Source/tools/ingest/README.md`, "Configuration"); its `operatorHeaderFile` points to `operator.header` |
| `~/.local/state/inclusiveci/` | 700 | ingester state file and lock file (`statePath`, `lockPath` in the configuration) |

Check permissions without printing contents:

```sh
ls -ld "$HOME/.config/inclusiveci" "$HOME/.local/state/inclusiveci"
ls -l "$HOME/.config/inclusiveci"
```

For the sandbox, `ingest-sandbox.json` uses repository `praneeth77777/inclusiveci-sandbox`, repository ID
`1476027539`, installation `186969224`, workflow path `.github/workflows/inclusiveci-scan.yml`, `trustedRevision` M
(`81dd270a399b701bf893063b019ed8b3d8bab6e0`), the trusted manifest sha256 and configuration hash from
`DEMO_EVIDENCE.md`, and `backendUrl` `http://127.0.0.1:8080`.

## 5. Sandbox preparation

Follow `Source/tools/ingest/docs/snapshot-plan.md`. It builds commit M with git plumbing as a child of the
harness-only baseline `3bf22cf…`, containing the reviewed workflow (blob `bed306f…`) as
`.github/workflows/inclusiveci-scan.yml` and source-only `Source/scanner` and `Source/contracts` trees from team commit
`16d93b6`, and fast-forwards the sandbox `main` to M. The plan's banner says "Not executed" because it was written
before the demo; for the demo it was carried out with team approval, and every push needed its own go-ahead.

Before opening a pull request, confirm read-only that `main` still equals M:

```sh
gh api --method GET repos/praneeth77777/inclusiveci-sandbox/branches/main --jq .commit.sha
```

A pull request that changes `.github/`, `Source/scanner/` or `Source/contracts/` is rejected by the ingester
(`PROTECTED_PATH_CHANGED`).

## 6. Start the backend

In its own terminal:

```sh
cd Source/backend
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"
./mvnw -q spring-boot:run "-Dspring-boot.run.arguments=--spring.config.import=file:$HOME/.config/inclusiveci/backend-operator.properties,file:$HOME/.config/inclusiveci/backend-github.properties"
```

- The backend binds to `127.0.0.1:8080` only. Database settings are read from `backend-db.env` automatically.
- To keep publishing **off**, leave `backend-github.properties` out of the import list. The backend then stores
  evaluations and outbox rows and publishes nothing.
- The Check publisher runs every 15 seconds while the backend is up.

Confirm the listener from another terminal:

```sh
lsof -nP -iTCP:8080 -sTCP:LISTEN    # expect 127.0.0.1:8080 only
```

## 7. Open or update a pull request (scan starts automatically)

Push a branch to the sandbox and open a pull request against `main`, or push a new commit to an open one. The
`pull_request` event starts the workflow; no further action is needed for the scan. Draft pull requests work.

Find the run and wait for it to complete (read-only):

```sh
R=repos/praneeth77777/inclusiveci-sandbox
gh api --method GET "$R/actions/workflows/inclusiveci-scan.yml/runs?event=pull_request&per_page=5" \
  --jq '.workflow_runs[] | [.id, .run_attempt, .head_sha, .status, .conclusion] | @tsv'
```

Proceed only when the run for the current PR head shows `completed` and `success`. A `failure` conclusion means no
evidence will be ingested and no InclusiveCI Check will be published; inspect the job log on GitHub.

## 8. Ingest the run (operator-invoked)

With the backend running:

```sh
cd Source/tools/ingest
node src/cli.ts ingest --config "$HOME/.config/inclusiveci/ingest-sandbox.json" --run <run-id>
```

- Exit 0 with `"status":"ingested"` means the run was validated, registered and both sides uploaded.
- Exit 0 with `"status":"already-done"` means this run attempt was ingested before; nothing was sent.
- Exit 1 gives a reason code on stdout (for example `STALE`, `SCAN_FAILED`, `PROTECTED_PATH_CHANGED`). The meanings
  are in `Source/tools/ingest/README.md`, "Reason codes".
- Ingest one run at a time from one terminal. The `poll` command exists but was not tested live.

Within about 15 seconds the publisher creates the Check on the run's head SHA.

## 9. Verify (read-only)

### GitHub

```sh
R=repos/praneeth77777/inclusiveci-sandbox
SHA=<head sha>
# Exactly one InclusiveCI Check per head SHA
gh api --method GET "$R/commits/$SHA/check-runs?check_name=InclusiveCI%20accessibility" \
  --jq '.total_count, (.check_runs[] | [.id, .conclusion, .completed_at, .external_id] | @tsv)'
# One Check by ID
gh api --method GET "$R/check-runs/<check-run-id>" --jq '[.id, .name, .head_sha, .conclusion, .external_id] | @tsv'
# Workflow run and artifact
gh api --method GET "$R/actions/runs/<run-id>" --jq '[.id, .run_attempt, .event, .path, .head_sha, .conclusion] | @tsv'
gh api --method GET "$R/actions/runs/<run-id>/artifacts" \
  --jq '.artifacts[] | [.id, .name, .size_in_bytes, .digest, .expires_at] | @tsv'
# Pull request
gh api --method GET "$R/pulls/<number>" --jq '[.number, .draft, .state, .base.sha, .head.sha] | @tsv'
```

### PostgreSQL

Use a read-only session as the application role on the development database. Let `psql` prompt for the password, or
use a `~/.pgpass` file with mode 600; do not put the password on the command line.

```sh
export PGOPTIONS='-c default_transaction_read_only=on'
psql -h 127.0.0.1 -U <application role> -d <development database> <<'SQL'
SHOW default_transaction_read_only;
SELECT r.pull_request_number, r.head_sha, r.attempt, r.superseded_at IS NOT NULL AS superseded,
       e.comparison_status, e.outcome
  FROM inclusiveci.comparison_run r LEFT JOIN inclusiveci.evaluation e ON e.run_pk = r.id ORDER BY r.id;
SELECT r.run_id, u.side, u.scan_result_sha256, u.provenance_sha256
  FROM inclusiveci.side_upload u JOIN inclusiveci.comparison_run r ON r.id = u.run_pk ORDER BY u.id;
SELECT external_id, head_sha, conclusion, state, check_run_id, attempts, last_error_code
  FROM inclusiveci.check_publication ORDER BY id;
SELECT publication_id, action, http_status, outcome_code, at
  FROM inclusiveci.check_publication_audit ORDER BY id;
SELECT count(*) AS unfinished FROM inclusiveci.check_publication
 WHERE state NOT IN ('PUBLISHED', 'DEAD', 'SUPERSEDED');
SQL
unset PGOPTIONS
```

After the demo the expected values were 3 runs, 6 uploads, 3 evaluations, 3 `PUBLISHED` publications, 3 audit rows
with action `CREATE` and outcome OK, and 0 unfinished rows.

## 10. Stop the backend

Press `Ctrl-C` in the backend terminal, then confirm nothing listens on port 8080:

```sh
lsof -nP -iTCP:8080 -sTCP:LISTEN    # expect no output
```

Stopping the backend leaves published Checks and database rows in place. Due outbox rows are picked up on the next
start.

## Limitations

- Results cover selected automated axe rules and authored keyboard scenarios only. They are not a WCAG certification
  or a conformance claim.
- There is no complete unattended ingestion. Each ingestion is started by the operator.
- A scan whose `runStatus` is `INCOMPLETE` or `ERROR` exits 2, the job fails, and InclusiveCI publishes no Check for
  that head SHA. The red Actions job is the only signal (fail-safe gap).
- This setup assumes a controlled repository in which everyone with write access is trusted. Evidence from a
  PR-controlled workflow is not cryptographically authentic; protected-path rejection mitigates but does not prevent
  a malicious same-repository author.
- `poll` mode has not been tested live.
- Artifacts are kept for 3 days. The demo artifacts expire on 2026-12-02; local copies are retained at
  `~/inclusiveci-evidence/` with `SHA256SUMS`.

## Attribution and AI-use disclosure

Team Elitesquad (CMPE 272): Praneeth Kalangi, Arti Nalawade, Navya Illa, Andrew Byi. Commits in this repository on the
`Praneeth_dev` branch were authored by Praneeth Kalangi.

The implementation, tests and documentation for this work were produced with assistance from the Kiro AI coding
assistant, under the direction and review of the team member. All reported results come from executed commands and
GitHub API or database reads recorded in [`DEMO_EVIDENCE.md`](DEMO_EVIDENCE.md).
