# InclusiveCI backend

Spring Boot 4.2.0 / Spring Modulith 2.2.0 application around the unchanged comparator
(`edu.sjsu.inclusiveci.findingevaluation.comparison`) and policy evaluator
(`edu.sjsu.inclusiveci.findingevaluation.policy`). It registers trusted comparison runs, accepts
BASE/HEAD evidence uploads, evaluates once both sides exist, stores the evaluation and one
`PUBLISH_CHECK` outbox row in the same transaction, and publishes a GitHub Check from that outbox.

Modules (verified by `ApplicationModules.verify()` in `ModularityTest`):

| Module | Role |
|---|---|
| `findingevaluation` | Spring-free facade (`FindingEvaluation`, `TrustedContracts`) over the existing comparator and policy code |
| `scanorchestration` | run registration, evidence ingestion, evaluation trigger (HTTP only, no public Java API) |
| `githubintegration` | outbox queue API, scheduled check publisher, GitHub App client |

Persistence is Spring JDBC (`JdbcClient`) on PostgreSQL with Flyway migrations. There is no JPA,
Hibernate, Spring Security, Redis, Kafka, queue service or Docker.

## Prerequisites

- Java 21 (Eclipse Temurin). On macOS: `export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"`. The enforcer rule accepts Java `[21,22)` only.
- Maven through the wrapper (`./mvnw`), which downloads Apache Maven 3.10.2 (checksum pinned in `.mvn/wrapper/maven-wrapper.properties`).
- PostgreSQL 17 listening on localhost (127.0.0.1 / ::1) only.
- `Source/contracts` next to this directory (the trusted manifest and schemas).

## Configuration

`src/main/resources/application.yaml` contains no secrets. Every credential comes from the
environment or a local file outside Git. Only key names are listed here.

### Database settings

| Key | Meaning |
|---|---|
| `INCLUSIVECI_DB_HOST` | database host (localhost) |
| `INCLUSIVECI_DB_PORT` | database port |
| `INCLUSIVECI_DB_NAME` | development database used by the running application |
| `INCLUSIVECI_DB_TEST_NAME` | test database; tests use only this one and refuse a value equal to `INCLUSIVECI_DB_NAME` |
| `INCLUSIVECI_DB_MIGRATOR_USER` / `INCLUSIVECI_DB_MIGRATOR_PASSWORD` | role used by Flyway (owns the schema) |
| `INCLUSIVECI_DB_APP_USER` / `INCLUSIVECI_DB_APP_PASSWORD` | runtime role (no DDL rights) |
| `INCLUSIVECI_DB_ENV_FILE` | optional path of the local settings file |

The `DbSettings` loader reads `KEY=VALUE` lines from the file named by `INCLUSIVECI_DB_ENV_FILE`,
or by default `~/.config/inclusiveci/backend-db.env` (keep it mode 600, never commit it). Blank
lines and `#` comments are ignored; an optional `export ` prefix and surrounding quotes are
stripped. Only `INCLUSIVECI_DB_*` keys are accepted. Non-blank environment variables override file
values. Missing keys are reported by name only; values never appear in messages or logs.
`DbSettingsEnvironmentPostProcessor` makes these values available to Spring, so you do not need to
source the file before running Maven or the application.

### Application settings

| Setting | Source | Notes |
|---|---|---|
| operator token | `INCLUSIVECI_OPERATOR_TOKEN` | at least 32 characters; when unset or shorter every registration call gets 401 |
| `inclusiveci.contracts-dir` | `INCLUSIVECI_CONTRACTS_DIR` | defaults to `../contracts` (relative to `Source/backend`) |
| `inclusiveci.github.app-id` | `INCLUSIVECI_GITHUB_APP_ID` | GitHub App ID |
| `inclusiveci.github.private-key-path` | `INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH` | path to the App private key as a PKCS#8 PEM file (the key stays outside the repository) |
| `inclusiveci.github.api-url` | `INCLUSIVECI_GITHUB_API_URL` | defaults to `https://api.github.com` |

The publisher and the GitHub App client exist only when both `app-id` and `private-key-path` are
set. Without them the application starts normally, stores evaluations and outbox rows, and
publishes nothing.

## Database setup (outline)

One-time setup by a PostgreSQL superuser on the local server:

