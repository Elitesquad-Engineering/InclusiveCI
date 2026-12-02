# Design Document: Base-Head Comparator

## Overview

The comparator is the first piece of the Finding Evaluation module (engineering context sections 4, 5 step 5, 11 step 3). It compares the BASE and HEAD scan results of one registered comparison run and produces an explainable, deterministic `ComparisonResult`. It does not evaluate policy and has no pass/fail output.

It has two layers:

1. **Pure engine** (`edu.sjsu.inclusiveci.findingevaluation.comparison`): `ComparisonEngine.compare(ComparisonRequest) -> ComparisonResult` over typed, already-validated domain objects. No I/O, JSON, clock, randomness, Spring, database, or HTTP (Req 1).
2. **JSON adapter** (`edu.sjsu.inclusiveci.findingevaluation.comparison.json`): parses scan results (schema `2.0.0`), provenance sidecars (`1.1.0`), and the trusted manifest (`1.0.0`); establishes schema conformance; maps everything into the domain model without loss; runs the `EvidenceValidator`; and writes the result as canonical JSON (Req 3, 4, 15).

Processing order and status precedence: `INVALID_INPUT` (adapter or validator) → `INCOMPATIBLE` (pair compatibility) → `COMPARABLE_INCOMPLETE` (any coverage gap) → `COMPARABLE_COMPLETE`.

**Trust statement (Req 4.22, 7.8).** The comparator checks that self-reported provenance is canonical and internally consistent. That does not prove the scan executed authentically, and it does not authenticate the uploader. The comparator never receives evidence file bytes, so it cannot recompute evidence digests; it only checks that evidenceFiles, evidenceDigests, and every evidenceRef agree with each other. Evidence byte verification, trusted ingestion, upload credentials, and provenance verification belong to backend ingestion and integration (open decision 10.2), which are out of scope here.

**Contract vocabulary.** `Source/contracts/src/validate.ts` is the source of truth for contract semantics. Every semantic invariant the comparator shares with it uses the same rule code, so a result rejected by either validator carries the same name.

### Research findings that shape the design

