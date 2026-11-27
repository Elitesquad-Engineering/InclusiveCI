# InclusiveCI — Complete Architecture Reference

**Document status:** Living reference. Updated 2026-11-26. Describes branch `Praneeth_dev` through the policy-evaluator checkpoint: comparator (`b5f6c15`, `2bf8956`), T14 real evidence (`1a231f6`), policy evaluator (the following commit).
**Purpose:** Self-contained technical reference for any engineer or AI agent taking over this codebase. No prior context is assumed.
**Team:** CMPE 272 Team Elitesquad — Praneeth Kalangi, Arti Nalawade, Navya Illa, Andrew Byi.
**Repository:** `https://github.com/Elitesquad-Engineering/InclusiveCI.git`

---

## 1. Executive summary

InclusiveCI is an accessibility **regression** quality gate for shared web components. For a pull request it:

1. Scans the exact BASE and HEAD Git revisions of a controlled React harness under identical, recorded conditions.
2. Detects selected axe-core rule violations and failures of explicitly authored keyboard scenarios.
3. Classifies findings as **NEW**, **EXISTING**, or **RESOLVED** (with **AMBIGUOUS**, **UNMAPPED**, **UNVERIFIED** as explicit fail-safe outcomes).
4. Will apply a policy and publish one GitHub Check with the decision and evidence (not yet implemented).

A passing check means *no new blocking finding was detected in the selected, completed test states*. It does **not** mean the component is accessible, conformant to WCAG, or free of regressions outside the covered rules and scenarios.

**Core philosophy:** existing accessibility debt is visible but does not block; only what a pull request newly introduces blocks. A harmless DOM change (a wrapper `div`) must never produce a false NEW finding; a missing or failed target must never be reported as RESOLVED.

### What is implemented and what is not

| Module | Status |
|---|---|
| Component harness (React + fixtures + 11 tests) | ✅ Complete, committed |
| Contracts (schemas 2.0.0 + manifest + validator + 39 tests) | ✅ Complete, committed |
| Scanner (one-revision, self-tests, output safety) | ✅ Complete, committed, canonically verified |
| Backend comparator (Java 21, pure engine + adapter) | ✅ All mandatory tasks (1–11, incl. 4.7) done, plus local T14 on real canonical evidence; 771 tests pass on Java 21 |
| Policy evaluator (pure Java, provisional MVP policy) | ✅ Tasks 1–6 done; included in the 771 tests (§6.10) |
| Ingestion API, persistence | ❌ Not started |
| GitHub Check publication, Actions workflow | ❌ Not started (`.github` is a 0-byte file, blocking) |
| Frontend dashboard, Keycloak, Compose | ❌ Not started |

---

## 2. System data flow

```
                    ┌─────────────────────────────────────────────────┐
                    │ Component harness (React, Source/examples/...)    │
                    │  4 components + legacy-debt, 8 fixtures          │
                    └───────────────────────┬─────────────────────────┘
                                            │ scanned by
                    ┌───────────────────────▼─────────────────────────┐
                    │ Trusted scanner (Node, Source/scanner/)           │
                    │  canonical mode: builds exact commit, Chromium,   │
                    │  axe-core, 3 keyboard scenarios                   │
                    │  emits: scan-result.json (contract 2.0.0)        │
                    │         + provenance.json (sidecar 1.1.0)         │
                    │         + evidence/ (digest-verified files)       │
                    └───────────────────────┬─────────────────────────┘
                                            │ one result per side (BASE / HEAD)
                    ┌───────────────────────▼─────────────────────────┐
                    │ Backend comparator (Java 21, Source/backend/)     │
                    │  JsonComparisonAdapter: strict parse → schema →  │
                    │  map → EvidenceValidator (per side)               │
                    │  then: CompatibilityChecker → CoverageAnalyzer   │
                    │  → Classifier → ComparisonResult (JSON)           │
                    └───────────────────────┬─────────────────────────┘
                                            │ (planned)
                    ┌───────────────────────▼─────────────────────────┐
                    │ Policy evaluator ✅ → GitHub Check publication ❌   │
                    │  (NOT IMPLEMENTED)                                │
                    └───────────────────────────────────────────────────┘
```

The contract between scanner and backend is **versioned JSON** (`scan-result.schema.json` 2.0.0), so the scanner (Node) and the comparator (Java) evolve independently. The manifest (`target-manifest.json`, sha256 `80fe7a01…f2ac`) is the shared, trusted declaration of what must be covered on both sides.

---

## 3. Module 1 — Component harness

**Path:** `Source/examples/component-harness/` · React 19.3.1, TypeScript, Vite 8.3.8, Playwright 1.65.1, @axe-core/playwright 4.14.0, axe-core 4.14.1.

### 3.1 Components and stable identities

Five components, each identified by `data-component-id`; each declares stable targets via `data-testid`. **These IDs are contract-level identity. Never change them without versioning the manifest.**

