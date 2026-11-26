# Implementation Plan: Base-Head Comparator

## Overview

Java 21 Maven project at `Source/backend/` implementing the pure comparison engine (`edu.sjsu.inclusiveci.findingevaluation.comparison`) and the JSON adapter (`...comparison.json`) from `design.md`. Order: build scaffold, domain model, fingerprint, JSON mapping, validation, compatibility, coverage and classification, canonical writer and facade, architecture test, final Java 21 verification.

Constraints (apply in every task):
- Create or modify files only under `Source/backend/`, plus this spec's checkboxes. Do not modify `Source/scanner/`, `Source/contracts/` (manifest sha256 `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac` must stay unchanged), the harness, other specs, `.github`, or the root `.gitignore`. No Git staging, commit, push, or branch operations.
- No Spring, database, Flyway, GitHub API, HTTP client, policy, or persistence code. No network access in tests.
- Contract semantics follow `Source/contracts/src/validate.ts`; shared invariants use its rule codes.
- Never invent versions or results. Verify every exact version (Apache Maven, Maven Wrapper, Maven plugins, Jackson, JUnit 5, jqwik, `networknt/json-schema-validator`) against Maven Central or Apache at implementation time, record the source URL and checksum, and report what ran, passed, failed, or was blocked.
- Contract examples, schemas, and the manifest are read in place from `Source/contracts` via the `inclusiveci.contractsDir` system property; never copied.
- Sub-tasks marked `*` are optional jqwik property tests (each at least 100 tries, tagged `Feature: base-head-comparator, Property N: <title>`). All other sub-tasks, including the T1 to T13 example tests, are required.

## Tasks

- [x] 1. Scaffold the Maven project with a pinned, checksum-verified wrapper
  - Create `Source/backend/pom.xml` (groupId `edu.sjsu.inclusiveci`, artifactId `inclusiveci-backend`, version `0.1.0`, packaging `jar`, UTF-8), `Source/backend/.gitignore` (`target/`), `mvnw`, `mvnw.cmd`, and `.mvn/wrapper/maven-wrapper.properties`
  - Obtain the wrapper scripts from the Apache Maven Wrapper distribution; pin `distributionUrl` to an exact Apache Maven release with `distributionSha256Sum`, and `wrapperSha256Sum` if the wrapper jar type is used (prefer the script-only type, which needs no jar)
  - Pin exactly: `maven-compiler-plugin` (`release` 21), `maven-surefire-plugin` (passes `-Dinclusiveci.contractsDir=${project.basedir}/../contracts`, runs the JUnit Platform including jqwik), Jackson databind, `networknt/json-schema-validator` (decision U1, decided; verify the exact version and its format-assertion API), JUnit Jupiter, jqwik. No Spring dependency
  - Create empty package directories for `edu.sjsu.inclusiveci.findingevaluation.comparison` and `.comparison.json` under `src/main/java` and `src/test/java`
  - Acceptance checks: `./mvnw -v` shows the pinned Maven; `./mvnw -q verify` succeeds with zero tests on the installed JDK; a deliberately wrong `distributionSha256Sum` makes the wrapper fail (then restored); versions, URLs, and checksums are reported
  - _Requirements: 1.5, 16.1, 16.2, 16.3, 16.4, 17.1_

