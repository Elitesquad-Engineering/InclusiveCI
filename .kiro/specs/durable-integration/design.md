# Design Document: Durable Integration

## Overview

A Spring Boot 4.2.0 / Spring Modulith 2.2.0 application wraps the unchanged pure comparator and policy evaluator. Scan Orchestration registers trusted runs and ingests evidence; when both sides exist it calls a Spring-free Finding Evaluation facade and, in the same database transaction, stores the evaluation and enqueues one `PUBLISH_CHECK` command through GitHub Integration's queue API. A scheduled publisher in GitHub Integration claims commands and creates or updates a GitHub Check through an injectable client, with explicit retry, uncertainty and audit state.

### Research findings that shape the design

- **Spring Boot line.** Spring Boot 4.2.0 is the current release on Maven Central (3.5.x is past open-source support on this date). Boot 4 uses Jackson 3 (`tools.jackson`) for Spring MVC. The existing comparator uses Jackson 2 (`com.fasterxml`), required by networknt 2.0.8. The two coexist because the packages differ; the project keeps its own `jackson-bom` 2.22.4 and `junit-bom` imports ahead of Boot's management so existing tests are unaffected. Boot 4.2.0 manages Flyway 12.11.0, PostgreSQL JDBC 42.7.14 and JUnit 6; this design uses Boot's Flyway and driver versions.
- **JUnit version (changed during Task 4).** The plan was to keep JUnit 5.14.4. It was moved to JUnit 6.1.3 (`junit-bom` 6.1.3, the version Spring Boot 4.2.0 manages) because Spring Framework 7.1's `SpringExtension` calls `ExtensionContext.Store.computeIfAbsent(Object, Function, Class)`, which exists only in JUnit Jupiter 6; on 5.14.4 every `@SpringBootTest` fails with `NoSuchMethodError`. The existing comparator and policy tests run unchanged on JUnit 6.1.3.
- **Modulith visibility.** Spring Modulith treats each top-level package under `edu.sjsu.inclusiveci` as a module and only its base package as API. `comparison` and `policy` are therefore internal to `findingevaluation`; other modules use a facade in `edu.sjsu.inclusiveci.findingevaluation`.
- **Local database.** PostgreSQL 17.12 (Homebrew) listens on 127.0.0.1:5432 and ::1:5432 only. Databases `inclusiveci_dev` and `inclusiveci_test` are owned by `inclusiveci_migrator`; runtime role `inclusiveci_app` has no DDL rights. Both roles require SCRAM passwords and are rejected for any other database. Credentials live in `~/.config/inclusiveci/backend-db.env` (mode 600), outside Git.

## Architecture

```
POST /api/v1/runs (operator token)            PUT /api/v1/runs/{runId}/attempts/{n}/sides/{side} (upload token)
        │                                                   │
        ▼                                                   ▼
 scanorchestration.RunRegistrationService      scanorchestration.IngestionService ── one transaction ──┐
   - stores trusted run, hashed upload token     - lock run row (FOR UPDATE)                            │
   - supersedes older runs of the PR ──┐         - insert side upload (idempotent / conflict)           │
                                       │         - if both sides and no evaluation:                     │
                                       │             FindingEvaluation.evaluate(...)  (pure, unchanged)  │
                                       │             insert evaluation                                   │
                                       └──────►  githubintegration.CheckPublicationQueue.enqueue / supersede
                                                                                                         │
 githubintegration.CheckPublisher (scheduled; disabled without GitHub settings) ◄────── check_publication ┘
   claim (FOR UPDATE SKIP LOCKED + lease) → reconcile if UNCERTAIN → create or update via GitHubClient → audit
```

Module dependencies (acyclic, verified by `ApplicationModules.verify()`): `scanorchestration → findingevaluation`, `scanorchestration → githubintegration`. `githubintegration` and `findingevaluation` depend on no other module.