| Component | data-component-id | data-testid stable targets |
|---|---|---|
| PaymentButton | `payment-button` | `payment-button`, `payment-status` |
| EmailField | `email-field` | `email-input` |
| HelpTooltip | `help-tooltip` | `tooltip-trigger` |
| ConfirmationModal | `confirmation-modal` | `modal-trigger`, `outside-dialog` |
| LegacyDebt (optional) | `legacy-debt` | `legacy-input` |

Readiness signal: `html[data-harness-ready="true"]` (set in a `useEffect` after mount).

### 3.2 Fixtures (query-string selected)

`src/main.tsx` selects a fixture via `?fixture=<name>` (unknown values fall back to `baseline`) and `?legacy=1`:

| Fixture | Deliberate defect |
|---|---|
| `baseline` | none |
| `button-name` | `aria-label` removed from payment button |
| `field-label` | `<label htmlFor>` replaced by a plain span |
| `tooltip-keyboard` | tooltip opens on hover but not on keyboard focus |
| `modal-focus` | dialog uses `show()` (non-modal) instead of `showModal()` |
| `wrapper` | harmless `<div>` around the button (must NOT create a finding) |
| `missing-target` | payment button removed entirely |
| `legacy=1` | pre-existing unlabeled input (existing debt) |

### 3.3 Tests

`tests/harness.spec.ts` — 11 Playwright tests verifying each fixture behaves as documented (including the broken ones). Run: `npm run test:browser` from the harness directory.

---

## 4. Module 2 — Contracts (`Source/contracts/`)

**Runtime:** Node ≥ 22.18.0 (native type stripping), Ajv 8.20.0 (Draft 2020-12, strict, allErrors), ajv-formats 3.0.1. `npm test` → 39 tests, 0 failures.

### 4.1 Files

| File | Purpose |
|---|---|
| `target-manifest.schema.json` | Schema 1.0.0 for the trusted manifest |
| `scan-result.schema.json` | Schema **2.0.0** for one side's scan result (the 2.0.0 breaking change: required per-check execution records, see §4.3) |
| `target-manifest.json` | The real manifest: 5 components, 7 states, 3 keyboard scenarios, 9 self-tests. **sha256 `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`** — any byte change (even whitespace) invalidates every recorded result |
| `src/validate.ts` | `validateManifest(input)` and `validateScanResult(input, manifest, manifestSha256, {canonical})` |
| `examples/` | 4 valid + 11 invalid scan results; `examples/invalid/expectations.json` maps each invalid file to its expected layer and rule |

### 4.2 Two-layer validation

Layer 1 is JSON Schema. Layer 2 (semantic, runs only after Layer 1 passes) enforces what the schema cannot express. Both the TypeScript validator and the Java backend use the **same rule codes**, so both layers speak one vocabulary:

**Coverage:** `COVERAGE_MISSING_TARGET`, `COVERAGE_DUPLICATE_TARGET`, `COVERAGE_UNDECLARED_TARGET`
**Check shape:** `CHECK_UNDECLARED`, `CHECK_DUPLICATE`, `CHECK_MISSING`, `CHECK_NOT_TERMINAL`
**Finding references:** `FINDING_UNDECLARED_TARGET`, `FINDING_ON_NON_COMPLETED_TARGET`, `FINDING_AXE_DISABLED`, `FINDING_UNDECLARED_STABLE_TARGET`, `FINDING_UNDECLARED_SCENARIO`, `FINDING_SCENARIO_TARGET_MISMATCH`
**Identity:** `DUPLICATE_FINDING_OCCURRENCE`
**Check/finding consistency (the anti-false-RESOLVED rule):** `CHECK_FINDING_MISMATCH`
**Provenance/environment:** `COMMIT_SHA_MISMATCH`, `MANIFEST_MISMATCH`, `ENVIRONMENT_MISMATCH`, `NON_CANONICAL_TOOLCHAIN`
**Manifest:** `DUPLICATE_ID`, `SCENARIO_UNDECLARED_TARGET`, `SELF_TEST_*`

### 4.3 Schema 2.0.0: per-check execution records

Every target execution record carries a required `checks` array. Each check is `{checkType: AXE|KEYBOARD_SCENARIO, scenarioId?, status: PASSED|FAILED|ERROR|NOT_RUN, error?}`.

- `PASSED` — ran, no diagnosed failure.
- `FAILED` — ran and **diagnosed** a failure (must have ≥1 matching finding).
- `ERROR` — execution error without diagnosis (must not produce a finding).
- `NOT_RUN` — skipped.

**The critical invariant (rule `CHECK_FINDING_MISMATCH`):** on a COMPLETED target, a FAILED check without a matching finding, a PASSED check with a matching finding, or a finding without a FAILED check of its type are all invalid. This rejects contradictory check/finding evidence: if HEAD's axe check is FAILED but the finding is missing, the evidence is rejected, so it can never be read as "the finding went away." It does **not** guarantee detection of every scanner false negative (a check that wrongly reports PASSED with no finding is internally consistent), and it does not certify accessibility.

### 4.4 Finding identity (contract level)

Identity = `componentId + stateId + (ruleId | scenarioId) + stableTargetId`, plus `occurrence` (1-based ordinal per identity tuple, DOM order). `selector`, `message`, `helpUrl`, accessible names are **evidence only, never identity**. `targetMapping: UNMAPPED` findings have no stableTargetId and require a `selector`; they go to human review and are never matched.