- [x] 2. Implement the domain model
  - [x] 2.1 Create the input, scan result, provenance, and output records and enums from the Data Models section
    - Nullable optional components, immutable list copies, compact constructors rejecting `null` required components
    - `ExpectedComparison` compact constructor validates SHA, sha256, UUID, attempt 1 to 100, positive IDs, and throws `IllegalArgumentException` naming the field
    - `ValidatedSideEvidence` with a package-private constructor; `ComparisonRequest`; `ComparisonResult` with `COMPARATOR_VERSION = "0.1.0"` and `FINGERPRINT_VERSION = "fp1"`; no pass/fail component
    - `Provenance` includes `withheldDiagnoses` (`WithheldDiagnosis(List<String> evidenceRefs)`), `evidenceFiles`, and `evidenceDigests` in document order
    - _Requirements: 1.3, 1.4, 2.1, 2.3, 3.6, 14.1_
  - [x] 2.2 Write unit tests for `ExpectedComparison` validation and record null-rejection
    - One malformed value per field, plus a valid construction
    - _Requirements: 2.3_
  - [ ]* 2.3 Write property test for ExpectedComparison
    - **Property 1: Expected identity rejects malformed values**
    - **Validates: Requirements 2.3**

- [x] 3. Implement the fp1 fingerprint
  - [x] 3.1 Implement `Fingerprinter.fp1(Finding)`
    - Hand-written canonical JSON for `["fp1", findingType, componentId, stateId, ruleId|scenarioId, stableTargetId]` with RFC 8259 escaping, sha256 via `MessageDigest`, output `fp1:<hex>`; rejects `UNMAPPED` findings
    - _Requirements: 9.1, 9.2, 9.3_
  - [x] 3.2 Write unit tests for the fingerprint (T-FP)
    - Known-answer test for `button-name` on `payment-button/default` computed independently in the test; changing occurrence, selector, message, helpUrl, impact, expected, observed, or evidenceRefs leaves it unchanged; changing any identity field changes it; `UNMAPPED` rejected
    - _Requirements: 9.1, 9.2, 9.3_
  - [ ]* 3.3 Write property test for the fingerprint
    - **Property 8: Fingerprint depends exactly on identity**
    - **Validates: Requirements 9.1, 9.2, 9.3**