| Module | Base package API | Internal |
|---|---|---|
| findingevaluation | `FindingEvaluation`, `RegisteredComparison`, `EvaluatedComparison`, `TrustedContracts` | `comparison`, `comparison.json`, `policy`, `policy.json` (all existing, unchanged) |
| scanorchestration | none (HTTP only) | controllers, services, JDBC repositories, `TokenAuth` |
| githubintegration | `CheckPublicationQueue`, `PublishCheckCommand` | `CheckPublisher`, `GitHubClient`, `GitHubAppClient`, `GitHubAppJwt`, repositories |

## Components and Interfaces

### Finding Evaluation facade (Spring-free, plain Java)

```java
public record RegisteredComparison(long repositoryId, int pullRequestNumber, String runId, int attempt,
    String baseSelection, String baseSha, String headSha, String manifestSha256,
    String configurationHash, String scannerRevision) {}

public final class TrustedContracts {           // loaded once from a trusted directory
  public static TrustedContracts load(Path contractsDir);   // reads target-manifest.json + the two schemas
  public String manifestSha256();                            // sha256 of the exact manifest bytes
}

public record EvaluatedComparison(String comparisonStatus, String outcome, byte[] comparisonJson,
    byte[] decisionJson, String checkStatus, String checkConclusion, String checkTitle, String checkSummary) {}

public final class FindingEvaluation {
  public FindingEvaluation(TrustedContracts contracts);
  public EvaluatedComparison evaluate(RegisteredComparison run, byte[] baseScan, byte[] baseProvenance,
                                      byte[] headScan, byte[] headProvenance);
}
```

`evaluate` builds `ExpectedComparison` only from `run`, calls `JsonComparisonAdapter.compare`, `PolicyEvaluator.evaluate(…, PolicySnapshot.DEFAULT)`, `ResultJsonWriter`, `PolicyDecisionJsonWriter` and `CheckPresenter`. A malformed `run` (cannot build `ExpectedComparison`) throws `IllegalArgumentException`; registration validates first so this cannot happen for stored runs.

### Scan Orchestration

| Component | Responsibility |
|---|---|
| `TokenAuth` | constant-time bearer checks (`MessageDigest.isEqual`); operator token from `INCLUSIVECI_OPERATOR_TOKEN` (≥ 32 characters, otherwise every operator call is 401); upload tokens stored as SHA-256 hex |
| `RunRegistrationController` / `RunRegistrationService` | `POST /api/v1/runs`; validation identical to `ExpectedComparison` rules (SHA formats, UUID, ranges) plus `installationId ≥ 1`, `repositoryFullName` `owner/name`; manifest hash must equal `TrustedContracts.manifestSha256()`; identical repeat rotates the token, different values 409; marks older runs of the same repository+PR `superseded_at` and calls `CheckPublicationQueue.supersede(...)` |
| `UploadController` / `IngestionService` | multipart `scanResult` + `provenance`, each ≤ 1 MiB (Spring multipart limits 1 MiB / 2.5 MiB plus explicit checks); one `@Transactional` method per upload; responses: 201 stored, 200 identical repeat, 409 conflict, 401 (bad token or unknown run, indistinguishable), 413, 400 |

Ingestion transaction, per upload:
1. `SELECT … FROM comparison_run WHERE run_id=? AND attempt=? FOR UPDATE` (serializes all uploads of one run). Verify the upload token.
2. Look up an existing upload for (run, side). Same digests → return "identical" (no change). Different → 409.
3. Insert the side upload.
4. If both sides exist and no evaluation exists: `FindingEvaluation.evaluate`, insert `evaluation`, `CheckPublicationQueue.enqueue(command)`.
Any exception rolls back steps 3–4 together. Unique constraints are a second line of defense.

### GitHub Integration

