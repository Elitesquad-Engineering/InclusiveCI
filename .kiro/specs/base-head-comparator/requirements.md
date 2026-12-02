# Requirements Document

## Introduction

The base-head comparator is the first Finding Evaluation component of the InclusiveCI backend (engineering context section 11, step 3). It takes the BASE and HEAD scan results (contract schema `2.0.0`) of one comparison run, each with its scanner provenance sidecar (`provenanceVersion` `1.1.0`), plus the trusted target manifest (`1.0.0`, sha256 `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`) and the expected run identity from trusted orchestration. It decides whether the pair is comparable, records coverage per manifest state, fingerprints findings, and classifies them as New, Existing, Resolved, or one of three review classes. It produces no pass/fail decision.

Scope of this first implementation: a pure comparison engine, a separate JSON adapter with input validation, a deterministic result writer, and JUnit 5 tests that read the contract examples in place. Out of scope: Spring application startup, PostgreSQL and Flyway, GitHub APIs, policy evaluation, persistence, backend upload ingestion and authentication, demo branches, CI workflows, real BASE/HEAD demo evidence (test T14), and any change to the scanner, contracts, manifest, schema, or harness.

Self-reported provenance is checked for canonical consistency only. It does not prove that the scan executed authentically and does not authenticate the uploader. The comparator never receives evidence file bytes, so it cannot recompute evidence digests; it checks evidence metadata for internal consistency only. Evidence byte verification, trusted ingestion, and uploader authentication are a separate integration responsibility (open decision 10.2).

Contract semantics follow `Source/contracts/src/validate.ts`. Where this comparator enforces a semantic rule that the contract validator also enforces, it uses the same rule code.

## Glossary

- **Comparison_Engine**: The pure component `ComparisonEngine.compare(ComparisonRequest) -> ComparisonResult` operating only on typed, validated domain objects.
- **Json_Adapter**: The component that parses JSON scan results, provenance sidecars, and the manifest, establishes schema conformance, maps them to the domain model, and serializes them back.
- **Evidence_Validator**: The validation step, run by the Json_Adapter before the Comparison_Engine, that enforces the input invariants comparison relies on.
- **Result_Writer**: The canonical JSON writer for Comparison_Result.
- **Comparison_Request**: The engine input: Expected_Comparison, BASE Side_Evidence, HEAD Side_Evidence, and the Trusted_Manifest.
- **Expected_Comparison**: Run identity supplied by trusted orchestration (run registration), never read from uploaded results: repositoryId, pullRequestNumber, runId, attempt, baseSelection, baseSha, headSha, manifestSha256, configurationHash, scannerRevision.
- **Side_Evidence**: One validated scan result plus its provenance sidecar for one side (`BASE` or `HEAD`).
- **Trusted_Manifest**: The parsed target manifest and the sha256 of its exact bytes.
- **Comparison_Result**: The engine output (structure in Requirement 14).
- **Problem**: An entry `{code, field, side?, baseValue?, headValue?, expectedValue?}` describing one validation or compatibility failure.
- **Comparable_State**: A manifest state whose target is `COMPLETED` on both sides.
- **Coverage_Gap**: A manifest state that is not a Comparable_State.
- **Required_Checks**: For a manifest state, one `AXE` check when `axe` is true and one `KEYBOARD_SCENARIO` check per declared keyboard scenario, and no other checks.
- **Corresponding_Finding**: For an `AXE` check of a state, any `AXE_RULE` finding of the same side and state; for a `KEYBOARD_SCENARIO` check with scenarioId s, any `KEYBOARD_SCENARIO` finding of the same side and state with scenarioId s. Both `DECLARED` and `UNMAPPED` findings count.
- **Evidence_Metadata**: The provenance fields evidenceFiles, evidenceDigests, and withheldDiagnoses[].evidenceRefs, plus the evidenceRefs of the scan result findings.
- **Contract_Validator**: The TypeScript validator `Source/contracts/src/validate.ts`, the source of truth for contract semantic rules and their codes.
- **Finding_Identity**: findingType, componentId, stateId, ruleId (AXE_RULE) or scenarioId (KEYBOARD_SCENARIO), targetMapping, and stableTargetId when targetMapping is `DECLARED`.
- **Fingerprint**: The fp1 value defined in Requirement 9; computed for `DECLARED` findings only.
- **Fingerprint_Group**: All `DECLARED` findings of one side pair that share a Fingerprint, with counts b (BASE) and h (HEAD).
- **Classification**: One of `NEW`, `EXISTING`, `RESOLVED`, `AMBIGUOUS`, `UNMAPPED`, `UNVERIFIED`.
- **Canonical_Provenance**: A provenance sidecar with mode `canonical`, empty relaxedCanonicalPreconditions, trustedTreeClean true, build kind `scanner-build`, and equal dist tree hashes before and after.
- **Backend_Project**: The Maven project at `Source/backend/` (`pom.xml`, Maven Wrapper).