---

## 5. Module 3 — Scanner (`Source/scanner/`)

**Runtime:** Node ≥ 22.18.0. 162 unit tests, 45 browser tests, 9/9 self-tests, all passing. Chromium 159.0.8154.6, Playwright 1.65.1, axe-core 4.14.1. README: `Source/scanner/README.md` (verified results recorded).

### 5.1 Canonical vs diagnostic mode

| Precondition | Canonical (default) | Diagnostic (`--diagnostic`) |
|---|---|---|
| Trusted tree (`Source/scanner`, `Source/contracts`) | must be clean (`git rev-parse HEAD` = scanner.revision) | may be dirty |
| `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` | must be unset | allowed, recorded as `executableOverride: true` |
| Application input | scanner build from the exact commit | build, `--app-dist`, or `--base-url` |
| Result file | `scan-result.json` | `diagnostic-scan-result.json` (never the canonical name) |

Canonical mode re-inspects the trusted tree after the candidate build and before publication (`TRUSTED_TREE_CHANGED` if it moved). This detects tampering during the run; it is **not** sandboxing and not authentication (open decision 10.2).

### 5.2 Source-to-build binding (security boundary — read this)

The scanner builds the candidate itself: `git archive <commitSha> -- <application.path>` into a fresh temp dir **outside** the repository, runs `npm ci` and `npm run build` there with a scrubbed environment (only `PATH`, `HOME`→temp, `TMPDIR`, npm cache, `CI=1`; no tokens), hashes `dist/` before and after the scan (`DIST_MODIFIED` on change). **This executes candidate code as the local user.** The scrubbed env is not a sandbox. During local development, build only reviewed team commits; untrusted PR code must only run in isolated CI (open decision 10.2).

### 5.3 Output safety (Task 5a hardening)