| Component | Responsibility |
|---|---|
| `CheckPublicationQueue` | `enqueue(PublishCheckCommand)` inserts one `check_publication` row (`ON CONFLICT (external_id) DO NOTHING`) in the caller's transaction; `supersede(repositoryId, pullRequestNumber, keepExternalId)` marks other PENDING/UNCERTAIN/RETRY rows of that PR SUPERSEDED |
| `GitHubClient` (interface) | `create`, `update(checkRunId)`, `findByExternalId(headSha, checkName, externalId)`; returns `GitHubOutcome` = `Ok(checkRunId)` / `Retryable(status, retryAfterSeconds)` / `Ambiguous(reason)` / `Permanent(status)` / `NotFound` |
| `CheckPublisher` | `runOnce(Instant now)` (also `@Scheduled`); claims ≤ 10 due rows with `FOR UPDATE SKIP LOCKED`, sets a 2-minute lease; processes each with the state machine below; records an audit row per call |
| `GitHubAppClient` | real implementation: `GitHubAppJwt` (RS256 via `java.security.Signature`, PKCS#8 PEM), installation-token exchange and cache, JDK `HttpClient` (10 s connect, 20 s request), `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`; list uses `GET /repos/{owner}/{repo}/commits/{sha}/check-runs?check_name=…&filter=all&per_page=100` up to 3 pages |

Publisher state machine for one claimed row:

| Row state | Action | Result → next state |
|---|---|---|
| run superseded | none | SUPERSEDED |
| has `check_run_id` | `update` | Ok → PUBLISHED; Retryable → RETRY; Ambiguous → RETRY (update is idempotent); Permanent/NotFound → DEAD |
| UNCERTAIN, no id | `findByExternalId` | found → store id, then `update`; not found → `create`; Retryable/Ambiguous → stays UNCERTAIN with backoff |
| PENDING/RETRY, no id | `create` | Ok → store id, PUBLISHED; Ambiguous → UNCERTAIN; Retryable → RETRY; Permanent → DEAD |
| lease expired while IN_PROGRESS | treated as UNCERTAIN (a create may have been sent) | — |

Backoff: `min(2^attempts × 5 s, 10 min)`, or `Retry-After` when larger; after 8 attempts → DEAD with the last error code. HTTP mapping in `GitHubAppClient`: 2xx Ok; 429, 5xx → Retryable; 403 with `x-ratelimit-remaining: 0` → Retryable; timeout or I/O after the request may have been sent → Ambiguous for create, Retryable otherwise; 401/403/404/422 → Permanent. Response bodies are never stored or logged.

## Data Models

Flyway `V1__core_schema.sql` (schema `inclusiveci`, created by the setup script and owned by the migrator):

```sql
CREATE TABLE comparison_run (
  id bigserial PRIMARY KEY,
  repository_id bigint NOT NULL CHECK (repository_id >= 1),
  repository_full_name text NOT NULL,
  installation_id bigint NOT NULL CHECK (installation_id >= 1),
  pull_request_number int NOT NULL CHECK (pull_request_number >= 1),
  run_id uuid NOT NULL,
  attempt int NOT NULL CHECK (attempt BETWEEN 1 AND 100),
  base_selection text NOT NULL,
  base_sha char(40) NOT NULL, head_sha char(40) NOT NULL,
  manifest_sha256 char(64) NOT NULL, configuration_hash char(64) NOT NULL, scanner_revision char(40) NOT NULL,
  upload_token_sha256 char(64) NOT NULL,
  superseded_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (run_id, attempt),
  UNIQUE (repository_id, pull_request_number, run_id, attempt));
CREATE TABLE side_upload (
  id bigserial PRIMARY KEY,
  run_pk bigint NOT NULL REFERENCES comparison_run(id),
  side text NOT NULL CHECK (side IN ('BASE','HEAD')),
  scan_result bytea NOT NULL, scan_result_sha256 char(64) NOT NULL,
  provenance bytea NOT NULL, provenance_sha256 char(64) NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (run_pk, side));
CREATE TABLE evaluation (
  id bigserial PRIMARY KEY,
  run_pk bigint NOT NULL UNIQUE REFERENCES comparison_run(id),
  comparison_status text NOT NULL, outcome text NOT NULL,
  comparison_json bytea NOT NULL, decision_json bytea NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE check_publication (
  id bigserial PRIMARY KEY,
  external_id text NOT NULL UNIQUE,
  repository_id bigint NOT NULL, repository_full_name text NOT NULL, installation_id bigint NOT NULL,
  pull_request_number int NOT NULL, head_sha char(40) NOT NULL, check_name text NOT NULL,
  check_status text NOT NULL CHECK (check_status = 'completed'),
  conclusion text NOT NULL CHECK (conclusion IN ('success','failure')),
  title text NOT NULL CHECK (length(title) <= 255), summary text NOT NULL CHECK (length(summary) <= 65535),
  state text NOT NULL CHECK (state IN ('PENDING','IN_PROGRESS','RETRY','UNCERTAIN','PUBLISHED','DEAD','SUPERSEDED')),
  attempts int NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now(),
  lease_until timestamptz, check_run_id bigint, last_error_code text,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE check_publication_audit (
  id bigserial PRIMARY KEY, publication_id bigint NOT NULL REFERENCES check_publication(id),
  at timestamptz NOT NULL DEFAULT now(), action text NOT NULL, http_status int, outcome_code text NOT NULL);
-- immutable evidence and append-only audit for the runtime role
REVOKE UPDATE, DELETE, TRUNCATE ON side_upload, evaluation, check_publication_audit FROM inclusiveci_app;
REVOKE ALL ON flyway_schema_history FROM inclusiveci_app;
```

Database settings loader (user-approved during Task 3): `edu.sjsu.inclusiveci.DbSettings` (plain Java, in the root application package, outside every module and outside `findingevaluation`) reads `KEY=VALUE` lines from the file named by `INCLUSIVECI_DB_ENV_FILE` (default `~/.config/inclusiveci/backend-db.env`; blank lines and `#` comments ignored, optional `export ` and surrounding quotes stripped). Only `INCLUSIVECI_DB_*` keys are accepted; non-blank real environment variables override file values. Missing keys are reported by name only; values never appear in exceptions, `toString` or logs. The application registers `DbSettingsEnvironmentPostProcessor` (`META-INF/spring.factories`), which adds these values as a property source directly after the system environment, so the `${INCLUSIVECI_DB_*}` placeholders below resolve from either source. `DatabaseTestSupport` uses the same loader, requires all eight keys, targets `INCLUSIVECI_DB_TEST_NAME` only and refuses a test name equal to `INCLUSIVECI_DB_NAME`. This refines Requirement 2.4: settings still come from the environment or a local file outside Git, and the repository holds no credentials.

Configuration (`application.yaml`, no secrets): `server.address: 127.0.0.1`, `spring.datasource.url` from `INCLUSIVECI_DB_HOST/PORT/NAME`, username/password from `INCLUSIVECI_DB_APP_USER/PASSWORD`; `spring.flyway.user/password` from the migrator variables, `spring.flyway.schemas: inclusiveci`, `clean-disabled: true` (tests override for the test database only); `inclusiveci.contracts-dir`; GitHub settings `INCLUSIVECI_GITHUB_APP_ID`, `INCLUSIVECI_GITHUB_PRIVATE_KEY_PATH`, `INCLUSIVECI_GITHUB_API_URL` (default `https://api.github.com`).

## Correctness Properties

### Property 1: One logical decision per run
For any interleaving of duplicate and concurrent uploads of a run, the database holds at most one evaluation and one `check_publication` row for it.
**Validates: Requirements 4.3, 4.6, 4.7**

### Property 2: Evidence is immutable
After a side upload is stored, no request changes its bytes; a conflicting upload is rejected.
**Validates: Requirements 4.2, 4.4, 4.9**

### Property 3: Identity comes from registration
The `ExpectedComparison` used for evaluation is derived only from the registered run; uploaded documents that disagree yield INCOMPATIBLE and an INCONCLUSIVE failure Check.
**Validates: Requirements 3.2, 4.6, 4.10**

### Property 4: At most one Check per entry
A publication entry never issues a second create while a previous create may have succeeded without reconciling by `external_id` first.
**Validates: Requirements 5.3, 5.4**

## Error Handling

| Condition | Behavior |
|---|---|
| missing/invalid operator or upload token | 401, no change |
| unknown run on upload | 401, the same response as a bad token, so run IDs cannot be probed |
| part > 1 MiB or missing part | 413 / 400, no change |
| conflicting registration or upload | 409, original kept |
| evaluation throws | transaction rolled back; 500 without details; the upload can be retried |
| GitHub settings missing | publisher disabled, logged once at startup without values |
| GitHub permanent error | DEAD with `HTTP_<status>`; visible in `check_publication` and audit |
| retries exhausted | DEAD with last error code |

## Testing Strategy

JUnit Jupiter 6.1.3 + Spring Boot test + real PostgreSQL (`inclusiveci_test`). `DatabaseTestSupport` reads `INCLUSIVECI_DB_*` through `DbSettings` (environment, then the local env file) and fails the test run with a clear message if any are missing (never skipped). Each test class starts from `flyway.clean()` + `migrate()` on the test database (clean enabled only in tests). Fake `GitHubClient` with scripted outcomes and recorded calls; `GitHubAppClient` tested against a local JDK `HttpServer` stub (no internet).

| # | Scenario | Expected |
|---|---|---|
| D1 | migrations on empty test DB | all tables, constraints; app role cannot CREATE, UPDATE `side_upload`, or touch `flyway_schema_history` |
| D2 | registration without/with wrong operator token | 401, no row |
| D3 | registration with wrong manifest hash; malformed SHA | 422 / 400 |
| D4 | identical re-registration; conflicting re-registration | token rotated, same run / 409 |
| D5 | BASE then HEAD (real T14 run A) | 201, 201; evaluation BLOCK; one outbox row, conclusion failure, head_sha R1 |
| D6 | HEAD then BASE (T14 run A) | same evaluation bytes as D5 |
| D7 | identical repeat upload | 200, no new rows |
| D8 | conflicting repeat upload | 409, stored bytes unchanged |
| D9 | 8 threads upload both sides concurrently, repeated 10 times | exactly one evaluation and one outbox row per run, no 5xx |
| D10 | evaluation forced to fail (test-injected facade failure) | 500; no side row, no evaluation, no outbox row for that upload |
| D11 | restart: new application context on the same DB | registered run, uploads, evaluation and outbox survive; second upload after restart completes evaluation |
| D12 | upload with wrong upload token / other run's token / oversize part | 401 / 401 / 413 |
| D13 | T14 run B; mixed-run uploads | INCONCLUSIVE failure; INCOMPATIBLE failure |
| D14 | new run registered for the same PR | older run superseded; its pending outbox row SUPERSEDED |
| P1 | publish PENDING | create once; id stored; PUBLISHED; payload head_sha, name, external_id, status completed, conclusion |
| P2 | run again | no further GitHub calls |
| P3 | 429 with Retry-After, 503, timeout on update | RETRY with correct next time; success later |
| P4 | ambiguous create then reconcile finds match | no second create; id adopted; update sent |
| P5 | ambiguous create then reconcile finds nothing | one create after reconcile |
| P6 | crash during create (lease expires) | treated as UNCERTAIN; reconcile before create |
| P7 | 422/404 | DEAD, no retry |
| P8 | 8 retryable failures | DEAD `RETRIES_EXHAUSTED` |
| P9 | two publishers concurrently | each row processed by exactly one |
| P10 | superseded run | SUPERSEDED, no call |
| P11 | PASS / BLOCK / INCONCLUSIVE | conclusions success / failure / failure |
| P12 | audit | one row per call; no token, body or summary stored |
| G1 | `GitHubAppJwt` | RS256 header/claims, iat −60 s, exp ≤ 10 min, verifies with public key |
| G2 | `GitHubAppClient` vs stub server | token exchange and cache; status mapping; Retry-After; rate-limit 403 retryable; bodies not surfaced |
| M1 | `ApplicationModules.verify()` | no cycles, no access to internal packages |

## Open decisions

| ID | Question | Provisional choice |
|---|---|---|
| I1 | Upload authorization | per-run random token (stored hashed); GitHub Actions OIDC later (open decision 10.2) |
| I2 | Evidence files (axe JSON, screenshots) | not uploaded in this MVP; only scan result + provenance; digests remain self-reported |
| I3 | Check name | `InclusiveCI accessibility` |
| I4 | Transaction scope | evaluation runs inside the second upload's transaction (milliseconds); move to an async step if it grows |