## Requirements

### Requirement 1: Pure engine and separation of concerns

**User Story:** As a backend developer, I want comparison logic isolated from I/O and frameworks, so that it is deterministic and testable without infrastructure.

#### Acceptance Criteria

1. THE Comparison_Engine SHALL compute the Comparison_Result solely from the Comparison_Request.
2. THE Comparison_Engine SHALL operate without file, network, database, clock, or random-number access and without Spring or JSON library types in its API.
3. THE Comparison_Engine SHALL accept Side_Evidence only in the validated form produced by the Evidence_Validator.
4. THE Comparison_Result SHALL contain no pass, fail, block, or policy decision field.
5. THE Backend_Project SHALL place the Comparison_Engine, domain model, and Comparison_Result in package `edu.sjsu.inclusiveci.findingevaluation.comparison` and the Json_Adapter in package `edu.sjsu.inclusiveci.findingevaluation.comparison.json`, with no shared `common` package.

### Requirement 2: Comparison inputs

**User Story:** As an orchestrator, I want the expected run identity to come from run registration, so that uploaded results cannot define what they are compared against.

#### Acceptance Criteria

1. THE Comparison_Request SHALL contain one Expected_Comparison, one BASE Side_Evidence, one HEAD Side_Evidence, and one Trusted_Manifest.
2. THE Comparison_Engine SHALL use Expected_Comparison values as the reference for run identity, revisions, manifest hash, configuration hash, and scanner revision.
3. IF an Expected_Comparison is constructed with a malformed value (SHA not 40-character lowercase hex, sha256 not 64-character lowercase hex, runId not a UUID, attempt outside 1 to 100, non-positive repositoryId or pullRequestNumber, or unknown baseSelection), THEN THE Expected_Comparison SHALL reject construction with an exception naming the field.
4. THE Comparison_Result SHALL echo every Expected_Comparison field.

### Requirement 3: JSON adapter and schema conformance

**User Story:** As a backend developer, I want the adapter to accept every valid schema 2.0.0 result without loss, so that legitimate contract fields are never rejected or dropped.

#### Acceptance Criteria