- [x] 4. Implement JSON parsing, schema conformance, and mapping
  - [x] 4.1 Implement `StrictJson`, `ContractSchemas`, and `SchemaConformance`
    - Jackson with duplicate-key detection, UTF-8 only, trailing tokens rejected; schemas compiled from caller-supplied bytes with `networknt/json-schema-validator`, draft 2020-12, and `format` assertion enabled for `uuid`, `date-time`, `uri`; one `Problem` (`INPUT_SCHEMA_INVALID`, side, JSON Pointer) per library error; schema compile failure throws `TrustedConfigurationException`
    - _Requirements: 3.1, 3.5, 3.11, 3.14_
  - [x] 4.2 Implement `ScanResultJsonMapper` (`fromTree`, `toTree`) covering every schema 2.0.0 field
    - Timestamps kept as original strings; absent optional fields stay absent on output
    - _Requirements: 3.2, 3.3, 3.4_
  - [x] 4.3 Implement `ProvenanceJsonMapper` and `ManifestJsonMapper`
    - Provenance: require `provenanceVersion` `1.1.0` and the fields in Req 3.6 (including `withheldDiagnoses[].evidenceRefs`), map the fields the comparator reads, keep the full tree in `ParsedProvenance.raw`; failures give `PROVENANCE_INVALID`
    - Manifest: sha256 of exact bytes, schema conformance against `target-manifest.schema.json`, then the semantic rules `DUPLICATE_ID` (componentId; stateId per component; scenarioId per state) and `SCENARIO_UNDECLARED_TARGET`, skipping self-test rules; mapping to `TrustedManifest`; any failure throws `TrustedConfigurationException` naming the code
    - _Requirements: 3.6, 3.7, 3.8, 3.10, 3.12, 3.13_
  - [x] 4.4 Write unit tests for parsing and mapping, with a `ContractFiles` test helper
    - The 4 valid contract examples are schema-conformant and round-trip to equal trees; a derived result containing every optional field round-trips without loss
    - The 5 schema-layer invalid examples (`unsupported-schema-version`, `malformed-sha`, `missing-side`, `error-on-completed-target`, `unknown-property`) give `INPUT_SCHEMA_INVALID` at the pointer in `expectations.json`
    - Duplicate keys and non-JSON give `INPUT_UNPARSABLE`; the real manifest gives sha256 `80fe7a01…f2ac`, 5 components, 7 states, 3 scenarios; a tampered invalid manifest copy (in a temp directory) throws `TrustedConfigurationException`; each missing provenance field gives `PROVENANCE_INVALID`; unknown provenance fields are preserved in `raw`
    - _Requirements: 3.1, 3.2, 3.4, 3.5, 3.6, 3.7, 3.8, 3.10, 3.11, 17.1, 17.3_
  - [ ]* 4.5 Write property test for scan result round-trip
    - **Property 2: Scan result round-trip**
    - **Validates: Requirements 3.2, 3.3, 3.4**
  - [x] 4.6 Write format-assertion and trusted-manifest semantic tests (T16, T17)
    - T16: `runId` `not-a-uuid`, `startedAt` `2026-13-45T25:61:00Z`, and an `AXE_RULE` `helpUrl` `https://exa mple.com` each give `INPUT_SCHEMA_INVALID` with keyword `format` at the field's pointer (proves format assertion is active)
    - T17: manifest copies in a temp directory with a duplicate componentId, a duplicate stateId in one component, a duplicate scenarioId in one state, and a scenario stableTargetId not in stableTargets each throw `TrustedConfigurationException` with `DUPLICATE_ID` or `SCENARIO_UNDECLARED_TARGET`; a copy with only a self-test violation (for example a duplicate selfTestId) is accepted; the real manifest is never modified
    - _Requirements: 3.10, 3.12, 3.13, 3.14, 17.1, 17.3_
  - [x] 4.7 Accept integral JSON numbers exactly (architecture decision A, Req 3.4)
    - In `StrictJson`, parse floating-point literals exactly (BigDecimal, no double conversion) with bounded input size and numeric processing limits. In `ScanResultJsonMapper` and `ManifestJsonMapper`, accept a number for an integer field only if it is mathematically integral and within that field's int or long range (for example `1.0`, `1e0`, `100000001.0`); reject non-integral or out-of-range values with the existing mapping errors; use one shared rule for both mappers
    - `toTree` writes integral values as JSON integers. Update Requirement 3.4 so round-trip means semantic (value) equality, with textual equality only for documents that already use integer literals
    - Update `IntegralNumberRoundTripTest` to the new behavior and add edge cases: an id beyond 2^53 kept exact, huge exponents rejected within the limits, `1.5` still rejected by the schema, manifest `1280.0` handled by the same rule; all existing tests still pass
    - _Requirements: 3.2, 3.3, 3.4, 3.11_