1. Create two login roles with SCRAM-SHA-256 passwords: a migrator role and an application role.
2. Create a development database and a separate test database, both owned by the migrator role.
3. In each database create schema `inclusiveci` owned by the migrator role. Grant the application
   role `USAGE` on the schema and default privileges for `SELECT, INSERT, UPDATE, DELETE` on tables
   and `USAGE, SELECT` on sequences that the migrator creates. Do not grant the application role
   `CREATE` on the schema or database.
4. In `pg_hba.conf` allow these roles only for their own databases, only from 127.0.0.1/::1, with
   `scram-sha-256`.
5. Put the eight `INCLUSIVECI_DB_*` values in the local settings file described above.

Flyway runs as the migrator role (`V1__core_schema.sql`, `V2__publisher_bookkeeping.sql`). The
migrations revoke `UPDATE, DELETE, TRUNCATE` on `side_upload`, `evaluation` and
`check_publication_audit` and all rights on `flyway_schema_history` from the application role, so
evidence and audit rows are immutable at runtime. `spring.flyway.clean-disabled` is `true` in the
application; only the test support enables `clean` and only against the test database.

## Build, test, run

```sh
cd Source/backend
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"
./mvnw clean verify        # all tests, including the real-PostgreSQL tests
./mvnw spring-boot:run     # binds to 127.0.0.1:8080
```

Database tests run against the real test database and fail (never skip) when a database setting is
missing. Each database test class cleans and migrates the test database first. GitHub behavior is
tested with a deterministic fake client and with a local JDK `HttpServer` stub; no test calls the
internet.

## API

### Register a run

`POST /api/v1/runs` with `Authorization: Bearer <operator token>` and a JSON body with
`repositoryId`, `repositoryFullName` (`owner/name`), `installationId`, `pullRequestNumber`, `runId`
(lowercase UUID), `attempt` (1 to 100), `baseSelection`, `baseSha`, `headSha`, `manifestSha256`,
`configurationHash`, `scannerRevision`.

| Status | Meaning |
|---|---|
| 201 | new run; the response contains `uploadToken` once (only its SHA-256 is stored) |
| 200 | identical repeat; a new upload token replaces the previous one |
| 400 | malformed body or field |
| 401 | missing or wrong operator token; nothing stored |
| 409 | the run key is already registered with different values |
| 413 | body over 64 KiB |
| 422 | `manifestSha256` is not the SHA-256 of the trusted contracts manifest |

Registering a run marks every older run of the same repository and pull request superseded and
marks their unfinished outbox rows `SUPERSEDED`.

### Upload one side

`PUT /api/v1/runs/{runId}/attempts/{attempt}/sides/{side}` (`side` is `BASE` or `HEAD`) with
`Authorization: Bearer <upload token>` and `multipart/form-data` file parts `scanResult` and
`provenance`, each 1 byte to 1 MiB.

| Status | Meaning |
|---|---|
| 201 | stored; when this completes the run, the response also has `evaluated: true` and `outcome` |
| 200 | byte-identical repeat; nothing changed |
| 400 | wrong side, not multipart, missing or empty part |
| 401 | wrong token or unknown run (indistinguishable) |
| 409 | the side is already stored with different bytes; the original is kept |
| 413 | part larger than 1 MiB |
| 500 | evaluation failed; upload, evaluation and outbox row were rolled back together; retry is safe |

The comparison identity always comes from the registered run, never from the uploaded documents.
Invalid or incompatible evidence still produces an evaluation (`INCONCLUSIVE`, Check conclusion
`failure`).

## Check publisher

`CheckPublisher.runOnce` runs every 15 s (`inclusiveci.github.publisher.delay-ms`). It claims up to
10 due outbox rows with `FOR UPDATE SKIP LOCKED` and a 2-minute lease, then for each row:

| Row | Action | Next state |
|---|---|---|
| run superseded | no call | `SUPERSEDED` |
| has a Check Run ID | update | Ok → `PUBLISHED`; retryable or ambiguous → `RETRY`; permanent or not found → `DEAD` |
| `UNCERTAIN`, no ID | list check runs for the head SHA and check name, match `external_id` | found → adopt ID, then update; not found → create; retryable/ambiguous → stays `UNCERTAIN` |
| `PENDING` / `RETRY`, no ID | create | Ok → store ID, `PUBLISHED`; ambiguous (may have been sent) → `UNCERTAIN`; retryable → `RETRY`; permanent → `DEAD` |
| lease expired while `IN_PROGRESS` | treated as `UNCERTAIN` (a create may have been sent) | reconcile before any create |

