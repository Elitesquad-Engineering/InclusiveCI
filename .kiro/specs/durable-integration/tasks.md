# Implementation Plan: Durable Integration

## Overview

Spring Boot 4.2.0 + Spring Modulith 2.2.0 + Spring JDBC + Flyway + PostgreSQL around the unchanged comparator and policy evaluator in `Source/backend`.

Constraints (apply in every task):
- Do not change production behavior of `edu.sjsu.inclusiveci.findingevaluation.comparison` or `.policy` (their files stay unmodified); the existing 771 tests must keep passing.
- Do not modify `Source/contracts/` (manifest sha256 `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`), `Source/scanner/`, `Source/examples/`, the root `.github` file, or `.kiro/project_context/`.
- No credentials in Git. Database settings (`INCLUSIVECI_DB_*`) are read by the `DbSettings` loader from the file named by `INCLUSIVECI_DB_ENV_FILE` or, by default, `~/.config/inclusiveci/backend-db.env` (never copied into the repository); environment variables override file values. Run Maven as: `export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"; ./mvnw …` in `Source/backend`.
- No JPA/Hibernate, Spring Security, Redis, Kafka, queues, Docker or paid services. No live GitHub calls in tests.
- No Git staging, commit, push or branch changes.

## Tasks

- [x] 1. Add Spring Boot and Spring Modulith to the build
  - Import `spring-boot-dependencies` 4.2.0 and `spring-modulith-bom` 2.2.0 in `dependencyManagement` after the existing `jackson-bom` 2.22.4 and `junit-bom` 5.14.4 imports so those stay authoritative; add `spring-boot-starter-web`, `spring-boot-starter-jdbc`, the Boot 4 Flyway starter/module plus `flyway-database-postgresql`, `org.postgresql:postgresql` (runtime), `spring-modulith-starter-core`, and test `spring-boot-starter-test`, `spring-modulith-starter-test`; add `spring-boot-maven-plugin` pinned by the BOM; verify every artifact and version against Maven Central and record them; keep the enforcer rules passing
  - Create `edu.sjsu.inclusiveci.InclusiveCiApplication`, `src/main/resources/application.yaml` per the design (no secrets, `server.address: 127.0.0.1`), and a Modulith test (M1) calling `ApplicationModules.of(InclusiveCiApplication.class).verify()`
  - Acceptance: `./mvnw clean verify` passes with the existing 771 tests plus M1; `dependency:tree` shows Jackson 2 still at 2.22.4 for networknt and JUnit Jupiter 5.14.4
  - Record: JUnit was later moved from 5.14.4 to 6.1.3 (`junit-bom` 6.1.3, the version Spring Boot 4.2.0 manages) because Spring Framework 7.1's `SpringExtension` calls `ExtensionContext.Store.computeIfAbsent(Object, Function, Class)`, which exists only in JUnit Jupiter 6; the JUnit Jupiter 5.14.4 acceptance item above is superseded by JUnit Jupiter 6.1.3
  - _Requirements: 1.1, 1.2, 1.3, 1.4, 2.4_

- [x] 2. Implement the Finding Evaluation facade
  - `RegisteredComparison`, `TrustedContracts`, `EvaluatedComparison`, `FindingEvaluation` in `edu.sjsu.inclusiveci.findingevaluation` exactly as the design; plain Java, no Spring
  - Tests: T14 run A through the facade → BLOCK, conclusion failure, head SHA unchanged, JSON bytes equal to the comparator/policy writers' output; run B → INCONCLUSIVE; manifest sha256 matches `80fe7a01…f2ac`
  - _Requirements: 1.2, 1.3, 4.6_

- [x] 3. Add Flyway migrations and database test support
  - `db/migration/V1__core_schema.sql` exactly as the design; `DatabaseTestSupport` that fails fast if any `INCLUSIVECI_DB_*` variable is missing and cleans/migrates the test database (clean enabled only in test configuration)
  - Tests D1 against the real PostgreSQL test database: tables and constraints exist; the app role cannot CREATE in the schema, cannot UPDATE/DELETE `side_upload`, `evaluation` or `check_publication_audit`, cannot read `flyway_schema_history`
  - _Requirements: 2.1, 2.2, 2.3, 2.4, 7.1_

- [x] 4. Implement trusted run registration
  - `TokenAuth`, `RunRegistrationController`, `RunRegistrationService`, run repository (Spring `JdbcClient`), supersession via `CheckPublicationQueue.supersede` (implement the queue's `supersede` and `enqueue` SQL here as the githubintegration API, without the publisher)
  - Tests D2, D3, D4, D14 (MockMvc + real database)
  - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5_

- [x] 5. Implement evidence ingestion, evaluation and outbox enqueue
  - `UploadController`, `IngestionService` with the per-upload transaction from the design; immutable side uploads; evaluation and outbox in the same transaction
  - Tests D5–D13 with the real T14 resources and the real database, including the 8-thread concurrency loop (D9), injected failure rollback (D10) and a second application context for restart (D11)
  - This is the Stage B verification gate: do not start Task 6 unless all Task 1–5 tests pass
  - _Requirements: 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 4.8, 4.9, 4.10, 7.2_

- [x] 6. Implement the check publisher with a fake GitHub client
  - `GitHubClient`, `GitHubOutcome`, `CheckPublisher.runOnce(Instant)` with lease claiming, the state machine, backoff, audit; `@Scheduled` wrapper enabled only when GitHub settings exist; injectable `Clock`
  - Tests P1–P12 with a deterministic fake client against the real database
  - _Requirements: 5.1, 5.2, 5.3, 5.4, 5.5, 5.6, 5.7, 5.8, 5.9_

- [x] 7. Implement the GitHub App client
  - `GitHubAppJwt`, `GitHubAppClient` (installation token exchange and cache, JDK `HttpClient`, status mapping, Retry-After, pagination up to 3 pages); private key from a PKCS#8 PEM file path in an environment variable
  - Tests G1 (generated RSA key pair) and G2 (local JDK `HttpServer` stub; no internet); assert no token, key or response body appears in exceptions, outcomes or logs
  - _Requirements: 6.1, 6.2, 6.3, 6.4_

- [-] 8. Final checkpoint - Ensure all tests pass
  - `./mvnw clean verify` on Java 21 with the database environment loaded; record exact totals (zero failures, errors, skipped), `java -version`, PostgreSQL version, that comparator/policy main files are unchanged, and the manifest sha256
  - Document run instructions (environment variables, database setup, how to run, GitHub App settings, that no live Check has been published) in `Source/backend/README.md`
  - Ensure all tests pass, ask the user if questions arise.
  - _Requirements: 7.1, 7.2, 7.3_

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1"] },
    { "id": 1, "tasks": ["2", "3"] },
    { "id": 2, "tasks": ["4"] },
    { "id": 3, "tasks": ["5"] },
    { "id": 4, "tasks": ["6", "7"] },
    { "id": 5, "tasks": ["8"] }
  ]
}
```