- [x] 5. Implement the evidence validator
  - [x] 5.1 Implement `EvidenceValidator.validate(ScanResult, Provenance, TrustedManifest)` returning `Valid(ValidatedSideEvidence)` or `Invalid(List<Problem>)`
    - Exactly the invariants of Req 4 with the codes in the design's validator code table, which match `validate.ts`: `COVERAGE_MISSING_TARGET`, `COVERAGE_DUPLICATE_TARGET`, `COVERAGE_UNDECLARED_TARGET`, `CHECK_UNDECLARED`, `CHECK_DUPLICATE`, `CHECK_MISSING`, `CHECK_NOT_TERMINAL`, `FINDING_UNDECLARED_TARGET`, `FINDING_ON_NON_COMPLETED_TARGET`, `FINDING_AXE_DISABLED`, `FINDING_UNDECLARED_STABLE_TARGET`, `FINDING_UNDECLARED_SCENARIO`, `FINDING_SCENARIO_TARGET_MISMATCH`, `DUPLICATE_FINDING_OCCURRENCE`, `CHECK_FINDING_MISMATCH`, plus `PROVENANCE_EVIDENCE_INVALID`
    - `CHECK_FINDING_MISMATCH` on `COMPLETED` targets: `FAILED` check without Corresponding_Finding, `PASSED` check with one, finding without a `FAILED` check of its key; each mismatch reported once, as in `validate.ts`
    - `PROVENANCE_EVIDENCE_INVALID`: duplicate evidenceFiles or evidenceDigests path, digest not `^[0-9a-f]{64}$`, evidenceDigests not sorted or paths ≠ sorted evidenceFiles, finding or withheldDiagnoses evidenceRef not in evidenceFiles; metadata only, no evidence bytes and no digest recomputation
    - Collect every problem
    - _Requirements: 1.3, 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 4.8, 4.9, 4.10, 4.11, 4.12, 4.13, 4.14, 4.15, 4.16, 4.17, 4.18, 4.19, 4.20, 4.21, 4.22, 4.23, 4.24_
  - [x] 5.2 Create test helpers `ProvenanceFixtures.canonicalFor(result)` and `ExampleDerivations`
    - Canonical provenance consistent with the result (design Testing Strategy): `withheldDiagnoses` empty, unique sorted `evidenceFiles`, `evidenceDigests` with the same paths in sorted order and 64-hex digests
    - Derivations: re-side, set a target status with schema-valid error, timestamps, checks, and `runStatus`, add or remove findings while keeping check status consistent (`FAILED` iff at least one Corresponding_Finding, else `PASSED`), add a failed keyboard check with finding; every derived result must pass schema conformance and the validator unless a test breaks a rule on purpose
    - _Requirements: 17.2_
  - [x] 5.3 Write unit tests for the validator with the contract examples
    - All 6 semantic invalid examples are `Invalid` with the `expectations.json` code: `missing-coverage` (`COVERAGE_MISSING_TARGET`), `finding-on-non-completed-target`, `duplicate-occurrence`, `missing-keyboard-check` (`CHECK_MISSING`), `check-error-on-completed-target` (`CHECK_NOT_TERMINAL`), and `failed-check-without-finding` (`CHECK_FINDING_MISMATCH`); all 4 valid examples with canonical provenance are `Valid`
    - _Requirements: 4.1, 4.6, 4.7, 4.9, 4.14, 4.15, 4.25_
  - [ ]* 5.4 Write property test for invariant mutations (create `ScanPairGenerator` here or reuse it)
    - **Property 4: Broken invariants are rejected**
    - **Validates: Requirements 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 4.8, 4.9, 4.10, 4.11, 4.12, 4.13, 4.14, 4.15, 4.16, 4.17, 4.18, 4.19, 4.20, 4.21**
  - [x] 5.5 Write per-rule validator tests (T18, T19)
    - T18: duplicate evidenceFiles path, duplicate evidenceDigests path, digest `ABC`, unsorted evidenceDigests, evidenceDigests path set ≠ evidenceFiles, unlisted finding evidenceRef, unlisted withheldDiagnoses evidenceRef each give `PROVENANCE_EVIDENCE_INVALID` with side and pointer
    - T19: one derived side per rule gives exactly that code: `CHECK_UNDECLARED`, `CHECK_DUPLICATE`, `COVERAGE_DUPLICATE_TARGET`, `COVERAGE_UNDECLARED_TARGET`, `FINDING_UNDECLARED_TARGET`, `FINDING_AXE_DISABLED`, `FINDING_UNDECLARED_STABLE_TARGET`, `FINDING_UNDECLARED_SCENARIO`, `FINDING_SCENARIO_TARGET_MISMATCH`, `PASSED` check with a finding and finding with no check of its key (`CHECK_FINDING_MISMATCH`, reported once); two simultaneous breakages report both codes
    - _Requirements: 4.2, 4.3, 4.4, 4.5, 4.8, 4.10, 4.11, 4.12, 4.13, 4.16, 4.17, 4.18, 4.19, 4.20, 4.21, 4.23_

- [x] 6. Checkpoint - Ensure all tests pass
  - Ensure all tests pass, ask the user if questions arise.

