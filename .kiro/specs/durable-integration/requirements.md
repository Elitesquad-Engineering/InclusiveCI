# Requirements Document

## Introduction

This feature adds the smallest durable backend around the existing pure comparator and policy evaluator: a Spring Boot modular application (Spring Modulith) with PostgreSQL and Flyway that registers trusted comparison runs, accepts bounded BASE/HEAD evidence uploads, evaluates once both sides exist, stores the comparison, policy decision and a `PUBLISH_CHECK` outbox entry in one transaction, and publishes a GitHub Check through a recoverable outbox worker.

The comparator (`edu.sjsu.inclusiveci.findingevaluation.comparison`) and the policy evaluator (`edu.sjsu.inclusiveci.findingevaluation.policy`) are reused unchanged. Uploaded documents are never trusted to define the comparison identity: the `ExpectedComparison` is always built from the operator-registered run.

Out of scope: dashboards, exceptions/waivers, governance administration, new policy features, GitHub Actions workflow files (the root `.github` file stays as it is), webhooks, live publication to a real repository (blocked until a GitHub App and test repository exist), Redis, Kafka, cloud queues or paid services.

Trust note: an upload token proves only that the caller holds the token issued for that run. It does not prove the evidence came from the trusted scanner (open decision 10.2).

## Glossary

- **Backend_Application**: The Spring Boot application in `Source/backend`, main class `edu.sjsu.inclusiveci.InclusiveCiApplication`.
- **Operator**: A trusted caller holding the operator token configured through the environment.
- **Comparison_Run**: One registered (repositoryId, pullRequestNumber, runId, attempt) with its trusted expected identity.
- **Upload_Token**: A random per-run bearer token returned once at registration; only its SHA-256 is stored.
- **Side_Upload**: The stored scan-result and provenance bytes for one side (BASE or HEAD) of one Comparison_Run.
- **Evaluation**: The stored ComparisonResult JSON, PolicyDecision JSON, outcome and CheckPresentation for one Comparison_Run.
- **Outbox_Entry**: The single `PUBLISH_CHECK` command for one Evaluation.
- **Publisher**: The worker that claims Outbox_Entries and calls the GitHub_Client.
- **GitHub_Client**: The injectable interface for creating, updating and listing check runs.
- **Trusted_Contracts**: The manifest and schema files read from a configured trusted directory at startup.

## Requirements

### Requirement 1: Application structure

**User Story:** As a maintainer, I want the integration in explicit modules, so that the pure engine stays isolated.

#### Acceptance Criteria

1. THE Backend_Application SHALL be a single Maven project using Spring Boot 4.2.0 and Spring Modulith 2.2.0 with Java 21, all versions pinned through the Spring Boot and Spring Modulith BOMs or explicit properties.
2. THE Backend_Application SHALL define application modules `findingevaluation` (existing code), `scanorchestration` (registration, ingestion, evaluation) and `githubintegration` (outbox publication), verified by a Spring Modulith `ApplicationModules.verify()` test with no cycles.
3. THE existing comparator and policy packages SHALL remain free of Spring, JDBC and Jakarta imports, and their production behavior SHALL be unchanged; all existing tests SHALL still pass.
4. THE Backend_Application SHALL use Spring JDBC, not JPA or Hibernate, and SHALL add no Redis, Kafka, cloud queue, or paid dependency.

### Requirement 2: Database and migrations

**User Story:** As an operator, I want a versioned schema with least privilege, so that state is durable and the application cannot alter its own schema.

#### Acceptance Criteria

1. THE Backend_Application SHALL create its schema only through Flyway migrations under `src/main/resources/db/migration`, run as the migrator role.
2. THE Backend_Application SHALL connect at runtime as the application role, which has no DDL privilege.
3. THE schema SHALL enforce uniqueness of (repository_id, pull_request_number, run_id, attempt) for runs, (run, side) for uploads, one evaluation per run, and one outbox entry per evaluation.
4. THE Backend_Application SHALL read database settings and credentials only from environment variables and SHALL commit no credentials.

### Requirement 3: Trusted run registration

**User Story:** As an operator, I want to register the exact comparison before any evidence arrives, so that uploads cannot redefine what is compared.

#### Acceptance Criteria

1. WHEN `POST /api/v1/runs` lacks a valid operator bearer token, THE Backend_Application SHALL return 401 and change nothing; token comparison SHALL be constant-time.
2. WHEN the registration body is valid, THE Backend_Application SHALL store repositoryId, repository full name, installationId, pullRequestNumber, runId, attempt, baseSelection, baseSha, headSha, manifestSha256, configurationHash and scannerRevision, and return a new Upload_Token once.
3. WHEN manifestSha256 differs from the SHA-256 of the Trusted_Contracts manifest, THE Backend_Application SHALL reject the registration with 422.
4. WHEN an identical registration is repeated, THE Backend_Application SHALL keep the run and rotate the Upload_Token; WHEN a registration reuses the run key with different values, THE Backend_Application SHALL return 409.
5. WHEN a run is registered for a repository and pull request that already has an older registered run, THE Backend_Application SHALL mark every older run for that pull request as superseded.