1. WHEN a scan result JSON document is provided, THE Json_Adapter SHALL establish conformance with `Source/contracts/scan-result.schema.json` (schema `2.0.0`) before mapping the document.
2. WHEN a schema-conformant scan result is provided, THE Json_Adapter SHALL map every schema field into the domain model, including optional fields `helpUrl`, `selector`, `expected`, `observed`, target and check `error`, target timestamps, `toolchain`, and `repository.fullName`.
3. THE Json_Adapter SHALL serialize a mapped scan result back to a JSON tree.
4. FOR ALL schema-conformant scan results, parsing then serializing SHALL produce a JSON tree semantically equal to the input tree (equal values, numbers compared exactly), with every integer field written as a JSON integer literal; the output SHALL equal the input tree exactly when every integer field of the input is written as an integer literal (round-trip property). An integral number written in non-integer form (for example `1.0`, `1e0`, `1280.0`) at an integer-typed schema location SHALL be normalized to the exact integer before schema conformance, so that it is accepted as that integer and schema `minimum` and `maximum` apply to its exact value.
5. IF a scan result is unparsable, has a `schemaVersion` other than `2.0.0`, contains an unknown property, has a number at an integer-typed location outside the numeric limits of Requirement 3.11 (`INPUT_NUMBER_OUT_OF_LIMITS`), or otherwise fails schema conformance, THEN THE Json_Adapter SHALL return a Comparison_Result with status `INVALID_INPUT` and a Problem naming the side and the failing JSON Pointer.
6. WHEN a provenance JSON document is provided, THE Json_Adapter SHALL require `provenanceVersion` `1.1.0` and the fields mode, relaxedCanonicalPreconditions, scanner, dependencies, build, configurationHash, withheldDiagnoses (each entry with an evidenceRefs string array), evidenceFiles, and evidenceDigests, and SHALL preserve every other field without interpretation.
7. IF a provenance document is unparsable, has another `provenanceVersion`, or lacks or mistypes a required field, THEN THE Json_Adapter SHALL return a Comparison_Result with status `INVALID_INPUT`.
8. WHEN the trusted manifest bytes are provided, THE Json_Adapter SHALL compute their sha256, establish conformance with `Source/contracts/target-manifest.schema.json`, and map components, states, axe flags, keyboard scenarios, stable targets, and environment.
9. IF the Json_Adapter returns `INVALID_INPUT`, THEN THE Json_Adapter SHALL return without invoking the Comparison_Engine.
10. IF the trusted manifest is unparsable, fails conformance with its schema, or violates a rule of Requirement 3.12, THEN THE Json_Adapter SHALL throw a configuration exception naming the failing rule code and produce no Comparison_Result, because an invalid trusted manifest is a configuration error and not evidence.
11. WHEN parsing any JSON document, THE Json_Adapter SHALL reject duplicate object keys as unparsable, SHALL parse numbers exactly without conversion through binary floating point, and SHALL reject, before schema conformance, a non-integer-literal number at an integer-typed location of the scan result or trusted manifest whose precision exceeds 40 digits, whose absolute scale exceeds 20, or whose integer part exceeds 40 digits (`INPUT_NUMBER_OUT_OF_LIMITS` for a scan result; `MANIFEST_NUMBER_OUT_OF_LIMITS` configuration exception for the trusted manifest). Numbers at other locations, including provenance fields, SHALL be left unchanged.
12. WHEN the trusted manifest conforms to its schema, THE Json_Adapter SHALL verify the comparison-relevant semantic rules of the Contract_Validator `validateManifest`: componentId values are unique (`DUPLICATE_ID`), stateId values are unique within a component (`DUPLICATE_ID`), scenarioId values are unique within a state (`DUPLICATE_ID`), and each keyboard scenario's stableTargetId is one of its component's stableTargets (`SCENARIO_UNDECLARED_TARGET`), so that every (componentId, stateId) pair identifies exactly one manifest state.
13. THE Json_Adapter SHALL exclude the self-test rules of `validateManifest` (duplicate selfTestId and every `SELF_TEST_*` code) from trusted manifest validation, because self-tests do not affect comparison.
14. THE Json_Adapter SHALL establish schema conformance with JSON Schema Draft 2020-12 with format assertion enabled, so that a value violating a `uuid`, `date-time`, or `uri` format keyword fails conformance.

### Requirement 4: Input invariants

**User Story:** As a backend developer, I want the invariants comparison depends on enforced before comparison, so that the engine never classifies malformed evidence.

#### Acceptance Criteria

Coverage shape:

1. IF a side's targets contain no record for a Trusted_Manifest state, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `COVERAGE_MISSING_TARGET`.
2. IF a side's targets contain more than one record for one Trusted_Manifest state, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `COVERAGE_DUPLICATE_TARGET`.
3. IF a side's targets contain a record for a state not declared in the Trusted_Manifest, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `COVERAGE_UNDECLARED_TARGET`.

Check shape:

4. IF a target contains a check that is not one of its state's Required_Checks, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_UNDECLARED`.
5. IF a target contains one Required_Check more than once, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_DUPLICATE`.
6. IF a `COMPLETED` target lacks one of its state's Required_Checks, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_MISSING`.
7. IF a `COMPLETED` target contains a check whose status is neither `PASSED` nor `FAILED`, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_NOT_TERMINAL`.

Finding relationships:

8. IF a finding references a (componentId, stateId) not declared in the Trusted_Manifest, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `FINDING_UNDECLARED_TARGET`.
9. IF a finding references a declared state whose target on that side is not `COMPLETED`, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `FINDING_ON_NON_COMPLETED_TARGET`.
10. IF an `AXE_RULE` finding references a state whose `axe` flag is false, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `FINDING_AXE_DISABLED`.
11. IF a `DECLARED` finding's stableTargetId is not one of its component's stableTargets, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `FINDING_UNDECLARED_STABLE_TARGET`.
12. IF a `KEYBOARD_SCENARIO` finding's scenarioId is not declared for its state, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `FINDING_UNDECLARED_SCENARIO`.
13. IF a `KEYBOARD_SCENARIO` finding's stableTargetId differs from the stableTargetId its declared scenario drives, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `FINDING_SCENARIO_TARGET_MISMATCH`.
14. IF two findings of one side share Finding_Identity and occurrence, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `DUPLICATE_FINDING_OCCURRENCE`.

Check and finding consistency:

15. IF a check of a `COMPLETED` target has status `FAILED` and the side has no Corresponding_Finding for that check, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_FINDING_MISMATCH`.
16. IF a check of a `COMPLETED` target has status `PASSED` and the side has at least one Corresponding_Finding for that check, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_FINDING_MISMATCH`.
17. IF a finding on a `COMPLETED` target has no declared check of its type on its state (`AXE` for `AXE_RULE`, `KEYBOARD_SCENARIO` with the same scenarioId for `KEYBOARD_SCENARIO`) whose status is `FAILED`, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `CHECK_FINDING_MISMATCH`.

Provenance evidence metadata:

18. IF a provenance's evidenceFiles contains one path more than once, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `PROVENANCE_EVIDENCE_INVALID`.
19. IF a provenance's evidenceDigests contains one path more than once, or an entry whose sha256 does not match `^[0-9a-f]{64}$`, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `PROVENANCE_EVIDENCE_INVALID`.
20. IF a provenance's evidenceDigests is not sorted ascending by path, or its path sequence differs from the evidenceFiles paths sorted ascending, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `PROVENANCE_EVIDENCE_INVALID`.
21. IF a finding evidenceRef of that side or a withheldDiagnoses evidenceRef of that provenance is absent from evidenceFiles, THEN THE Evidence_Validator SHALL report `INVALID_INPUT` with code `PROVENANCE_EVIDENCE_INVALID`.
22. THE Evidence_Validator SHALL check Evidence_Metadata for internal consistency only, without receiving evidence file bytes or recomputing digests; evidence byte verification and provenance authentication belong to the trusted ingestion boundary (open decision 10.2).

Reporting and scope:

23. WHEN the Evidence_Validator reports `INVALID_INPUT`, THE Evidence_Validator SHALL list every detected Problem, each with code, side, and field, reporting each check-finding mismatch once.
24. THE Evidence_Validator SHALL use the Contract_Validator rule codes for Requirements 4.1 to 4.17, and SHALL enforce only the invariants in this requirement and the schema conformance in Requirement 3, leaving timestamp order and environment validity to the Contract_Validator (environment is checked as compatibility in Requirement 6.6).
25. WHEN any of the 11 invalid scan result examples in `Source/contracts/examples/invalid/` is provided as a side, THE Json_Adapter SHALL return `INVALID_INPUT` with a Problem matching the schema pointer or semantic rule listed for that example in `expectations.json`.

### Requirement 5: Pair compatibility — run identity and revisions

**User Story:** As a reviewer, I want BASE and HEAD to belong to the same registered run, so that findings from unrelated scans are never compared.

#### Acceptance Criteria

1. IF the BASE result side is not `BASE` or the HEAD result side is not `HEAD`, THEN THE Comparison_Engine SHALL record a `SIDE_MISMATCH` Problem.
2. IF runId, attempt, repository.id, pullRequestNumber, or the comparison object differs between sides or from Expected_Comparison, THEN THE Comparison_Engine SHALL record one Problem per differing field with base, head, and expected values.
3. IF the BASE commitSha differs from Expected_Comparison baseSha or the HEAD commitSha differs from Expected_Comparison headSha, THEN THE Comparison_Engine SHALL record a `COMMIT_SHA_MISMATCH` Problem.
4. WHEN at least one compatibility Problem (Requirements 5, 6, 7) exists, THE Comparison_Engine SHALL return status `INCOMPATIBLE` with every compatibility Problem, zero classified findings, zero coverage entries, and decisionInputsComplete false.
5. THE Comparison_Engine SHALL exclude run and target timestamps from compatibility checks.

### Requirement 6: Pair compatibility — manifest, configuration, scanner, toolchain, environment

**User Story:** As a reviewer, I want both sides measured with the same manifest, configuration, scanner, and toolchain, so that differences in findings come from the code under review.

#### Acceptance Criteria

1. IF manifest manifestId, manifestVersion, or sha256 differs between sides, or a side's sha256 differs from the Trusted_Manifest sha256 or Expected_Comparison manifestSha256, THEN THE Comparison_Engine SHALL record a `MANIFEST_MISMATCH` Problem.
2. IF configurationHash differs between sides, from Expected_Comparison configurationHash, or from the same side's provenance configurationHash, THEN THE Comparison_Engine SHALL record a `CONFIGURATION_HASH_MISMATCH` Problem.
3. IF scanner name, version, or revision differs between sides, a revision differs from Expected_Comparison scannerRevision, or a revision differs from the same side's provenance scanner.revision, THEN THE Comparison_Engine SHALL record a `SCANNER_MISMATCH` Problem.
4. IF toolchain node, playwright, axeCore, browser name, browser version, or lockfileSha256 differs between sides, THEN THE Comparison_Engine SHALL record a `TOOLCHAIN_MISMATCH` Problem per field.
5. IF toolchain executableOverride is true on either side, THEN THE Comparison_Engine SHALL record an `EXECUTABLE_OVERRIDE` Problem.
6. IF environment viewport or locale differs between sides or from the Trusted_Manifest environment, or toolchain browser name differs from the Trusted_Manifest browser name, THEN THE Comparison_Engine SHALL record an `ENVIRONMENT_MISMATCH` Problem per field.

### Requirement 7: Provenance canonical consistency

**User Story:** As a reviewer, I want both sides to report canonical scanner execution, so that diagnostic or relaxed scans are never compared.

#### Acceptance Criteria

1. IF a side's provenance mode is not `canonical`, THEN THE Comparison_Engine SHALL record a `PROVENANCE_NOT_CANONICAL` Problem.
2. IF a side's provenance relaxedCanonicalPreconditions is non-empty, THEN THE Comparison_Engine SHALL record a `PROVENANCE_RELAXED_PRECONDITIONS` Problem.
3. IF a side's provenance scanner.trustedTreeClean is false, THEN THE Comparison_Engine SHALL record a `PROVENANCE_TREE_DIRTY` Problem.
4. IF a side's provenance build.kind is not `scanner-build`, THEN THE Comparison_Engine SHALL record a `PROVENANCE_BUILD_UNVERIFIED` Problem.
5. IF a side's provenance build.commitSha differs from that side's commitSha, THEN THE Comparison_Engine SHALL record a `PROVENANCE_BUILD_COMMIT_MISMATCH` Problem.
6. IF a side's provenance build.distTreeHashBefore differs from build.distTreeHashAfter, THEN THE Comparison_Engine SHALL record a `PROVENANCE_DIST_CHANGED` Problem.
7. IF a side's provenance dependencies.lockfileSha256 is present and differs from that side's toolchain.lockfileSha256, THEN THE Comparison_Engine SHALL record a `PROVENANCE_LOCKFILE_MISMATCH` Problem.
8. THE Comparison_Engine SHALL treat Canonical_Provenance as self-reported consistency evidence, and the Comparison_Result documentation SHALL state that provenance does not prove authentic execution or authenticate the uploader (open decision 10.2).

### Requirement 8: Coverage

**User Story:** As a reviewer, I want every manifest state's coverage recorded, so that missing or failed evidence is never read as fixed or clean.

#### Acceptance Criteria

1. WHILE the pair is compatible, THE Comparison_Engine SHALL produce exactly one coverage entry per Trusted_Manifest state.
2. WHEN both sides' targets for a state are `COMPLETED`, THE Comparison_Engine SHALL mark the coverage entry comparable.
3. WHEN either side's target for a state is not `COMPLETED`, THE Comparison_Engine SHALL record a Coverage_Gap entry with componentId, stateId, baseStatus, headStatus, base and head target error codes, and the affected checks (checkType, scenarioId, side, status, error code) whose status is `ERROR` or `NOT_RUN` or that are missing.
4. WHEN a finding of either side belongs to a Coverage_Gap state, THE Comparison_Engine SHALL classify the finding `UNVERIFIED`.
5. WHEN at least one Coverage_Gap exists and the pair is compatible, THE Comparison_Engine SHALL return status `COMPARABLE_INCOMPLETE` and decisionInputsComplete false.

### Requirement 9: Fingerprint fp1

**User Story:** As a backend developer, I want a versioned fingerprint built only from stable identity, so that cosmetic changes do not alter matching.

#### Acceptance Criteria

1. THE Comparison_Engine SHALL compute the Fingerprint of a `DECLARED` finding as `fp1:` followed by the lowercase hex sha256 of the UTF-8 canonical JSON array `["fp1", findingType, componentId, stateId, ruleId or scenarioId, stableTargetId]`.
2. THE Comparison_Engine SHALL exclude occurrence, selector, message, helpUrl, impact, expected, observed, evidenceRefs, and accessible names from the Fingerprint.
3. THE Comparison_Engine SHALL omit the Fingerprint for `UNMAPPED` findings.
4. THE Comparison_Result SHALL report fingerprintVersion `fp1`.

### Requirement 10: Classification of declared findings

**User Story:** As a component developer, I want findings classified relative to BASE, so that I am responsible only for what my change introduced.

#### Acceptance Criteria

1. WHEN a Fingerprint_Group in a Comparable_State has b = 0 and h = 1, THE Comparison_Engine SHALL classify the group `NEW`.
2. WHEN a Fingerprint_Group in a Comparable_State has b = 1 and h = 1, THE Comparison_Engine SHALL classify the group `EXISTING`.
3. WHEN a Fingerprint_Group in a Comparable_State has b = 1 and h = 0, THE Comparison_Engine SHALL classify the group `RESOLVED`.
4. IF a state is a Coverage_Gap, THEN THE Comparison_Engine SHALL classify none of the state's findings `NEW`, `EXISTING`, or `RESOLVED`.
5. THE Comparison_Engine SHALL apply Requirements 10.1 to 10.3 to `KEYBOARD_SCENARIO` findings in the same way as `AXE_RULE` findings.
6. THE Comparison_Engine SHALL record for each classified group its Fingerprint, Finding_Identity fields, b, h, and the sorted union of BASE and HEAD evidenceRefs.

### Requirement 11: Ambiguous duplicates

**User Story:** As a reviewer, I want repeated identities flagged for review, so that DOM-order ordinals are never treated as stable matches.

#### Acceptance Criteria

1. WHEN a Fingerprint_Group in a Comparable_State has b > 1 or h > 1, THE Comparison_Engine SHALL classify the whole group `AMBIGUOUS` with b and h recorded.
2. THE Comparison_Engine SHALL match findings by Fingerprint only and SHALL ignore occurrence when matching.

### Requirement 12: Unmapped findings

**User Story:** As a reviewer, I want unmapped axe nodes reviewed, so that they are never silently matched or reported as fixed.

#### Acceptance Criteria

1. WHEN an `UNMAPPED` finding of either side belongs to a Comparable_State, THE Comparison_Engine SHALL classify the finding individually `UNMAPPED` with its side, ruleId, occurrence, and selector as evidence.
2. THE Comparison_Engine SHALL exclude selector from matching and SHALL classify no `UNMAPPED` finding `NEW`, `EXISTING`, or `RESOLVED`.

### Requirement 13: Impact change

**User Story:** As a governance lead, I want impact changes on existing findings recorded, so that policy can decide later whether worsening blocks.

#### Acceptance Criteria

1. WHEN a group is classified `EXISTING`, THE Comparison_Engine SHALL record baseImpact, headImpact, and impactChange.
2. WHEN both impacts of an `EXISTING` group are known, THE Comparison_Engine SHALL set impactChange to `WORSENED`, `IMPROVED`, or `UNCHANGED` using the order minor < moderate < serious < critical.
3. WHEN either impact of an `EXISTING` group is `unknown`, THE Comparison_Engine SHALL set impactChange to `UNKNOWN`.
4. WHEN a group is classified `NEW` or `RESOLVED`, THE Comparison_Engine SHALL record the impact of the side that has the finding.

### Requirement 14: Comparison result

**User Story:** As a future policy evaluator, I want a complete, explicit result, so that policy can rely on it without re-reading raw evidence.

#### Acceptance Criteria

1. THE Comparison_Result SHALL contain comparatorVersion, fingerprintVersion, status (`COMPARABLE_COMPLETE`, `COMPARABLE_INCOMPLETE`, `INCOMPATIBLE`, or `INVALID_INPUT`), the echoed Expected_Comparison, problems, coverage entries, classified findings, counts per Classification including zero counts, and decisionInputsComplete.
2. WHEN the pair is compatible and has no Coverage_Gap, THE Comparison_Engine SHALL return status `COMPARABLE_COMPLETE`.
3. THE Comparison_Result SHALL set decisionInputsComplete true only when status is `COMPARABLE_COMPLETE` and the `AMBIGUOUS`, `UNMAPPED`, and `UNVERIFIED` counts are zero.
4. WHEN status is `INVALID_INPUT` or `INCOMPATIBLE`, THE Comparison_Result SHALL contain zero classified findings and decisionInputsComplete false.

### Requirement 15: Determinism and canonical output

**User Story:** As an auditor, I want identical inputs to give byte-identical results, so that comparisons are reproducible.

#### Acceptance Criteria

1. THE Comparison_Result SHALL sort problems, coverage entries, classified findings, and evidenceRefs by documented stable keys.
2. THE Result_Writer SHALL serialize the Comparison_Result as UTF-8 JSON with lexicographically sorted object keys, no insignificant whitespace, and omitted absent optional fields.
3. FOR ALL Comparison_Requests, permuting the order of targets, checks, findings, evidenceRefs, and evidenceFiles SHALL produce byte-identical Result_Writer output (evidenceDigests order is fixed by Requirement 4.20).
4. THE Comparison_Result SHALL contain no timestamp or random value.

### Requirement 16: Build and runtime

**User Story:** As a team member, I want a reproducible, pinned build verified on Java 21, so that the comparator works on the runtime the backend targets.

#### Acceptance Criteria

1. THE Backend_Project SHALL build with a Maven Wrapper whose `maven-wrapper.properties` pins the Maven distribution URL and `distributionSha256Sum`, and `wrapperSha256Sum` when the wrapper jar is used.
2. THE Backend_Project SHALL compile with Maven compiler `release` 21.
3. THE Backend_Project SHALL declare exactly pinned versions for every dependency and plugin, each verified against Maven Central or Apache at implementation time.
4. THE Backend_Project SHALL depend on no Spring, database, or HTTP client library.
5. WHEN final acceptance runs, THE Backend_Project SHALL pass `./mvnw verify` on a Java 21 runtime, with `java -version` output and exact test counts recorded.

### Requirement 17: Contract-based tests

**User Story:** As a team member, I want tests driven by the real contract examples, so that the comparator agrees with the scanner contract.

#### Acceptance Criteria

1. THE Backend_Project tests SHALL read contract examples, schemas, and the manifest in place from `Source/contracts` through a path relative to `Source/backend`, without copying them.
2. THE Backend_Project tests SHALL construct derived fixtures (re-sided results, mutated statuses, synthetic Canonical_Provenance) in test code so that each derived result remains schema-conformant and satisfies Requirement 4, including check and finding consistency (Requirements 4.15 to 4.17) and Evidence_Metadata consistency (Requirements 4.18 to 4.21).
3. THE Backend_Project tests SHALL run without network access.