- [x] 7. Implement pair compatibility
  - [x] 7.1 Implement `CompatibilityChecker` with every code in the design's compatibility table
    - One `Problem` per differing field with base, head, and expected values; timestamps ignored; field pointers into result or provenance
    - _Requirements: 2.2, 5.1, 5.2, 5.3, 5.5, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 7.1, 7.2, 7.3, 7.4, 7.5, 7.6, 7.7_
  - [x] 7.2 Write unit tests T6
    - The T1 pair has no problems; one test per catalogue mutation (including `executableOverride` true, mode `diagnostic`, relaxed preconditions, `trustedTreeClean` false, `build.kind` `app-dist`, dist hash before ≠ after, wrong expected SHA, wrong manifest sha, configuration hash mismatch, scanner revision mismatch, each toolchain field, each environment field, lockfile mismatch, build commit mismatch) asserts its code
    - _Requirements: 5.1, 5.2, 5.3, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 7.1, 7.2, 7.3, 7.4, 7.5, 7.6, 7.7_
  - [ ]* 7.3 Write property test for compatibility mutations
    - **Property 5: Any single compatibility mutation makes the pair incompatible**
    - **Validates: Requirements 2.2, 5.1, 5.2, 5.3, 5.4, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 7.1, 7.2, 7.3, 7.4, 7.5, 7.6, 7.7**

- [x] 8. Implement coverage, classification, and the engine
  - [x] 8.1 Implement `CoverageAnalyzer`
    - One entry per manifest state; comparable iff both `COMPLETED`; gap entries with statuses, error codes, and affected checks (`ERROR`, `NOT_RUN`, `MISSING`)
    - _Requirements: 8.1, 8.2, 8.3_
  - [x] 8.2 Implement `Classifier` and `ImpactChange`
    - Gap states: `UNVERIFIED` (grouped by fingerprint for `DECLARED`, per finding for `UNMAPPED`); comparable states: count table for `NEW`, `EXISTING`, `RESOLVED`, `AMBIGUOUS`, per-finding `UNMAPPED`; impacts per design step 4; evidenceRefs unions sorted and de-duplicated; occurrence and selector never used for matching
    - _Requirements: 8.4, 10.1, 10.2, 10.3, 10.4, 10.5, 10.6, 11.1, 11.2, 12.1, 12.2, 13.1, 13.2, 13.3, 13.4_
  - [x] 8.3 Implement `ComparisonEngine.compare`
    - Compatibility first (`INCOMPATIBLE` with empty coverage and findings), then coverage and classification; counts for all six classes; status and `decisionInputsComplete` per design step 5; every list sorted by the design's keys
    - _Requirements: 1.1, 1.2, 2.4, 5.4, 8.5, 14.1, 14.2, 14.3, 14.4, 15.1_
  - [x] 8.4 Write engine tests T1, T2, T3, T7, T11
    - T1 `valid-clean-base` vs `valid-button-regression` with canonical provenance and ExpectedComparison from their shared identity; T2 re-sided HEAD content on both sides; T3 `button-name` in BASE only; T7 selector/message/helpUrl changed; T11 HEAD derived from `valid-clean-base` with a FAILED `tooltip-keyboard-open` check and finding (`expected`/`observed` from `valid-keyboard-failure`), never comparing `valid-keyboard-failure` directly
    - _Requirements: 10.1, 10.2, 10.3, 10.5, 10.6, 11.2, 14.2, 14.3_
  - [x] 8.5 Write engine tests T4, T5, and the RESOLVED-with-gap check
    - T4 HEAD `payment-button/default` `TARGET_MISSING` with `button-name` in BASE gives `UNVERIFIED`, `COMPARABLE_INCOMPLETE`, false; T5 `EXECUTION_ERROR` with an `ERROR` check, and `NOT_RUN` checks, each on BASE and on HEAD, with gap entry contents asserted; RESOLVED never appears for a state with a gap
    - _Requirements: 8.2, 8.3, 8.4, 8.5, 10.4_
  - [x] 8.6 Write engine tests T8, T9, T10
    - T8 `UNMAPPED` in HEAD only and in BASE only; T9 (b,h) = (2,2), (1,2), (2,1), (2,0), (0,2) each `AMBIGUOUS` with counts and `decisionInputsComplete` false; T10 serious→critical `WORSENED`, critical→serious `IMPROVED`, unknown on one side `UNKNOWN`
    - _Requirements: 11.1, 12.1, 12.2, 13.1, 13.2, 13.3, 13.4, 14.3_
  - [ ]* 8.7 Write property test for coverage
    - **Property 7: Coverage gaps make findings unverified**
    - **Validates: Requirements 8.1, 8.2, 8.4, 8.5, 10.4**
  - [ ]* 8.8 Write property test for classification
    - **Property 9: Classification matches the count model**
    - **Validates: Requirements 10.1, 10.2, 10.3, 10.5, 10.6, 11.1, 11.2, 12.1, 12.2**
  - [ ]* 8.9 Write property test for impact change
    - **Property 10: Impact change follows the severity order**
    - **Validates: Requirements 13.1, 13.2, 13.3, 13.4**