### Requirement 4: Evidence ingestion

**User Story:** As the scanner workflow, I want to upload each side once, safely and in any order, so that retries never corrupt evidence.

#### Acceptance Criteria

1. THE upload endpoint `PUT /api/v1/runs/{runId}/attempts/{attempt}/sides/{side}` SHALL require the run's Upload_Token and accept multipart parts `scanResult` and `provenance`, each at most 1 MiB; violations return 401, 413 or 400 without storing anything.
2. WHEN a side is uploaded for the first time, THE Backend_Application SHALL store both documents byte-for-byte with their SHA-256 digests.
3. WHEN the same side is uploaded again with byte-identical documents, THE Backend_Application SHALL return success and change nothing.
4. WHEN the same side is uploaded again with different bytes, THE Backend_Application SHALL return 409 and keep the original.
5. THE Backend_Application SHALL accept BASE-first and HEAD-first arrival.
6. WHEN both sides are stored and no Evaluation exists, THE Backend_Application SHALL, in the same transaction as the second upload, compare with the unchanged `JsonComparisonAdapter` using the ExpectedComparison built from the registered run and the Trusted_Contracts, evaluate with `PolicySnapshot.DEFAULT`, and store the Evaluation and one Outbox_Entry.
7. WHEN concurrent uploads complete a run, THE Backend_Application SHALL create exactly one Evaluation and one Outbox_Entry.
8. IF any step of the evaluation transaction fails, THEN THE Backend_Application SHALL roll back the upload, the Evaluation and the Outbox_Entry together.
9. THE Backend_Application SHALL never overwrite a stored Side_Upload or Evaluation; a new attempt is a new Comparison_Run.
10. Invalid or incompatible evidence SHALL still produce an Evaluation (INVALID_INPUT or INCOMPATIBLE → INCONCLUSIVE), so that the pull request gets a failing Check rather than none.

### Requirement 5: Publication outbox

**User Story:** As a pull request author, I want exactly one up-to-date Check per run, even after crashes and GitHub errors.

#### Acceptance Criteria

1. THE Outbox_Entry SHALL persist the target repository, installationId, head SHA, Check name, stable `external_id` (`inclusiveci:<runId>:<attempt>`), conclusion, title, summary, status, attempt count, next attempt time, lease, last error code and GitHub Check Run ID.
2. THE Publisher SHALL claim due entries with `FOR UPDATE SKIP LOCKED` and a lease, so that two workers never publish the same entry concurrently.
3. WHEN an entry has a stored Check Run ID, THE Publisher SHALL update that Check Run; otherwise it SHALL create one and store the returned ID.
4. WHEN a create request may have reached GitHub without a confirmed response (timeout, connection error, 5xx after sending, or a lease expired during a create), THE Publisher SHALL mark the entry UNCERTAIN and, before any further create, list check runs for the head SHA and Check name and adopt the one whose `external_id` matches.
5. WHEN GitHub returns 429 or 5xx, or the request times out, THE Publisher SHALL schedule a retry with capped exponential backoff, honoring `Retry-After`, up to 8 attempts, then mark the entry DEAD with an error code.
6. WHEN GitHub returns 401, 403, 404 or 422, THE Publisher SHALL mark the entry DEAD with the status code and SHALL not retry.
7. THE Publisher SHALL record every attempt (action, HTTP status, outcome code, time) in an append-only audit table without request bodies, tokens or headers.
8. WHEN the entry's run is superseded, THE Publisher SHALL mark it SUPERSEDED and not publish.
9. THE Publisher SHALL send `status: completed` and only conclusions `success` or `failure` from the CheckPresentation, with `head_sha` equal to the run's registered head SHA.

### Requirement 6: GitHub App client

**User Story:** As an operator, I want the real client to use GitHub App installation authentication without leaking secrets.

#### Acceptance Criteria

1. THE GitHub_Client implementation SHALL authenticate with a GitHub App JWT (RS256, issued-at 60 s in the past, expiry ≤ 10 minutes) signed with a PKCS#8 private key read from a file path given by environment variable, then exchange it for an installation token.
2. THE implementation SHALL cache the installation token until 60 seconds before expiry and SHALL never log or persist tokens, the JWT or the private key.
3. THE implementation SHALL use the JDK HTTP client with connect and request timeouts and SHALL report results through a typed outcome (success with ID, retryable, ambiguous, permanent) instead of exceptions carrying response bodies.
4. WHEN GitHub App settings are absent, THE Publisher SHALL stay disabled and the application SHALL still start.

### Requirement 7: Verification

**User Story:** As a maintainer, I want real database tests, so that durability claims are evidence-based.

#### Acceptance Criteria

1. Database integration tests SHALL run against the real local PostgreSQL test database and SHALL fail, not skip, when database settings are missing.
2. Tests SHALL cover migrations, least privilege, registration auth, duplicate and conflicting uploads, BASE-first and HEAD-first arrival, concurrent completion, rollback, restart persistence, real T14 evidence end to end, and every Publisher behavior in Requirement 5 using a deterministic fake GitHub_Client.
3. `./mvnw clean verify` on Java 21 SHALL report zero failures, errors and skipped tests.