- **Ownership marker:** `.inclusiveci-output`, exact content `{"owner":"inclusiveci-scanner","markerVersion":1}\n`. A non-empty output directory is used only if the marker is valid; otherwise `OUTPUT_DIR_NOT_OWNED` and **nothing is deleted**.
- **Exclusive lock:** `.inclusiveci-lock` created `O_CREAT|O_EXCL|O_NOFOLLOW` containing pid + random token, after the ownership check and before any cleanup. Existing lock of any type → `OUTPUT_DIR_LOCKED`, nothing touched. Released (only if it still holds this session's token) on success, error, SIGINT, SIGTERM. Stale locks (after SIGKILL) are removed manually only.
- **Order:** arguments, run context, trusted manifest, and output path are validated before any destructive step; then lock, then removal of previous owned outputs.
- **Evidence integrity:** every evidence file's sha256 is recorded when written and re-verified before publication; `provenance.json` carries `evidenceDigests` (version 1.1.0). All evidence is written with `O_EXCL|O_NOFOLLOW` under `evidence/<componentId>/<stateId>/`.
- **Publication:** validate via the contract, then write `provenance.json` and the mode-specific result atomically (temp file + fsync + rename).

### 5.4 Self-test command (`self-test`)

Builds the harness once at a commit, then runs all 9 manifest self-tests against that build. Layout: `<out>/self-tests/<suiteId>/` (never reused, never auto-deleted), each self-test in its own child session (own marker + lock + evidence). `report.json` is written atomically after all are evaluated. Suite lock acquired before child locks; children released before the suite.

**Exit codes:** 0 all PASSED · 1 fatal scanner/infrastructure error (no report) · 2 evaluated expectation failure (report written) · 3 recoverable scanner error (truthful report, `passed: false`). All nonzero exits are unsuccessful.

**Fail-closed child classification (Task 6.2):** the *only* recoverable child error is `RESULT_INVALID` (the contract validator rejected the assembled record before anything was written), and only if the child's cleanup succeeded, the child directory holds only the marker, and the shared browser and server are healthy. Every other error — including any unexpected exception (`CHILD_UNEXPECTED_ERROR`) — is fatal: exit 1, no report.

### 5.5 Verified canonical checkpoint (commit `1e188c0`)

Scan of HEAD: exit 0, `runStatus COMPLETE`, 7/7 targets COMPLETED, all 3 keyboard checks PASSED, exactly one finding — the pre-existing legacy `label` on `legacy-debt/default` → `legacy-input` (impact critical). Self-tests 9/9 PASSED. Values: `configurationHash a625d015…b3fd`, harness treeId `f2332c93…fc25`, distTreeHash `88508578…eabe0` (identical before and after).

### 5.6 Key commands

```
cd Source/contracts && npm ci && npm test        # 39 tests
cd Source/scanner  && npm ci && npm test          # 162 tests
cd Source/scanner  && npm run test:browser        # 45 tests
cd Source/scanner  && npm run self-test -- --diagnostic
cd Source/scanner  && npm run scan -- --context <file> --out <dir> \
    --expect-manifest-sha256 80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac
```

---

## 6. Module 4 — Backend comparator (`Source/backend/`)

**Runtime:** Java 21 (Temurin 21.0.13.1), Maven 3.10.2 via pinned wrapper (distribution sha256 `7d69999d218e025cf1c14691ba748a09706e47999bd505009403cef9d757c2df`). Dependencies: jackson-databind 2.22.4, networknt json-schema-validator 2.0.8, junit-jupiter 5.14.4. **No Spring, no database, no HTTP.** jqwik was removed (its 1.10.2 release embeds an anti-AI-agent message). 771 tests pass (see §6.7).

### 6.1 Package architecture (enforced by test)

```
edu.sjsu.inclusiveci.findingevaluation.comparison   ← CORE (pure; no Jackson, no I/O,
                                                     no java.io/nio/net/time, no Random,
                                                     no Spring) — 43 types
edu.sjsu.inclusiveci.findingevaluation.comparison.json  ← ADAPTER (Jackson allowed) — 16 types
```

**Core** (domain + engine): `ExpectedComparison`, `ScanResult`/`TargetExecution`/`Check`/`Finding`/`Toolchain`/… records; `Provenance`; `TrustedManifest`/`ManifestState`/…; `ValidatedSideEvidence` (package-private constructor); `EvidenceValidator`; `Fingerprinter`; `CompatibilityChecker`; `CoverageAnalyzer`; `Classifier`; `ImpactChange`; `ComparisonEngine`; `ComparisonResult` + result records (`Problem`, `CoverageEntry`, `AffectedCheck`, `ClassifiedFinding`); `ValidationOutcome` (sealed: `Valid`/`Invalid`).

**Adapter** (json): `StrictJson`, `IntegerNormalization`, `ContractSchemas`, `SchemaConformance`, `ScanResultJsonMapper`, `ProvenanceJsonMapper`/`ParsedProvenance`, `ManifestJsonMapper`, `JsonIntegers`, `ResultJsonWriter`, `JsonComparisonAdapter`, `SideDocuments` + exceptions.

### 6.2 The validation boundary

`ValidatedSideEvidence` can be constructed **only** by `EvidenceValidator` (package-private constructor). The adapter's pipeline per side is:

```
bytes → StrictJson.parse (INPUT_UNPARSABLE: dup keys, trailing, BOM, non-UTF-8)
      → IntegerNormalization (INPUT_NUMBER_OUT_OF_LIMITS; normalizes 1.0→1 at integer fields)
      → SchemaConformance (INPUT_SCHEMA_INVALID; Draft 2020-12, format assertions on)
      → ScanResultJsonMapper.fromTree (INPUT_MAPPING_INVALID; lossless)
      → provenance bytes → StrictJson → ProvenanceJsonMapper (PROVENANCE_INVALID)
      → EvidenceValidator.validate(slot, …)  ← the only way to ValidatedSideEvidence
```

Both sides are processed fully; all problems from both are collected; the engine is called **only** when both sides are Valid (the engine is injectable, so tests prove it is never invoked on invalid input). `TrustedConfigurationException` (invalid manifest/schemas) propagates — it is a trusted-configuration error, never `INVALID_INPUT`.

### 6.3 Comparison pipeline and status precedence

`ComparisonEngine.compare(ComparisonRequest)` → `ComparisonResult`:

1. `CompatibilityChecker` (20 codes, §6.4). Any problem → **INCOMPATIBLE**: all problems listed, zero classifications, empty coverage, `decisionInputsComplete: false`.
2. `CoverageAnalyzer`: one `CoverageEntry` per manifest state. Comparable only when both sides' targets are COMPLETED with all required checks PASSED/FAILED. Any gap → **COMPARABLE_INCOMPLETE**. This status is *not* empty: it may contain classified findings (NEW/EXISTING/RESOLVED/AMBIGUOUS/UNMAPPED) from comparable states plus UNVERIFIED findings from uncovered states, and `decisionInputsComplete` is always `false`. Only `INVALID_INPUT` and `INCOMPATIBLE` carry zero classifications.
3. `Classifier`: group DECLARED findings by fp1 fingerprint per state; UNMAPPED and gap-state findings handled per §6.5.
4. `ComparisonResult`: status, echoed expected identity, problems, coverage, classified findings, counts (all six), `decisionInputsComplete` (true only when COMPARABLE_COMPLETE **and** zero AMBIGUOUS/UNMAPPED/UNVERIFIED).

**Status precedence:** `INVALID_INPUT` > `INCOMPATIBLE` > `COMPARABLE_INCOMPLETE` > `COMPARABLE_COMPLETE`.

### 6.4 Pair compatibility (trusted identity vs uploaded evidence)

`ExpectedComparison` (from trusted orchestration, never from the uploads) carries: repositoryId, pullRequestNumber, runId, attempt, baseSelection, baseSha, headSha, manifestSha256, configurationHash, scannerRevision. The checker verifies: sides; run identity equal across sides and to expected; commit SHAs; manifest identity/hash; configuration hash (result + each provenance); scanner identity/revision (result + provenance); toolchain equality; `executableOverride` false; environment equal to the manifest; and canonical provenance consistency (mode, relaxed preconditions, trustedTreeClean, build kind/commit, dist hash unchanged, lockfile match). **Timestamps are never compared.** Every problem is reported (no fail-fast), deterministically ordered.

### 6.5 Fingerprint and classification (exact decision table)

`Fingerprinter.fp1(Finding)` = `sha256(UTF-8(["fp1", findingType, componentId, stateId, ruleId|scenarioId, stableTargetId]))` prefixed `fp1:<hex>`. Excludes occurrence, selector, message, helpUrl, impact, expected/observed, evidence. **UNMAPPED findings are rejected, never fingerprinted.**

| Condition (per state) | Classification |
|---|---|
| State not comparable (gap on either side) | every finding on either side → **UNVERIFIED** (never NEW/EXISTING/RESOLVED) |
| UNMAPPED finding (either side) | **UNMAPPED**; never matched; selector never used for matching |
| DECLARED group counts (b, h) = (0, 1) | **NEW** |
| (1, 0), state comparable | **RESOLVED** |
| (1, 1) | **EXISTING** (+ ImpactChange) |
| any b > 1 or h > 1 | **AMBIGUOUS** for the whole group (counts recorded); **never** matched by DOM-order ordinal |

`ImpactChange.of(base, head)` for EXISTING: WORSENED / IMPROVED / UNCHANGED (order minor < moderate < serious < critical), UNKNOWN if either impact is `unknown`. Impact is **not** identity. Whether a WORSENED Existing blocks is a policy decision (open decision 10.3).

### 6.6 Exact number handling (networknt 2.0.8 workaround)

networknt 2.0.8 applies `minimum`/`maximum` to `BigDecimal`-node values beyond long range using only the low 64 bits, so `attempt: 18446744073709551666.0` passed the schema when parsed as a decimal. The fix (Task 4.7, architect-approved): `StrictJson` parses decimals **exactly** as BigDecimal (never via double; limits: document 4 MiB, number 64 chars, depth 64, string 64 Ki); `IntegerNormalization` runs **before** schema conformance and converts integral decimals at the contract's integer locations only (`/attempt`, `/repository/id`, `/pullRequestNumber`, `/environment/viewport/{width,height}`, `/findings/*/occurrence`; manifest: viewport) into exact Int/Long/BigInteger nodes. Values outside the numeric limits (precision ≤ 40, |scale| ≤ 20, integer digits ≤ 40) are rejected as `INPUT_NUMBER_OUT_OF_LIMITS` before any expensive conversion. Provenance and all other locations are never normalized. The manifest's sha256 is always computed from the original bytes.

### 6.7 Test status (771 tests, 0 failures, 0 errors, 0 skipped)

Key suites: DomainRecords 129, CompatibilityChecker 58, JsonComparisonFacade 52 (T12/T13/T-INV), EvidenceValidatorContractExamples 52 (all 11 invalid examples × both slots), IntegralNumberRoundTrip 44, Fingerprinter 27, EvidenceValidatorRules 26 (T19 per-rule), ExpectedComparison 26, ContractExamplesParsing 19, Classifier 14, CoverageAnalyzer 11, ComparisonEngineGapScenarios 10 (T4/T5), JsonComparisonAdapter 10, ComparisonEngineMatchingScenarios 10 (T8/T9/T10), ComparisonEngineScenarios 5 (T1/T2/T3/T7/T11), JsonComparisonRegressionT15 5 (T15), ArchitectureTest 6 (T-ARCH), plus mapper/strictness suites. 31 test classes in total.

Scenario tests of record:
- **T1:** clean BASE vs button-regression HEAD → `button-name` **NEW** (`fp1:220be5f653a45adeb455b834091c2baa9a3b5314b7e15b0614ded5a936c16e42`), legacy `label` **EXISTING**, COMPARABLE_COMPLETE, decisionInputsComplete true.
- **T3:** finding in BASE only, HEAD comparable → RESOLVED.
- **T4/T5:** any coverage gap → findings in that state are **UNVERIFIED**, never RESOLVED/NEW.
- **T7:** only selector/message/helpUrl changed → EXISTING, same fingerprint.
- **T9:** (2,2), (1,2), (2,1), (2,0), (0,2) → all AMBIGUOUS; swapping occurrence numbers does not change the result.
- **T11:** keyboard HEAD derived from clean-base with the same run identity → `tooltip-keyboard-open` **NEW** (`fp1:7435a0be3a2b336ad28ee93f7a60f25c1a4351adb9d5213046ef0585cc96c1bb`).
- **T12:** writer output byte-identical across 25 seeded permutations (shuffled targets/checks/findings/evidenceRefs/evidenceFiles, reordered JSON keys, varied timestamps — but never `evidenceDigests`, which must stay sorted).
- **T-INV:** INVALID_INPUT and INCOMPATIBLE results have zero classifications and never leak payload text (a planted marker string never appears in output).

### 6.8 Backend task status (all mandatory tasks complete)

1. **9.9 (T15) — DONE (5 tests):** engine-level regression — HEAD with AXE check FAILED but the finding dropped must yield `INVALID_INPUT` (`CHECK_FINDING_MISMATCH`), never RESOLVED, through the full adapter. The validator-level guards already exist; T15 proves it end-to-end.
2. **10 (T-ARCH) — DONE (6 tests, `ArchitectureTest`):** architecture test — scan core sources, assert no forbidden imports (com.fasterxml, com.networknt, java.io, java.nio.file, java.net, java.time, java.util.Random, org.springframework), no pass/fail/block/policy component on `ComparisonResult`, no `common` package.
3. **11 — DONE (660 tests, run twice, identical):** final `./mvnw verify` on a real Java 21 runtime; record `java -version`, exact counts, manifest sha256 unchanged, dependency integrity, deterministic writer output.
4. Optional property-based sub-tasks (9.4–9.8) are documented but not implemented (jqwik removed; choose a different PBT library if desired).


### 6.9 T14 — real BASE/HEAD comparison (local)

Four canonical scans (`npm run scan`, no `--diagnostic`, clean trusted tree, scanner revision `2bf8956f`, configurationHash `a625d015…b3fd`, separate `--out` per scan) of three immutable local revisions:

| Rev | SHA | Content |
|---|---|---|
| R0 | `2bf8956f8e113920293bf7fb6825b55e04c7cf9c` | accessible payment button + legacy debt (on `Praneeth_dev`) |
| R1 | `91aaf89f5d8f6e02a0133969c6df9730207fa396` | `aria-label` removed (branch `demo/t14-button-name-regression`) |
| R2 | `550e3550303c678a1ea98a0a57e86a572075961b` | payment button removed (branch `demo/t14-missing-target`, child of R1) |

Byte-identical copies of the eight `scan-result.json`/`provenance.json` files live in `src/test/resources/.../json/t14/`; `JsonComparisonRealEvidenceT14Test` (8 tests) pins each file's SHA-256 and feeds the bytes through `JsonComparisonAdapter` with a trusted `ExpectedComparison`:

- **Run A (R0→R1):** `COMPARABLE_COMPLETE`, `decisionInputsComplete` true; `button-name` **NEW**, legacy `label` **EXISTING** (UNCHANGED); deterministic output.
- **Run B (R1→R2):** `COMPARABLE_INCOMPLETE`, `decisionInputsComplete` false; `payment-button/default` COMPLETED→TARGET_MISSING; `button-name` **UNVERIFIED** (never RESOLVED); `label` still EXISTING.
- **Negatives on real evidence:** mixed runs → `RUN_ID_MISMATCH`/`COMMIT_SHA_MISMATCH`; swapped slots → `SIDE_MISMATCH`; wrong trusted scanner revision → `SCANNER_MISMATCH`; each `INCOMPATIBLE` with zero classifications.

The evidence files themselves (axe JSON, screenshots) are not copied; the comparator never reads evidence bytes.


### 6.10 Policy evaluator (`edu.sjsu.inclusiveci.findingevaluation.policy`)

Pure Java, same purity rules as the comparator core (enforced by `ArchitectureTest`). `PolicyEvaluator.evaluate(ComparisonResult, PolicySnapshot)` returns a `PolicyDecision` with outcome **PASS**, **BLOCK** or **INCONCLUSIVE**, ordered reasons and per-severity counts. It never reclassifies findings, never calls the comparator, and `ComparisonResult` still has no pass/fail field. Spec: `.kiro/specs/policy-evaluator/`.

Algorithm: (1) unsupported `comparatorVersion`/`fingerprintVersion` → INCONCLUSIVE `RESULT_UNSUPPORTED_VERSION`; (2) result-level consistency only (counts, `decisionInputsComplete` formula, status vs problems/coverage/findings) → INCONCLUSIVE `RESULT_INCONSISTENT`; (3) reasons; (4) sort; (5) outcome: any INCONCLUSIVE reason → INCONCLUSIVE, else any BLOCKING → BLOCK, else PASS. PASS is possible only with `COMPARABLE_COMPLETE` and `decisionInputsComplete` true.

**Provisional engineering defaults (architect-approved P1–P8 for the MVP; not professor requirements; need team approval):**

| Input | Reason | Effect |
|---|---|---|
| NEW axe, impact critical / serious / unknown (P1) | `NEW_AXE_BLOCKING_IMPACT` | BLOCK |
| NEW keyboard failure, any impact (P4) | `NEW_KEYBOARD_FAILURE` | BLOCK |
| NEW axe, moderate / minor (P5) | `NEW_AXE_NON_BLOCKING_IMPACT` | warning |
| EXISTING, WORSENED (P3) | `EXISTING_IMPACT_WORSENED` | warning |
| EXISTING / RESOLVED | `EXISTING_FINDING` / `RESOLVED_FINDING` | info |
| INVALID_INPUT / INCOMPATIBLE (per problem; code, field, side only) | `COMPARISON_INVALID_INPUT` / `COMPARISON_INCOMPATIBLE` | INCONCLUSIVE |
| coverage gap (P8: distinct reasons) | `COVERAGE_EXECUTION_ERROR` / `COVERAGE_TARGET_MISSING` / `COVERAGE_NOT_RUN` / `COVERAGE_GAP` | INCONCLUSIVE |
| UNVERIFIED / AMBIGUOUS / UNMAPPED | `FINDING_*` | INCONCLUSIVE |

P2: incomplete evidence overrides BLOCK to INCONCLUSIVE, but confirmed blocking findings stay listed and are stated in the Check title. P6: INCONCLUSIVE maps to `completed`/`failure`, never `neutral`/`skipped` (required checks can treat those as successful). P7: exceptions/waivers deferred. The only tunable is `PolicySnapshot.blockingAxeImpacts`; `PolicySnapshot.DEFAULT` is `inclusiveci-default` 0.1.0.

**Output.** `PolicyDecisionJsonWriter` (canonical JSON, same rules as `ResultJsonWriter`). `CheckPresenter` → `CheckPresentation(status, conclusion, title, summary)`: PASS `success`, BLOCK and INCONCLUSIVE `failure` with distinct titles. The summary renders only enum names, counts, IDs, fingerprints and reason/problem codes, fields and sides; every value is treated as untrusted (control characters replaced, bounded to 120 characters, Markdown-escaped, only inside table cells). Problem values, messages, selectors, help URLs and evidence paths are never copied. At most 50 reasons are listed, BLOCKING first, with per-severity omitted counts; severity counts cover all reasons; title ≤ 255 (design choice), summary ≤ 65,535 (GitHub limit).

**Real T14 through the evaluator:** run A → BLOCK (`button-name` NEW critical; legacy `label` info); run B → INCONCLUSIVE (`COVERAGE_TARGET_MISSING`, `FINDING_UNVERIFIED`, no RESOLVED); swapped slots / mixed runs → INCONCLUSIVE (`COMPARISON_INCOMPATIBLE`).

**Tests:** 103 new (domain 30, rules 30, presenter 16, JSON writer 8, smoke 5, real evidence 5, order independence 4, ArchitectureTest +5), including 20-seed shuffle determinism and marker-based leak tests.

---

## 7. Trust boundaries

| Input | Trust | Enforcement |
|---|---|---|
| `target-manifest.json` + schemas (scanner's own checkout) | **Trusted** | sha256 pinned (`--expect-manifest-sha256`); canonical mode requires a clean trusted tree before and after the run |
| `ExpectedComparison` (backend) | **Trusted** (from run registration) | never derived from uploaded evidence |
| Uploaded scan results + provenance | **Untrusted** | full adapter pipeline; both TypeScript and Java validators; problems never echo payload content |
| Candidate repository code | **Untrusted** | executed only in a fresh temp dir with a scrubbed environment — **not a sandbox**; reviewed team commits only until CI isolation exists (open decision 10.2) |
| `--base-url` (diagnostic) | Manual, local only | can reach any HTTP(S) host; never expose to untrusted input |

**What provenance does and does not prove:** `provenance.json` records *what ran* (mode, scanner revision, build commands, dist hashes, evidence digests). It is self-reported. It does not authenticate the uploader or prove authentic execution. Digests detect byte changes relative to the recorded values; a replaced file plus a replaced digest would pass. Trusted ingestion and runner authentication are a separate, future component (open decision 10.2).

---

## 8. End-to-end flow (planned vs existing)

| Step | Status |
|---|---|
| 1. PR event → run registration with immutable base/head SHAs, baseSelection | ❌ planned (MERGE_BASE provisional) |
| 2. Actions workflow scans both revisions with the same trusted scanner, separate `--out` per side | ❌ planned (blocked: `.github` is a 0-byte file) |
| 3. Scanner emits contract-valid canonical results + provenance + evidence per side | ✅ done (verified at `1e188c0`) |
| 4. Backend ingests both sides (idempotent, conflict-rejecting) | ❌ planned |
| 5. Comparator validates + classifies | ✅ done (adapter + engine; T14 proven locally on real canonical scans, §6.9) |
| 6. Policy evaluation over `ComparisonResult` | ✅ done locally (§6.10): PASS / BLOCK / INCONCLUSIVE plus a `CheckPresentation`; not yet wired to ingestion or GitHub |
| 7. GitHub Check publication (outbox, stored Check Run ID, retry/reconcile) | ❌ planned |
| 8. Demo: real PR — new `button-name` blocks, fix passes, legacy stays Existing, wrapper no false New, missing target errors | ⚠️ partial: the local comparison half is done (T14, §6.9); no GitHub PR, workflow, policy or Check exists yet |

---

## 9. Open decisions (do not resolve silently)

| ID | Decision | Current position |
|---|---|---|
| 10.1 | Base-selection strategy | Provisional `MERGE_BASE`; record strategy + immutable SHAs per run |
| 10.2 | Trusted scanner provenance / uploader authentication | Unresolved; provenance is consistency-only |
| 10.3 | Does a WORSENED Existing finding block? | Policy decision; comparator records it only |
| 10.4 | INCOMPLETE vs ERROR mapping | Comparator treats every non-COMPLETED target as a gap regardless of runStatus |
| 10.5 | GitHub Check semantics | Unmapped |

Additional environment notes: Docker is not installed (affects the planned PostgreSQL/Flyway backend); OpenJDK 27 is the system default but the backend enforces Java 21 via the Maven enforcer; the local Node is v26.12.1 (scanner requires ≥ 22.18.0, satisfied).

---

## 10. Handover notes for a new agent

### 10.1 Build and verify every module

```
# Contracts (Node >= 22.18.0)
cd Source/contracts && npm ci && npm test          # 39 tests, 0 failures

# Scanner (Node >= 22.18.0, Chromium installed)
cd Source/scanner && npm ci
npm test                                           # 162 tests
npm run test:browser                               # 45 tests
npm run self-test -- --diagnostic                  # 9/9 PASSED

# Backend (Java 21 required — set JAVA_HOME)
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
cd Source/backend && ./mvnw verify                 # 771 tests
```

### 10.2 Invariants you must never break

1. **Never modify** `Source/contracts/target-manifest.json` (sha256 `80fe7a01…f2ac`), the schemas, the harness components' stable IDs, or the scanner's contract emission, without an explicit version bump and approval. Every recorded result and the whole comparison identity depend on them.
2. **Core package purity:** nothing under `…/comparison/` (excluding `…/comparison/json/`) may import Jackson, networknt, `java.io`, `java.nio.file`, `java.net`, `java.time`, `java.util.Random`, or Spring. Task 10's T-ARCH test enforces this.
3. **No pass/fail in the comparator.** `ComparisonResult` has no policy, verdict, gate, or block field. Policy is a separate, later component.
4. **Incomplete evidence never yields success.** Invalid input or incompatibility → zero classifications. A coverage gap → `COMPARABLE_INCOMPLETE`: findings in uncovered states are UNVERIFIED (never RESOLVED/NEW), comparable states may still be classified. In every case `decisionInputsComplete` is `false`.
5. **`ValidatedSideEvidence` is constructed only by `EvidenceValidator`.** Do not widen its constructor.
6. **Numbers:** exact BigDecimal semantics; normalization only at contract integer locations; `evidenceDigests` must stay sorted by path.
7. **Scanner output safety:** ownership marker and lock before any cleanup; never delete outside the owned directory; one `--out` per run/attempt/side.
8. **Candidate builds execute candidate code.** Only reviewed team commits locally; untrusted PRs need CI isolation first.

### 10.3 Immediate next steps (in order)

1. (Done) Backend tasks 9.9, 10, 11 are complete (§6.8).
2. (Done) Task 9–11 work committed in `2bf8956`.
3. (Done locally) T14: canonical BASE/HEAD scans of two local demo revisions compared through the adapter (§6.9). Still to do: the same flow driven by a real GitHub pull request.
4. (Done) Policy evaluator over `ComparisonResult` (§6.10); P1–P8 still need team approval.
5. Minimal ingestion + persistence (idempotent per (run, attempt, side); identical repeat accepted, conflict rejected).
6. GitHub Check publication (outbox, stored Check Run ID, bounded retry, reconcile after ambiguous create).
7. Replace the `.github` file with `.github/workflows/` (needs team coordination — a teammate created the file) and add the Actions workflow.

### 10.4 Where the authoritative details live

- Engineering context, open decisions, delivery priorities: `Source/docs/INCLUSIVECI_ENGINEERING_CONTEXT.md`
- Contract semantics and rule codes: `Source/contracts/README.md` + `src/validate.ts`
- Scanner usage, security, verified results: `Source/scanner/README.md`
- Comparator spec (requirements/design/tasks with full rule tables): `.kiro/specs/base-head-comparator/`
- Scanner task history: `.kiro/specs/one-revision-scanner/tasks.md`; contract history: `.kiro/specs/scanner-evidence-contract/tasks.md`

### 10.5 Known limitations (state these in any report)

- Only 3 authored keyboard scenarios, one browser/viewport (Chromium 1280×800, en-US), one locale. Axe `incomplete` results are not reported.
- Provenance is unauthenticated; installed dependencies are not verified (`installedTreeVerified: false`).
- `.github` is a 0-byte tracked file — no workflow can be added until it is replaced (team coordination required).
- An intermittent `ECONNRESET` in `Source/scanner/test/server.test.ts` ("close() is idempotent…") failed once and was never reproduced; it is recorded as an unresolved test issue in the scanner README.
- Placeholder values in test contexts: `repository.id` 1, `pullRequestNumber` 1, runId a synthetic UUID; the canonical verification's `baseSha` (origin/main `ea6fe348`) was illustrative only — `origin/main` does not contain the harness, so real comparisons must use a BASE that does (see §10.3 step 3).
- T14 is a local comparison only: the demo revisions are local branches (`demo/t14-button-name-regression`, `demo/t14-missing-target`) that are not pushed, and the run contexts use placeholder repository id and PR number 1. No GitHub pull request, Actions workflow, ingestion, policy or Check publication has run.

---

*This document describes code as built by Kiro (Claude) under Principal Architect review, 2026-11-25/26. All test counts and hashes in this document were executed and verified on the recorded runtimes: Node v26.12.1, Temurin OpenJDK 21.0.13.1, Apache Maven 3.10.2, Chromium 159.0.8154.6.*