- [ ] 9. Implement the canonical writer and the adapter facade
  - [ ] 9.1 Implement `ResultJsonWriter.write(ComparisonResult)`
    - UTF-8, sorted keys at every level, no whitespace, `null` omitted, no trailing newline
    - _Requirements: 15.2, 15.4_
  - [ ] 9.2 Implement `ComparisonResult.invalidInput` and `JsonComparisonAdapter.compare`
    - Parse and validate the manifest (throw on failure), then both sides fully, collecting problems from both; any problem returns `INVALID_INPUT` without invoking the engine (engine injectable through a constructor for tests); otherwise build `ComparisonRequest` and call the engine
    - _Requirements: 3.9, 14.4_
  - [ ] 9.3 Write facade and writer tests T12, T13, and the INVALID/INCOMPATIBLE zero-classification check
    - T12 shuffled targets, checks, findings, evidenceRefs, evidenceFiles give byte-identical output (evidenceDigests stays sorted, Req 4.20)
    - T13 at facade level: all-optional-fields result accepted; unknown property, `schemaVersion` 1.0.0, finding on non-`COMPLETED` target, duplicate occurrence, missing required check, `FAILED` check without finding, evidenceRef not in evidenceFiles each give `INVALID_INPUT` with a spy engine never invoked
    - Acceptance check: all 11 invalid contract examples, each as BASE and as HEAD, give `INVALID_INPUT` with the pointer or rule from `expectations.json` (including `invalid-failed-check-without-finding` → `CHECK_FINDING_MISMATCH`); none is accepted
    - `INVALID_INPUT` and `INCOMPATIBLE` results have zero findings and `decisionInputsComplete` false; written output has sorted keys and no timestamps
    - _Requirements: 3.5, 3.9, 4.15, 4.25, 14.4, 15.1, 15.2, 15.3, 15.4_
  - [ ]* 9.4 Write property test for adapter rejection
    - **Property 3: Non-conformant documents are rejected before the engine**
    - **Validates: Requirements 3.5, 3.9, 14.4**
  - [ ]* 9.5 Write property test for timestamp independence
    - **Property 6: Timestamps do not affect the result**
    - **Validates: Requirements 5.5, 15.4**
  - [ ]* 9.6 Write property test for result invariants
    - **Property 11: Result invariants**
    - **Validates: Requirements 2.4, 14.2, 14.3, 14.4**
  - [ ]* 9.7 Write property test for permutation invariance
    - **Property 12: Permutation invariance**
    - **Validates: Requirements 1.1, 15.1, 15.3**
  - [ ]* 9.8 Write property test for writer idempotence
    - **Property 13: Canonical writer is idempotent**
    - **Validates: Requirements 15.2**
  - [ ] 9.9 Write regression test T15 (FAILED check with dropped finding is never RESOLVED)
    - AXE case: BASE `payment-button/default` with `button-name` and AXE `FAILED`; HEAD with AXE `FAILED` and no `AXE_RULE` finding on that state
    - Keyboard case: BASE `help-tooltip/tooltip-open` with a `tooltip-keyboard-open` finding and `FAILED` check; HEAD with the check `FAILED` and the finding removed
    - Each gives `INVALID_INPUT` with a HEAD `CHECK_FINDING_MISMATCH` Problem at the check, zero classified findings, no `RESOLVED` entry, and a spy engine never invoked
    - _Requirements: 3.9, 4.15, 4.23, 14.4_