Backoff is `min(2^attempts × 5 s, 10 min)`, or `Retry-After` when larger. After 8 attempts the row
becomes `DEAD` with `RETRIES_EXHAUSTED`. HTTP 401, 403 (not rate limited), 404 and 422 are
permanent (`DEAD`, `HTTP_<status>`). 429, 5xx and rate-limited 403 are retryable. Each row uses the
stable `external_id` `inclusiveci:<runId>:<attempt>`, check name `InclusiveCI accessibility`,
`status: completed`, conclusion `success` or `failure`, and the registered head SHA. Every GitHub
call is recorded in `check_publication_audit` (action, HTTP status, outcome code, time, resulting
state) without tokens, headers or bodies.

## Live GitHub publication: verified on a private sandbox

This backend has published three live Checks named `InclusiveCI accessibility` on the private
sandbox repository `praneeth77777/inclusiveci-sandbox` (repository ID `1476027539`), through the
GitHub App `inclusiveci-sandbox-checks` (App ID `5971812`, installation `186969224`, permission
Checks read/write only, installed on that one repository only). The automated tests still use only
a fake client and a local stub server; the live results below come from GitHub API reads.

| Check Run ID | PR | Head SHA | Conclusion | Completed (UTC) | How the evidence arrived |
|---|---|---|---|---|---|
| `141165504889` | #1 | `d3c5d7523596dbbf41dfc56f29f725cdb170021b` | `failure` (BLOCK) | 2026-11-29T00:09:04Z | scans run by the operator on macOS, registered and uploaded by the operator |
| `141187038054` | #2 | `13e04ad273a4a97f20217808a7bb9561c0d3c217` | `failure` (BLOCK) | 2026-11-29T01:34:48Z | GitHub Actions run `46211399877`, ingested by the operator with `Source/tools/ingest` |
| `141189556312` | #2 | `21956006b499661b1e965251af97bafd9d83e2bd` | `success` (PASS) | 2026-11-29T01:45:31Z | GitHub Actions run `46212353075`, ingested by the operator with `Source/tools/ingest` |

Each head SHA has exactly one InclusiveCI Check. After the demo the database held 3 runs, 6 side
uploads, 3 evaluations, 3 `PUBLISHED` outbox rows, 3 audit rows (`CREATE`, outcome OK) and no
unfinished outbox rows. Registering the HEAD2 run marked the HEAD1 run superseded in the database;
the Check already published on HEAD1 was not changed. Repeated publisher cycles and a backend
restart did not create duplicates. Full identifiers, digests and versions are in
[`Source/docs/DEMO_EVIDENCE.md`](../docs/DEMO_EVIDENCE.md), and the operator steps are in
[`Source/docs/DEMO_RUNBOOK.md`](../docs/DEMO_RUNBOOK.md).

Limits of what was shown: GitHub Actions scans run automatically on pull request events, but
artifact ingestion is started by the operator; there is no unattended ingestion. A scan that ends
`INCOMPLETE` or `ERROR` fails the Actions job, and no InclusiveCI Check is published for it. A Check
reflects selected automated rules and authored keyboard scenarios only; it is not a WCAG
conformance claim.

### Setting up publication for another repository

1. A GitHub App with the repository permission **Checks: read and write** and nothing else, no
   webhook, installed only on the selected test repository.
2. The installation ID and repository ID go into the run registration.
3. The App's private key converted to PKCS#8 PEM, stored outside the repository, and its path set
   in `INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH`, plus `INCLUSIVECI_GITHUB_APP_ID`.
4. A scan run whose uploader can reach this backend (it binds to 127.0.0.1 by default) to register
   the run and upload both sides for a real pull request head SHA. The sandbox demo used
   `Source/tools/ingest`, run on the same machine as the backend.

The scan workflow is installed only in the sandbox repository. In this team repository the root
`.github` is still a 0-byte file, not a directory; it must be replaced by a `.github/` directory
before any GitHub Actions workflow can run here.