- The contract validator (`Source/contracts/src/validate.ts`) uses Ajv 2020 in strict mode with `ajv-formats`, so `format` (`uuid`, `date-time`, `uri`) is asserted there. JSON Schema 2020-12 treats `format` as an annotation unless assertion is configured ([JSON Schema validation vocabulary](https://json-schema.org/draft/2020-12/json-schema-validation)).
- `networknt/json-schema-validator` implements draft 2020-12 for Java on top of Jackson ([README](https://github.com/networknt/json-schema-validator/blob/master/README.md)). Its maintainers note that `format` is annotation-only by default and needs explicit configuration to assert ([issue #937](https://github.com/networknt/json-schema-validator/issues/937)). Its configuration API has changed between major versions (`SchemaRegistry` in current docs), so the exact API is confirmed at implementation time against the pinned version.
- In `scan-result.schema.json`, `runId` is constrained by `format: uuid` only, timestamps by `format: date-time` only, and `helpUrl` by `format: uri` plus a pattern. Without format assertion, a malformed `runId` or `startedAt` would pass conformance, so format assertion is mandatory (Req 3.14).
- The contract examples have no provenance sidecar, and their `evidenceRefs` use paths such as `artifacts/head/payment-button/default/axe.json`. Tests therefore build synthetic canonical provenance whose `evidenceFiles` list every referenced path. The scanner writes `evidenceFiles` sorted, `evidenceDigests` sorted by path with exactly the same paths, and `withheldDiagnoses[].evidenceRefs` for diagnoses on non-`COMPLETED` targets (`Source/scanner/src/provenance.ts`, `output.ts`); the validator checks the same relationships.
- All 11 invalid contract examples are rejected: the 5 schema-layer ones as `INPUT_SCHEMA_INVALID` and the 6 semantic ones with their `validate.ts` codes (`COVERAGE_MISSING_TARGET`, `FINDING_ON_NON_COMPLETED_TARGET`, `DUPLICATE_FINDING_OCCURRENCE`, `CHECK_MISSING`, `CHECK_NOT_TERMINAL`, `CHECK_FINDING_MISMATCH`) (Req 4.25). Accepting `invalid-failed-check-without-finding.json` would be unsafe: a FAILED check whose finding is missing on HEAD would make a BASE finding look `RESOLVED`.

Content from external sources was rephrased for compliance with licensing restrictions.

## Architecture

```mermaid
flowchart LR
  subgraph Trusted orchestration (future)
    REG[Run registration] --> EXP[ExpectedComparison]
  end
  subgraph json adapter package
    BYTES[BASE/HEAD result + provenance bytes, manifest bytes, schema bytes] --> PARSE[Strict JSON parse<br/>duplicate keys rejected]
    PARSE --> SCHEMA[SchemaConformance draft 2020-12, format assertion<br/>scan-result 2.0.0, target-manifest 1.0.0]
    SCHEMA --> MAP[Mappers: ScanResult, Provenance, Manifest<br/>manifest semantic rules]
    MAP -->|manifest invalid| CFG[TrustedConfigurationException]
    MAP --> VAL[EvidenceValidator]
    WRITER[ResultJsonWriter canonical JSON]
  end
  subgraph comparison package (pure)
    VAL -->|ValidatedSideEvidence x2| REQ[ComparisonRequest]
    EXP --> REQ
    REQ --> ENG[ComparisonEngine]
    ENG --> COMPAT[Compatibility checks]
    COMPAT --> COV[Coverage]
    COV --> FP[Fingerprinter fp1]
    FP --> CLS[Classifier]
    CLS --> RES[ComparisonResult]
  end
  VAL -->|problems| INV[ComparisonResult INVALID_INPUT]
  RES --> WRITER
  INV --> WRITER
  RES -.future.-> POLICY[Policy evaluator, persistence]
```

Design decisions:

- **Validated type as a gate (Req 1.3, 3.9).** `ValidatedSideEvidence` has a package-private constructor and is created only by `EvidenceValidator` (pure, in the core package). The engine's signature therefore cannot receive unvalidated evidence. `INVALID_INPUT` results are built by `ComparisonResult.invalidInput(...)` without calling the engine.
- **Schema conformance (decision U1, decided).** The adapter validates each document with JSON Schema Draft 2020-12 against the existing schema files `Source/contracts/scan-result.schema.json` and `Source/contracts/target-manifest.schema.json`, using `networknt/json-schema-validator` with format assertion enabled for `uuid`, `date-time`, and `uri` (Req 3.1, 3.14). The exact library version and its configuration API are verified against Maven Central and the library's documentation and pinned at implementation time. The schema files stay the single source of shape rules; nothing is copied into Java. Considered and rejected: relying on the uploader having run the TypeScript `validateScanResult`, with Java checks only as defense in depth. Reason: the backend must not trust the uploader's own validation.
- **Comparison-relevant semantic invariants, in the contract's vocabulary (Req 4.24).** The validator enforces coverage shape, check shape, finding relationships, identity uniqueness, check-finding consistency (`CHECK_FINDING_MISMATCH`), and Evidence_Metadata consistency, using the `validate.ts` codes for every rule it shares with the contract validator. Timestamp order and environment-vs-manifest as a validity rule stay with the contract validator; environment is checked here as compatibility (Req 6.6).
- **Check-finding consistency is a comparison safety rule (Req 4.15 to 4.17).** Without it, a HEAD result with a FAILED check but a dropped finding would turn a BASE finding into `RESOLVED`. The validator therefore rejects any FAILED check without a Corresponding_Finding, any PASSED check with one, and any finding without a FAILED check of its type.
- **Trusted manifest semantics (Req 3.12, 3.13).** After schema conformance, `ManifestJsonMapper` applies the comparison-relevant `validateManifest` rules (unique componentId, stateId per component, scenarioId per state; scenario stableTargetId among the component's stableTargets). These guarantee a unique (componentId, stateId) lookup, which coverage and classification rely on. Self-test rules are skipped because self-tests do not affect comparison. A violation throws `TrustedConfigurationException`.
- **Schema bytes and contract files are inputs.** The adapter takes schema and manifest bytes from its caller. It has no hard-coded path. Tests resolve `../contracts` from `Source/backend`.
- **Strict compatibility before classification (Req 5.4).** Any compatibility problem returns `INCOMPATIBLE` with all problems, no coverage, and no classifications.
- **Strict coverage (Req 8).** A state is comparable only if both targets are `COMPLETED`; validation already guarantees their checks are exactly the required, terminal ones.
- **Ambiguity over guessing (Req 11).** Any group with more than one finding on a side is `AMBIGUOUS`. DOM-order `occurrence` is never used to pair findings.
- **No Spring yet (Req 16.4).** `Source/backend/` is one Maven project intended to become the single Spring Modulith backend later. The comparator lives in the Finding Evaluation module's package; there is no `common` package.

## Components and Interfaces

### Core package `edu.sjsu.inclusiveci.findingevaluation.comparison`

| Component | Interface | Notes |
| --- | --- | --- |
| `ComparisonEngine` | `ComparisonResult compare(ComparisonRequest request)` | Stateless, pure. Runs compatibility, coverage, fingerprinting, classification, counts. |
| `EvidenceValidator` | `ValidationOutcome validate(ScanResult result, Provenance provenance, TrustedManifest manifest)` | Sealed outcome: `Valid(ValidatedSideEvidence)` or `Invalid(List<Problem>)`. Collects every problem (Req 4.23). Rules and codes in "Validator problem codes" below. |
| `CompatibilityChecker` | `List<Problem> check(ExpectedComparison, ValidatedSideEvidence base, ValidatedSideEvidence head, TrustedManifest)` | Package-private. Req 5, 6, 7. |
| `CoverageAnalyzer` | `List<CoverageEntry> analyze(TrustedManifest, base, head)` | Package-private. Req 8. |
| `Fingerprinter` | `static String fp1(Finding f)` | Requires `DECLARED`. Hand-written canonical JSON for an array of strings (RFC 8259 escaping of `"`, `\`, and control characters); sha256 via `java.security.MessageDigest`. Req 9. |
| `Classifier` | `List<ClassifiedFinding> classify(List<CoverageEntry>, base, head)` | Package-private. Req 10 to 13. |
| `ImpactChange` | `static ImpactChange of(Impact base, Impact head)` | Req 13. |
| `ComparisonResult` | record plus `static ComparisonResult invalidInput(ExpectedComparison, List<Problem>)` | Req 14. |

### Adapter package `edu.sjsu.inclusiveci.findingevaluation.comparison.json`

| Component | Interface | Notes |
| --- | --- | --- |
| `JsonComparisonAdapter` | `ComparisonResult compare(ExpectedComparison expected, SideDocuments base, SideDocuments head, byte[] manifestBytes, ContractSchemas schemas)` | Facade. `SideDocuments(byte[] result, byte[] provenance)`. Manifest failure throws `TrustedConfigurationException` (Req 3.10). Any side failure returns `ComparisonResult.invalidInput` with problems from both sides; the engine is not invoked (Req 3.9). |
| `ContractSchemas` | `static ContractSchemas load(byte[] scanResultSchema, byte[] manifestSchema)` | Compiles both schemas once with `networknt/json-schema-validator`, draft 2020-12, `format` assertion on for `uuid`, `date-time`, `uri` (Req 3.14). |
| `StrictJson` | `JsonNode parse(byte[])` | Jackson with `STRICT_DUPLICATE_DETECTION`, UTF-8 only, trailing tokens rejected (Req 3.11). |
| `IntegerNormalization` | `JsonNode scanResult(JsonNode)`, `JsonNode manifest(JsonNode)` | Runs after `StrictJson` and before `SchemaConformance`, only at the schemas' `"type": "integer"` locations (cross-checked by a test against the schema files). An integral BigDecimal becomes the smallest exact int, long, or BigInteger node, so schema `minimum`/`maximum` see exact integers; a non-integral decimal is left for the schema to reject (`type`); a decimal outside the `JsonIntegers` limits throws `NumberOutOfLimitsException` (Req 3.4, 3.11). Returns a copy; provenance is never normalized. |
| `SchemaConformance` | `List<Problem> check(JsonNode doc, Schema schema, Side side)` | Problem per library error with JSON Pointer as `field` (Req 3.5). |
| `ScanResultJsonMapper` | `ScanResult fromTree(JsonNode)`, `JsonNode toTree(ScanResult)` | Maps every schema field; round-trip (Req 3.2 to 3.4). Timestamps kept as the original strings. |
| `ProvenanceJsonMapper` | `ParsedProvenance fromTree(JsonNode, Side)` | `ParsedProvenance(Provenance domain, JsonNode raw)`. Hand-checked required fields and types, including `withheldDiagnoses[].evidenceRefs`; unknown and uninterpreted fields kept in `raw` (Req 3.6, 3.7). Evidence_Metadata consistency is checked later by `EvidenceValidator`. |
| `ManifestJsonMapper` | `TrustedManifest fromBytes(byte[], ContractSchemas)` | Computes sha256 of the exact bytes (Req 3.8), checks schema conformance, then the manifest semantic rules below (Req 3.12, 3.13). Any failure throws `TrustedConfigurationException` with the rule code and JSON Pointer (Req 3.10). |
| `ResultJsonWriter` | `byte[] write(ComparisonResult)` | Canonical JSON (Req 15.2). |

### Compatibility checks (Req 5 to 7)

Each failing comparison yields one `Problem`. `field` is a JSON Pointer into the scan result or provenance (for example `/toolchain/browser/version`, `/provenance/build/distTreeHashAfter`).

| Code | Condition |
| --- | --- |
| `SIDE_MISMATCH` | base `side` ≠ `BASE` or head `side` ≠ `HEAD` |
| `RUN_ID_MISMATCH`, `ATTEMPT_MISMATCH`, `REPOSITORY_MISMATCH`, `PULL_REQUEST_MISMATCH` | differs across sides or from expected (`repository.id` only; `fullName` is informational) |
| `COMPARISON_MISMATCH` | `comparison.baseSelection`, `baseSha`, or `headSha` differs across sides or from expected |
| `COMMIT_SHA_MISMATCH` | base `commitSha` ≠ expected `baseSha`, or head `commitSha` ≠ expected `headSha` |
| `MANIFEST_MISMATCH` | `manifestId`, `manifestVersion`, `sha256` across sides; `sha256` vs trusted sha and expected `manifestSha256`; id/version vs trusted manifest |
| `CONFIGURATION_HASH_MISMATCH` | across sides, vs expected, vs same side's provenance |
| `SCANNER_MISMATCH` | `name`, `version`, `revision` across sides; `revision` vs expected `scannerRevision` and vs same side's `provenance.scanner.revision` |
| `TOOLCHAIN_MISMATCH` | `node`, `playwright`, `axeCore`, `browser.name`, `browser.version`, `lockfileSha256` across sides |
| `EXECUTABLE_OVERRIDE` | `executableOverride` true on a side |
| `ENVIRONMENT_MISMATCH` | viewport width/height, locale across sides or vs manifest; `toolchain.browser.name` vs manifest browser |
| `PROVENANCE_NOT_CANONICAL` | `mode` ≠ `canonical` |
| `PROVENANCE_RELAXED_PRECONDITIONS` | `relaxedCanonicalPreconditions` non-empty |
| `PROVENANCE_TREE_DIRTY` | `scanner.trustedTreeClean` false |
| `PROVENANCE_BUILD_UNVERIFIED` | `build.kind` ≠ `scanner-build` |
| `PROVENANCE_BUILD_COMMIT_MISMATCH` | `build.commitSha` ≠ side `commitSha` |
| `PROVENANCE_DIST_CHANGED` | `distTreeHashBefore` ≠ `distTreeHashAfter` |
| `PROVENANCE_LOCKFILE_MISMATCH` | `dependencies.lockfileSha256` present and ≠ `toolchain.lockfileSha256` |

Timestamps are not compared (Req 5.5). Evidence_Metadata consistency is enforced once, by the validator, as `INVALID_INPUT` (Req 4.18 to 4.21).

### Validator problem codes (Req 3, 4)

Adapter codes (Req 3): `INPUT_UNPARSABLE`, `INPUT_NUMBER_OUT_OF_LIMITS`, `INPUT_SCHEMA_INVALID` (includes unsupported `schemaVersion`, unknown properties, and `format` violations), `INPUT_MAPPING_INVALID` (a schema-conformant tree the mapper cannot represent; a schema/mapper gap, not expected for real documents), `PROVENANCE_INVALID`.

`EvidenceValidator` codes. Codes marked "shared" are identical to `validate.ts` (Req 4.24). The check key of a check or finding is `AXE` (for `AXE` checks and `AXE_RULE` findings) or `KEYBOARD_SCENARIO|<scenarioId>`, as in `validate.ts`.

| Code | Shared | Rule | Req |
| --- | --- | --- | --- |
| `COVERAGE_MISSING_TARGET` | yes | manifest state has no target record | 4.1 |
| `COVERAGE_DUPLICATE_TARGET` | yes | more than one record for a state | 4.2 |
| `COVERAGE_UNDECLARED_TARGET` | yes | record for an undeclared state | 4.3 |
| `CHECK_UNDECLARED` | yes | check not in the state's Required_Checks (any target status) | 4.4 |
| `CHECK_DUPLICATE` | yes | same check key twice on one target (any target status) | 4.5 |
| `CHECK_MISSING` | yes | `COMPLETED` target lacks a Required_Check | 4.6 |
| `CHECK_NOT_TERMINAL` | yes | `COMPLETED` target has an `ERROR` or `NOT_RUN` check | 4.7 |
| `FINDING_UNDECLARED_TARGET` | yes | finding on an undeclared state | 4.8 |
| `FINDING_ON_NON_COMPLETED_TARGET` | yes | finding on a state whose target is not `COMPLETED` | 4.9 |
| `FINDING_AXE_DISABLED` | yes | `AXE_RULE` finding on a state with `axe` false | 4.10 |
| `FINDING_UNDECLARED_STABLE_TARGET` | yes | `DECLARED` stableTargetId not in the component's stableTargets | 4.11 |
| `FINDING_UNDECLARED_SCENARIO` | yes | `KEYBOARD_SCENARIO` scenarioId not declared for the state | 4.12 |
| `FINDING_SCENARIO_TARGET_MISMATCH` | yes | `KEYBOARD_SCENARIO` stableTargetId differs from the scenario's | 4.13 |
| `DUPLICATE_FINDING_OCCURRENCE` | yes | same Finding_Identity and occurrence twice on one side | 4.14 |
| `CHECK_FINDING_MISMATCH` | yes | on a `COMPLETED` target: `FAILED` check without Corresponding_Finding, `PASSED` check with one, or finding without a `FAILED` check of its key | 4.15 to 4.17 |
| `PROVENANCE_EVIDENCE_INVALID` | no | duplicate evidenceFiles path; duplicate evidenceDigests path or sha256 not `^[0-9a-f]{64}$`; evidenceDigests not sorted by path or its paths ≠ sorted evidenceFiles; a finding or withheldDiagnoses evidenceRef not in evidenceFiles | 4.18 to 4.21 |

`CHECK_FINDING_MISMATCH` is reported once per mismatch, following `validate.ts`: at the check (`/targets/i/checks/j/status`) for a `FAILED` check without a Corresponding_Finding and for a `PASSED` check with one; at the finding (`/findings/k`) when its state's `COMPLETED` target has no check of its key. Findings already rejected by `FINDING_UNDECLARED_TARGET`, `FINDING_ON_NON_COMPLETED_TARGET`, `FINDING_AXE_DISABLED`, or `FINDING_UNDECLARED_SCENARIO` are not re-reported as `CHECK_FINDING_MISMATCH`. The `PROVENANCE_EVIDENCE_INVALID` field points into the provenance (for example `/provenance/evidenceDigests/3/sha256`, `/findings/0/evidenceRefs/1`).

### Trusted manifest semantic rules (Req 3.12, 3.13)

| Code (shared with `validateManifest`) | Rule |
| --- | --- |
| `DUPLICATE_ID` | duplicate componentId; duplicate stateId within a component; duplicate scenarioId within a state |
| `SCENARIO_UNDECLARED_TARGET` | a keyboard scenario's stableTargetId is not in its component's stableTargets |

Skipped (self-test only, Req 3.13): duplicate selfTestId and `SELF_TEST_UNDECLARED_STATE`, `SELF_TEST_OUT_OF_SCOPE`, `SELF_TEST_UNDECLARED_TARGET`, `SELF_TEST_SCENARIO_TARGET_MISMATCH`, `SELF_TEST_AXE_DISABLED`. Unique componentId plus unique stateId per component gives a unique (componentId, stateId) lookup.

### Engine algorithm

1. `problems = CompatibilityChecker.check(...)`. If non-empty, return `INCOMPATIBLE`, empty coverage and findings, all counts 0, `decisionInputsComplete` false.
2. For each manifest state, build a `CoverageEntry`. `comparable` = both targets `COMPLETED`. For a gap, `affectedChecks` lists, per side, each `ERROR` or `NOT_RUN` check and each Required_Check absent from the target (`status` `MISSING`).
3. Partition findings of both sides by state.
   - Gap state: `DECLARED` findings grouped by fingerprint → one `UNVERIFIED` entry per group with counts; each `UNMAPPED` finding → one `UNVERIFIED` entry with side, occurrence, selector.
   - Comparable state: `UNMAPPED` findings → one `UNMAPPED` entry each. `DECLARED` findings grouped by fingerprint with counts (b, h): `(0,1)` `NEW`, `(1,1)` `EXISTING`, `(1,0)` `RESOLVED`, any b > 1 or h > 1 `AMBIGUOUS`.
4. Impacts: `EXISTING` gets `baseImpact`, `headImpact`, `impactChange`; `NEW` gets `headImpact`; `RESOLVED` gets `baseImpact`; other classes carry no impact.
5. Counts for all six classifications (zeros included). Status `COMPARABLE_INCOMPLETE` if any gap, else `COMPARABLE_COMPLETE`. `decisionInputsComplete` = status `COMPARABLE_COMPLETE` and counts of `AMBIGUOUS`, `UNMAPPED`, `UNVERIFIED` all 0.

## Data Models

Java records; optional contract fields are nullable components (absent ⇔ `null`); lists are immutable copies. Compact constructors reject `null` for required components. Enums use the contract's exact spellings.

```java
// Inputs
enum Side { BASE, HEAD }
enum BaseSelection { TARGET_BRANCH_TIP, MERGE_BASE, ACCEPTED_BASELINE }
record ExpectedComparison(long repositoryId, int pullRequestNumber, String runId, int attempt,
    BaseSelection baseSelection, String baseSha, String headSha,
    String manifestSha256, String configurationHash, String scannerRevision) {} // compact ctor validates formats (Req 2.3)

record TrustedManifest(String manifestId, String manifestVersion, String sha256,
    ManifestEnvironment environment, List<ManifestComponent> components) {}
record ManifestEnvironment(String browserName, int viewportWidth, int viewportHeight, String locale) {}
record ManifestComponent(String componentId, List<String> stableTargets, List<ManifestState> states) {}
record ManifestState(String stateId, boolean axe, List<KeyboardScenarioDecl> keyboardScenarios) {}
record KeyboardScenarioDecl(String scenarioId, String stableTargetId) {}

// Scan result 2.0.0, every schema field
record ScanResult(String schemaVersion, String runId, int attempt, Repository repository,
    int pullRequestNumber, Side side, String commitSha, ComparisonRef comparison, ScannerRef scanner,
    ManifestRef manifest, String configurationHash, Toolchain toolchain, Environment environment,
    String startedAt, String completedAt, RunStatus runStatus,
    List<TargetExecution> targets, List<Finding> findings) {}
record Repository(long id, String fullName) {}
record ComparisonRef(BaseSelection baseSelection, String baseSha, String headSha) {}
record ScannerRef(String name, String version, String revision) {}
record ManifestRef(String manifestId, String manifestVersion, String sha256) {}
record Toolchain(String node, String playwright, String axeCore, Browser browser,
    String lockfileSha256, boolean executableOverride) {}
record Browser(String name, String version) {}
record Environment(int viewportWidth, int viewportHeight, String locale) {}
record TargetExecution(String componentId, String stateId, TargetStatus status,
    ExecutionError error /*nullable*/, String startedAt /*nullable*/, String completedAt /*nullable*/,
    List<Check> checks) {}
record Check(CheckType checkType, String scenarioId /*nullable*/, CheckStatus status, ExecutionError error /*nullable*/) {}
record ExecutionError(String code, String message) {}
record Finding(FindingType findingType, String componentId, String stateId,
    String ruleId, String scenarioId, TargetMapping targetMapping, String stableTargetId,
    int occurrence, Impact impact, String message, String helpUrl, String selector,
    String expected, String observed, List<String> evidenceRefs) {} // nullable per findingType/targetMapping rules

// Provenance 1.1.0: fields the comparator reads; everything else is kept in ParsedProvenance.raw
record Provenance(String provenanceVersion, String mode, List<String> relaxedCanonicalPreconditions,
    ProvenanceScanner scanner, String dependenciesLockfileSha256 /*nullable*/, BuildProvenance build,
    String configurationHash, List<WithheldDiagnosis> withheldDiagnoses,
    List<String> evidenceFiles, List<EvidenceDigest> evidenceDigests) {} // list order as in the document (Req 4.20 checks digest order)
record WithheldDiagnosis(List<String> evidenceRefs) {} // other withheldDiagnoses fields stay in ParsedProvenance.raw
record ProvenanceScanner(String name, String version, String revision, boolean trustedTreeClean, List<String> trustedTreeProblems) {}
record BuildProvenance(String kind, String commitSha, String applicationPath,
    String distTreeHashBefore /*scanner-build*/, String distTreeHashAfter /*scanner-build*/) {}
record EvidenceDigest(String path, String sha256) {}

final class ValidatedSideEvidence { ScanResult result(); Provenance provenance(); } // package-private ctor
record ComparisonRequest(ExpectedComparison expected, ValidatedSideEvidence base,
    ValidatedSideEvidence head, TrustedManifest manifest) {}

// Output
enum ComparisonStatus { COMPARABLE_COMPLETE, COMPARABLE_INCOMPLETE, INCOMPATIBLE, INVALID_INPUT }
enum Classification { NEW, EXISTING, RESOLVED, AMBIGUOUS, UNMAPPED, UNVERIFIED }
enum ImpactChange { WORSENED, IMPROVED, UNCHANGED, UNKNOWN }
record Problem(String code, String field, Side side, String baseValue, String headValue, String expectedValue) {}
record CoverageEntry(String componentId, String stateId, boolean comparable,
    TargetStatus baseStatus, TargetStatus headStatus, String baseErrorCode, String headErrorCode,
    List<AffectedCheck> affectedChecks) {}
record AffectedCheck(Side side, CheckType checkType, String scenarioId, String status /*ERROR|NOT_RUN|MISSING*/, String errorCode) {}
record ClassifiedFinding(Classification classification, String fingerprint /*DECLARED only*/,
    FindingType findingType, String componentId, String stateId, String ruleId, String scenarioId,
    TargetMapping targetMapping, String stableTargetId,
    Side side, Integer occurrence, String selector /*per-finding entries for UNMAPPED findings only*/,
    int baseCount, int headCount, Impact baseImpact, Impact headImpact, ImpactChange impactChange,
    List<String> baseEvidenceRefs, List<String> headEvidenceRefs) {}
record ComparisonResult(String comparatorVersion, String fingerprintVersion, ComparisonStatus status,
    ExpectedComparison expected, List<Problem> problems, List<CoverageEntry> coverage,
    List<ClassifiedFinding> findings, SortedMap<Classification, Integer> counts,
    boolean decisionInputsComplete) {}
```

`comparatorVersion` is the constant `0.1.0` (project version); `fingerprintVersion` is `fp1`.

Sort keys (Req 15.1; absent sorts before present; strings compared by UTF-16 code units via `String.compareTo`, which equals code-point order for the ASCII IDs used):

| List | Key |
| --- | --- |
| `problems` | code, field, side, baseValue, headValue, expectedValue |
| `coverage` | componentId, stateId |
| `affectedChecks` | side, checkType, scenarioId |
| `findings` | componentId, stateId, findingType, ruleId or scenarioId, targetMapping, stableTargetId, side, occurrence |
| evidenceRefs | lexicographic, de-duplicated |

Canonical JSON (Req 15.2): UTF-8, object keys sorted lexicographically, no insignificant whitespace, `null` components omitted, enums as their names, `counts` as an object keyed by classification name, no trailing newline. The writer uses Jackson's tree model with sorted keys; it never relies on record component order.

## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid executions of a system-essentially, a formal statement about what the system should do. Properties serve as the bridge between human-readable specifications and machine-verifiable correctness guarantees.*

Reflection on the prework: per-field compatibility criteria (Req 5.1 to 7.7) collapse into one mutation property; the input invariants (Req 4.1 to 4.21) into another; NEW/EXISTING/RESOLVED/AMBIGUOUS/UNMAPPED into one model-based classification property; sorting (15.1) and purity (1.1) are implied by permutation invariance (15.3).

Generators (test code): a `ScanPairGenerator` starts from the trees of `valid-clean-base.json` and `valid-button-regression.json`, assigns each manifest state a random target outcome (`COMPLETED` with exact required checks, or `TARGET_MISSING` / `EXECUTION_ERROR` / `NOT_RUN` with schema-valid error, timestamps, and declared checks), adds random findings drawn from declared identities only on `COMPLETED` targets (AXE only on states with `axe` true, keyboard findings on the scenario's own stableTargetId, `DECLARED` and `UNMAPPED`, random impact, unique occurrences), then sets every check of a `COMPLETED` target to `FAILED` exactly when it has at least one Corresponding_Finding and `PASSED` otherwise. It sets `runStatus` consistently and builds matching canonical provenance (`withheldDiagnoses` empty or listing evidence present in `evidenceFiles`, unique sorted `evidenceFiles`, `evidenceDigests` with the same paths in sorted order and 64-hex digests). Every generated side passes schema conformance and the `EvidenceValidator`; the generator never produces a `FAILED` check without a finding.

### Property 1: Expected identity rejects malformed values

For any ExpectedComparison field and any malformed value for that field, construction throws an exception whose message names that field; for any well-formed values, construction succeeds.

**Validates: Requirements 2.3**

### Property 2: Scan result round-trip

For any schema-conformant, normalized scan result tree (including every optional field combination), `toTree(fromTree(tree))` equals `tree`; for a tree with integral non-integer literals at integer locations, it equals the tree with those values written as integer literals (Req 3.4).

**Validates: Requirements 3.2, 3.3, 3.4**

### Property 3: Non-conformant documents are rejected before the engine

For any valid side and any unknown property inserted at any object location, the adapter returns `INVALID_INPUT` with a Problem whose field is that object's JSON Pointer, zero classified findings, and the engine is not invoked.

**Validates: Requirements 3.5, 3.9, 14.4**

### Property 4: Broken invariants are rejected

For any valid side and any single mutation from the invariant catalogue that keeps schema conformance, the validator returns `Invalid` with that mutation's code. Catalogue: remove, duplicate, or add an undeclared target (`COVERAGE_*`); add an undeclared check, duplicate a check, remove a required check, or make a check non-terminal (`CHECK_UNDECLARED`, `CHECK_DUPLICATE`, `CHECK_MISSING`, `CHECK_NOT_TERMINAL`); move a finding to an undeclared or non-`COMPLETED` state, put an `AXE_RULE` finding on an axe-disabled state, use an undeclared stable target or scenario, or change a keyboard finding's stableTargetId (`FINDING_*`); duplicate identity and occurrence (`DUPLICATE_FINDING_OCCURRENCE`); remove every Corresponding_Finding of a `FAILED` check, add a finding for a `PASSED` check, or flip a `FAILED` check to `PASSED` (`CHECK_FINDING_MISMATCH`); duplicate an evidenceFiles or evidenceDigests path, corrupt a digest's hex, swap two digests, drop a digest, or add an evidenceRef or withheldDiagnoses evidenceRef not in evidenceFiles (`PROVENANCE_EVIDENCE_INVALID`).

**Validates: Requirements 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 4.8, 4.9, 4.10, 4.11, 4.12, 4.13, 4.14, 4.15, 4.16, 4.17, 4.18, 4.19, 4.20, 4.21**

### Property 5: Any single compatibility mutation makes the pair incompatible

For any compatible generated pair and any single mutation from the compatibility catalogue (each field of Req 5 to 7, applied to BASE, HEAD, provenance, or ExpectedComparison), the result status is `INCOMPATIBLE`, problems contain that mutation's code, coverage and findings are empty, and decisionInputsComplete is false. For the unmutated pair, problems are empty.

**Validates: Requirements 2.2, 5.1, 5.2, 5.3, 5.4, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 7.1, 7.2, 7.3, 7.4, 7.5, 7.6, 7.7**

### Property 6: Timestamps do not affect the result

For any compatible pair, replacing run and target timestamps on either side with other valid timestamps yields byte-identical writer output.

**Validates: Requirements 5.5, 15.4**

### Property 7: Coverage gaps make findings unverified

For any compatible pair, coverage has exactly one entry per manifest state; an entry is comparable iff both targets are `COMPLETED`; every finding in a non-comparable state appears only in `UNVERIFIED` entries; no `NEW`, `EXISTING`, or `RESOLVED` entry references a non-comparable state; and if any gap exists, status is `COMPARABLE_INCOMPLETE` and decisionInputsComplete is false.

**Validates: Requirements 8.1, 8.2, 8.4, 8.5, 10.4**

### Property 8: Fingerprint depends exactly on identity

For any two `DECLARED` findings, `fp1` values are equal iff findingType, componentId, stateId, ruleId or scenarioId, and stableTargetId are equal; every value matches `^fp1:[0-9a-f]{64}$` and equals sha256 of the independently built canonical array; `UNMAPPED` findings never receive a fingerprint.

**Validates: Requirements 9.1, 9.2, 9.3**

### Property 9: Classification matches the count model

For any compatible pair, in every comparable state each `DECLARED` fingerprint group has one entry whose classification is `NEW` for (0,1), `EXISTING` for (1,1), `RESOLVED` for (1,0), and `AMBIGUOUS` when b > 1 or h > 1, with baseCount = b, headCount = h, and evidenceRefs equal to the sorted union per side; each `UNMAPPED` finding has exactly one `UNMAPPED` entry; renumbering occurrences or changing selectors leaves all classifications unchanged.

**Validates: Requirements 10.1, 10.2, 10.3, 10.5, 10.6, 11.1, 11.2, 12.1, 12.2**

### Property 10: Impact change follows the severity order

For any `EXISTING` group, impactChange is `UNKNOWN` if either impact is `unknown`, otherwise `WORSENED`, `IMPROVED`, or `UNCHANGED` according to minor < moderate < serious < critical; `NEW` entries carry headImpact only and `RESOLVED` entries baseImpact only.

**Validates: Requirements 13.1, 13.2, 13.3, 13.4**

### Property 11: Result invariants

For any input (valid, invalid, compatible, or incompatible), the result echoes ExpectedComparison; counts has all six classifications and sums to the number of findings entries; decisionInputsComplete is true iff status is `COMPARABLE_COMPLETE` and `AMBIGUOUS`, `UNMAPPED`, `UNVERIFIED` counts are zero; status `COMPARABLE_COMPLETE` iff compatible with no gap; `INVALID_INPUT` and `INCOMPATIBLE` results have zero findings.

**Validates: Requirements 2.4, 14.2, 14.3, 14.4**

### Property 12: Permutation invariance

For any compatible or incompatible pair, shuffling targets, checks, findings, evidenceRefs, and evidenceFiles on either side yields byte-identical writer output, and the output lists are sorted by the documented keys. evidenceDigests is not shuffled because its sorted order is a validity rule (Req 4.20).

**Validates: Requirements 1.1, 15.1, 15.3**

### Property 13: Canonical writer is idempotent

For any ComparisonResult, the written bytes have lexicographically sorted keys at every level and no insignificant whitespace, and parsing then re-writing them with sorted keys yields the same bytes.

**Validates: Requirements 15.2**

## Error Handling

| Situation | Outcome |
| --- | --- |
| Trusted manifest unparsable or schema-invalid | `TrustedConfigurationException`; no result (Req 3.10) |
| Trusted manifest violates `DUPLICATE_ID` or `SCENARIO_UNDECLARED_TARGET` | `TrustedConfigurationException` naming the code; no result (Req 3.10, 3.12) |
| Contract schema bytes fail to compile | `TrustedConfigurationException`; no result |
| Result or provenance unparsable, duplicate keys, non-UTF-8 | `INVALID_INPUT`, `INPUT_UNPARSABLE` with side |
| Result decimal at an integer location outside the numeric limits (precision > 40, \|scale\| > 20, or > 40 integer digits; for example `1e1000000`) | `INVALID_INPUT`, `INPUT_NUMBER_OUT_OF_LIMITS` per location with side, `field` = JSON Pointer; checked before schema conformance (Req 3.5, 3.11) |
| Trusted manifest decimal at an integer location outside the numeric limits | `TrustedConfigurationException` `MANIFEST_NUMBER_OUT_OF_LIMITS`; no result (Req 3.10, 3.11) |
| Schema non-conformance (including `schemaVersion` ≠ `2.0.0`, unknown property, `uuid`/`date-time`/`uri` format violation) | `INVALID_INPUT`, `INPUT_SCHEMA_INVALID` per library error, `field` = JSON Pointer |
| Schema-conformant result the mapper cannot represent (`ScanResultMappingException`) | `INVALID_INPUT`, `INPUT_MAPPING_INVALID` at the mapper's JSON Pointer |
| Result or provenance bytes absent (`null`) | `INVALID_INPUT`, `INPUT_UNPARSABLE` (`field` `""` for the result, `/provenance` for the sidecar) |
| Any other runtime exception while processing an uploaded side | Propagates (programming error); no result is produced |
| Provenance version or required field wrong | `INVALID_INPUT`, `PROVENANCE_INVALID` |
| Coverage, check-shape, or finding-relationship violation | `INVALID_INPUT` with the shared `validate.ts` code; problems from both sides collected |
| `FAILED` check without finding, `PASSED` check with finding, or finding without `FAILED` check | `INVALID_INPUT`, `CHECK_FINDING_MISMATCH`; never classified (so never `RESOLVED`) |
| Evidence_Metadata inconsistent | `INVALID_INPUT`, `PROVENANCE_EVIDENCE_INVALID`; evidence bytes are not available and digests are not recomputed (Req 4.22) |
| Compatibility failure | `INCOMPATIBLE`, every problem listed |
| Coverage gap | `COMPARABLE_INCOMPLETE`; affected findings `UNVERIFIED` |
| Malformed `ExpectedComparison` | `IllegalArgumentException` naming the field (programming error in trusted orchestration) |
| `null` required component in a domain record | `NullPointerException` from the compact constructor |

Problem values are short strings (IDs, hashes, enum names). They never include messages, selectors, or full payloads. The engine never throws for valid domain input.

## Testing Strategy

Frameworks: JUnit 5 (Jupiter) for all implemented tests. Exact versions of JUnit 5, Jackson, and `networknt/json-schema-validator` are verified against Maven Central at implementation time.

**Property-based testing: jqwik removed (architecture decision).** jqwik was initially pinned (1.10.2) and then removed from the build, because jqwik 1.10.2 emits an anti-AI-agent usage message. No replacement property-based testing library has been chosen. Properties 1 to 13 stay documented below for a future PBT library choice; PBT is not implemented from scratch. The optional `*` property sub-tasks in `tasks.md` remain optional and are not implemented now. When a library is chosen, each property is one property test with at least 100 tries, tagged in a comment: `Feature: base-head-comparator, Property N: <title>`. Requirements and required example tests are unchanged.

Tests read `Source/contracts/` in place. Surefire passes `-Dinclusiveci.contractsDir=${project.basedir}/../contracts`; a `ContractFiles` test helper resolves examples, schemas, and the manifest from it. Derived fixtures are built in test code from the example trees (`ExampleDerivations`: re-side, set target status, add or remove findings, add a failed keyboard check) and `ProvenanceFixtures.canonicalFor(result)` (mode `canonical`, no relaxed preconditions, `trustedTreeClean` true, `scanner-build` with `commitSha` = side commit, equal dist hashes, `configurationHash` and `scanner.revision` from the result, `dependencies.lockfileSha256` = toolchain lockfile, `withheldDiagnoses` empty, `evidenceFiles` = all evidenceRefs de-duplicated and sorted, `evidenceDigests` = the same paths in the same order with synthetic 64-hex digests). Derivations that make a check `FAILED` also add a Corresponding_Finding, and derivations that remove the last finding of a check set it to `PASSED`, so every derived side satisfies Req 4. `ExpectedComparison` for the example pair is taken from their shared identity. No network.

Example tests (all required):

| Test | Scenario | Expected |
| --- | --- | --- |
| T1 | `valid-clean-base` (BASE) vs `valid-button-regression` (HEAD) | `button-name` NEW, legacy `label` EXISTING, `COMPARABLE_COMPLETE`, decisionInputsComplete true |
| T2 | HEAD findings on both sides (BASE derived by re-siding HEAD content) | all EXISTING |
| T3 | `button-name` in BASE only (derived), HEAD state comparable | RESOLVED |
| T4 | HEAD `payment-button/default` `TARGET_MISSING`, `button-name` in BASE | UNVERIFIED, no RESOLVED, `COMPARABLE_INCOMPLETE`, false |
| T5 | target `EXECUTION_ERROR` with an `ERROR` check, and target with `NOT_RUN` checks, each on BASE and on HEAD | UNVERIFIED, gap entry with affected checks, incomplete |
| T6 | one-at-a-time mutation of every compatibility and provenance field (catalogue in Components) | `INCOMPATIBLE` with that code, zero classifications |
| T7 | only `selector`, `message`, `helpUrl` changed on HEAD | EXISTING |
| T8 | `UNMAPPED` in HEAD only; `UNMAPPED` in BASE only | UNMAPPED, never NEW/EXISTING/RESOLVED |
| T9 | (b,h) = (2,2), (1,2), (2,1), (2,0), (0,2) | each AMBIGUOUS with counts; decisionInputsComplete false |
| T10 | serious→critical, critical→serious, unknown on one side | WORSENED, IMPROVED, UNKNOWN |
| T11 | BASE = `valid-clean-base`; HEAD derived from it with the same run identity, `help-tooltip/tooltip-open` keyboard check FAILED and a `tooltip-keyboard-open` finding with `expected`/`observed` from `valid-keyboard-failure` | keyboard finding NEW (`valid-keyboard-failure` is never compared directly) |
| T12 | shuffled targets, checks, findings, evidenceRefs, evidenceFiles | byte-identical output |
| T13 | adapter: valid result with all optional fields round-trips and is accepted; unknown property, `schemaVersion` 1.0.0, finding on non-`COMPLETED` target, duplicate occurrence, missing required check, `FAILED` check without finding, evidenceRef not in evidenceFiles; all 11 invalid contract examples, each as BASE and as HEAD | INVALID_INPUT for every listed case, including all 11 contract examples with the pointer or rule from `expectations.json` (`invalid-failed-check-without-finding` → `CHECK_FINDING_MISMATCH`); engine never invoked |
| T15 | regression: BASE has `button-name` on `payment-button/default` with AXE `FAILED`; HEAD AXE check `FAILED` but the HEAD finding removed, leaving no `AXE_RULE` finding on that state. Mirror: BASE `tooltip-keyboard-open` keyboard finding with `FAILED` check; HEAD check `FAILED`, finding removed | INVALID_INPUT, HEAD Problem `CHECK_FINDING_MISMATCH` at the check; engine never invoked; no `RESOLVED` entry |
| T16 | format assertion: `runId` `not-a-uuid`; `startedAt` `2026-13-45T25:61:00Z`; an `AXE_RULE` finding `helpUrl` `https://exa mple.com` (space is not allowed in a URI) | INVALID_INPUT, `INPUT_SCHEMA_INVALID` with keyword `format` at `/runId`, `/startedAt`, `/findings/i/helpUrl` |
| T17 | trusted manifest copies (temp directory): duplicate componentId; duplicate stateId in a component; duplicate scenarioId in a state; scenario stableTargetId not in stableTargets; a self-test-only violation | first four throw `TrustedConfigurationException` with `DUPLICATE_ID` / `SCENARIO_UNDECLARED_TARGET` and no result; the self-test-only violation is accepted (Req 3.13) |
| T18 | provenance evidence: duplicate evidenceFiles path; duplicate evidenceDigests path; digest `ABC` (bad format); evidenceDigests unsorted; evidenceDigests path set ≠ evidenceFiles; finding evidenceRef unlisted; withheldDiagnoses evidenceRef unlisted | each INVALID_INPUT, `PROVENANCE_EVIDENCE_INVALID` with side and pointer |
| T19 | validator, one derived side per rule: `CHECK_UNDECLARED`, `CHECK_DUPLICATE`, `FINDING_UNDECLARED_TARGET`, `FINDING_AXE_DISABLED`, `FINDING_UNDECLARED_STABLE_TARGET`, `FINDING_UNDECLARED_SCENARIO`, `FINDING_SCENARIO_TARGET_MISMATCH`, `PASSED` check with a finding, finding with no check of its key, `COVERAGE_DUPLICATE_TARGET`, `COVERAGE_UNDECLARED_TARGET`; two simultaneous breakages | `Invalid` with exactly that code (both codes for the double breakage); `CHECK_FINDING_MISMATCH` reported once per mismatch |
| T-INV | `INCOMPATIBLE` and `INVALID_INPUT` results; RESOLVED with a gap in that state | zero classifications, false; RESOLVED never present |
| T-ARCH | core package imports | no `java.io`, `java.nio.file`, `java.net`, `java.time`, `java.util.Random`, Jackson, or Spring imports; no pass/fail component |
| T-FP | known-answer fp1 for `button-name` on `payment-button/default` | value computed independently in the test from the canonical string |

Future (out of scope): T14, a real canonical BASE scan at `1e188c0` vs a demo regression HEAD.

Final acceptance is `./mvnw verify` on a Java 21 runtime with `java -version` and exact test counts recorded. Compiling with `--release 21` on JDK 27 is not sufficient.

## Demo and base-selection context

Recorded for later tasks; no branch work in this spec. Baseline: `Praneeth_dev` at `1e188c088b3ecf5e956e196dfa2ad72bf68a2440`. A demo HEAD branch is created from it later. `baseSelection` is `MERGE_BASE` (provisional, open decision 10.1) with immutable SHAs recorded in `ExpectedComparison`. Both sides are scanned from the same trusted scanner checkout, so `scanner.revision` matches. Changes under `Source/backend/` do not dirty the scanner's trusted tree (`Source/scanner`, `Source/contracts`).

## Decided

| ID | Decision | Outcome |
| --- | --- | --- |
| U1 | Schema conformance in Java | Decided: JSON Schema Draft 2020-12 validation against `Source/contracts/scan-result.schema.json` and `Source/contracts/target-manifest.schema.json` with `networknt/json-schema-validator`, format assertion enabled (`uuid`, `date-time`, `uri`); exact version and API verified and pinned at implementation time. Considered and rejected: relying on the uploader's TypeScript `validateScanResult`, because the backend must not trust the uploader's own validation |

## Unresolved decisions

| ID | Decision | Current proposal |
| --- | --- | --- |
| U2 | JDK 21 installation method | A free JDK 21 (for example Eclipse Temurin 21) installed locally; method not chosen |
| U3 | Exact versions of Maven, Maven Wrapper, Jackson, JUnit 5, jqwik, `networknt/json-schema-validator`, Maven plugins | Verified at implementation time against Maven Central / Apache with checksums recorded |
| U4 | Whether a WORSENED Existing finding blocks (10.3) | Policy decision; comparator only records it |
| U5 | INCOMPLETE vs ERROR mapping (10.4) | Comparator treats every non-`COMPLETED` target as a gap regardless of runStatus |
| U6 | Provenance authentication and trusted ingestion (10.2) | Separate ingestion component |
| U7 | Final base-selection strategy (10.1) | Provisional `MERGE_BASE` |

## Future work

Policy evaluator over `ComparisonResult`; backend ingestion with its own upload validation and authentication; persistence (PostgreSQL, Flyway); Spring Modulith wiring; real BASE/HEAD demo evidence (T14).