- [ ] 10. Write the architecture test (T-ARCH)
  - Scan core-package sources (`src/main/java/.../comparison/*.java`, excluding `json/`) and assert no imports of `java.io`, `java.nio.file`, `java.net`, `java.time`, `java.util.Random`, `com.fasterxml`, `com.networknt`, or `org.springframework`; assert `ComparisonResult` has no pass/fail/block/policy component; assert no `common` package exists
  - _Requirements: 1.2, 1.4, 1.5_

- [ ] 11. Final checkpoint - Verify on a real Java 21 runtime
  - With `JAVA_HOME` pointing to an installed free JDK 21 (unresolved decision U2, for example Eclipse Temurin 21), run `java -version`, `./mvnw -v`, and `./mvnw verify` in `Source/backend`; record the exact output, test counts per class (run, failed, errors, skipped), and that the manifest sha256 is unchanged. A JDK 27 build with `--release 21` does not satisfy this task. If JDK 21 is not installed, report the task as blocked
  - Ensure all tests pass, ask the user if questions arise.
  - _Requirements: 16.5_

## Notes

- Optional `*` sub-tasks are property tests. jqwik was removed from the build (architecture decision: jqwik 1.10.2 emits an anti-AI-agent usage message); the properties stay documented in `design.md` for a future PBT library choice, and the `*` sub-tasks remain optional and are not implemented now. The example tests T1 to T13, T15 to T19, T-FP, T-ARCH, and the zero-classification checks are required.
- T14 (real canonical BASE at `1e188c0` vs a demo regression HEAD), the policy evaluator, backend ingestion and authentication, persistence, and Spring wiring are future work outside this plan.
- Each task references requirement clauses for traceability; properties reference `design.md`.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1"] },
    { "id": 1, "tasks": ["2.1"] },
    { "id": 2, "tasks": ["2.2", "2.3", "3.1"] },
    { "id": 3, "tasks": ["3.2", "3.3", "4.1"] },
    { "id": 4, "tasks": ["4.2"] },
    { "id": 5, "tasks": ["4.3"] },
    { "id": 6, "tasks": ["4.4", "4.5"] },
    { "id": 7, "tasks": ["4.6", "5.1"] },
    { "id": 8, "tasks": ["5.2"] },
    { "id": 9, "tasks": ["5.3", "5.4", "5.5"] },
    { "id": 10, "tasks": ["6"] },
    { "id": 11, "tasks": ["7.1", "8.1"] },
    { "id": 12, "tasks": ["7.2", "7.3", "8.2"] },
    { "id": 13, "tasks": ["8.3"] },
    { "id": 14, "tasks": ["4.7", "8.4", "8.5", "8.6", "8.7", "8.8", "8.9"] },
    { "id": 15, "tasks": ["9.1"] },
    { "id": 16, "tasks": ["9.2"] },
    { "id": 17, "tasks": ["9.3", "9.4", "9.5", "9.6", "9.7", "9.8", "9.9", "10"] },
    { "id": 18, "tasks": ["11"] }
  ]
}
```
