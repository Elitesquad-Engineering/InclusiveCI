# Requirements Document

## Introduction

The policy evaluator is the second Finding Evaluation component of the InclusiveCI backend (engineering context section 5 step 6, section 11 step 3). It consumes one `ComparisonResult` produced by the base-head comparator and returns one deterministic `PolicyDecision` with outcome `PASS`, `BLOCK`, or `INCONCLUSIVE`, plus ordered reasons that explain it. It also maps a decision to the text and conclusion a future GitHub Checks adapter will publish.

The comparator is unchanged. The evaluator never reclassifies findings, never adds fields to `ComparisonResult`, and never reads scan results, provenance, or evidence files. It trusts nothing that the `ComparisonResult` does not state, and it fails closed: anything it cannot fully explain is `INCONCLUSIVE`, never `PASS`.

**Policy status.** The default policy in this document (Requirement 4) is a **provisional engineering default**, approved by the architect for MVP implementation (decisions P1–P8 in the design). It is not a professor requirement and still needs team approval.

Scope of this first implementation: pure Java decision logic, a canonical JSON writer for the decision, a pure Check presentation mapper, and JUnit 5 tests. Out of scope: HTTP, GitHub API calls, persistence, ingestion, Spring, configuration loading, exception workflows, and any change to the scanner, contracts, manifest, harness, or comparator.

A `PASS` means no new blocking finding was detected in the selected, completed test states under the recorded configuration. It does not mean the component is accessible or WCAG-conformant.

## Glossary

- **Policy_Evaluator**: The pure function `PolicyEvaluator.evaluate(ComparisonResult, PolicySnapshot) -> PolicyDecision`.
- **Comparison_Result**: The existing comparator output record (`edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult`).
- **Policy_Snapshot**: An immutable record identifying the policy (`policyId`, `policyVersion`) and its one tunable set, `blockingAxeImpacts`.
- **Default_Policy**: `PolicySnapshot.DEFAULT`, the proposed engineering policy of Requirement 4.
- **Policy_Decision**: The evaluator output: outcome, policy identity, comparison identity echo, ordered reasons, and summary counts.
- **Outcome**: One of `PASS`, `BLOCK`, `INCONCLUSIVE`.
- **Reason**: One explanation entry with a stable code, a severity, and identity fields copied from the Comparison_Result.
- **Severity**: `INCONCLUSIVE`, `BLOCKING`, `WARNING`, or `INFO`.
- **Check_Presentation**: The pure mapping of a Policy_Decision to a GitHub Check conclusion, title, and summary text. It performs no network call.
- **Backend_Project**: The single Maven project at `Source/backend/`.
- **Supported_Result**: A Comparison_Result whose `comparatorVersion` is `0.1.0` and `fingerprintVersion` is `fp1`.

## Requirements

### Requirement 1: Separation from the comparator

**User Story:** As a backend developer, I want policy kept apart from comparison, so that changing a policy never changes how findings are classified.

#### Acceptance Criteria

1. THE Policy_Evaluator SHALL compute the Policy_Decision solely from the Comparison_Result and the Policy_Snapshot.
2. THE Policy_Evaluator SHALL NOT modify, re-sort, or re-classify the Comparison_Result, and SHALL NOT call the comparison engine.
3. THE Comparison_Result SHALL remain free of pass, fail, block, verdict, or policy fields.
4. THE Policy_Evaluator SHALL operate without file, network, database, clock, or random-number access and without Spring or JSON library types, in package `edu.sjsu.inclusiveci.findingevaluation.policy`.
5. THE Backend_Project SHALL place JSON writing for the Policy_Decision in package `edu.sjsu.inclusiveci.findingevaluation.policy.json` and add no new dependency.

### Requirement 2: Inputs

**User Story:** As an integrator, I want explicit, immutable inputs, so that a decision can be reproduced from stored data.

#### Acceptance Criteria

1. THE Policy_Snapshot SHALL contain `policyId` (kebab-case), `policyVersion` (semantic version), and `blockingAxeImpacts` (a non-empty set of `Impact`), copied defensively and immutable.
2. WHEN a required input is null, THE Policy_Evaluator SHALL throw `NullPointerException` naming the argument.
3. THE Default_Policy SHALL be `policyId` `inclusiveci-default`, `policyVersion` `0.1.0`, `blockingAxeImpacts` {`CRITICAL`, `SERIOUS`, `UNKNOWN`}.

### Requirement 3: Fail-closed input checks

**User Story:** As a release owner, I want the evaluator to refuse results it cannot trust, so that an inconsistent result can never become a pass.

#### Acceptance Criteria

1. WHEN the Comparison_Result is not a Supported_Result, THE Policy_Evaluator SHALL return outcome `INCONCLUSIVE` with reason `RESULT_UNSUPPORTED_VERSION`.
2. WHEN the Comparison_Result is internally inconsistent, THE Policy_Evaluator SHALL return outcome `INCONCLUSIVE` with reason `RESULT_INCONSISTENT` and no other reasons. These checks cover only `ComparisonResult`-level output invariants of the comparison engine; THE Policy_Evaluator SHALL NOT re-run evidence validation, compatibility checks, coverage analysis, or classification. Inconsistent means any of: the six counts are not all present, a count differs from the number of findings with that classification, `decisionInputsComplete` differs from (status is `COMPARABLE_COMPLETE` AND counts of `AMBIGUOUS`, `UNMAPPED`, `UNVERIFIED` are zero), an `INVALID_INPUT` or `INCOMPATIBLE` result has findings or coverage, a `COMPARABLE_*` result has problems, a `COMPARABLE_COMPLETE` result has a non-comparable coverage entry, or a `COMPARABLE_INCOMPLETE` result has none.
3. THE Policy_Evaluator SHALL NOT throw for an inconsistent or unsupported result.

### Requirement 4: Proposed default policy rules

**User Story:** As a component developer, I want only regressions my change introduced to block, so that existing debt stays visible without blocking unrelated work.

#### Acceptance Criteria

1. WHEN a finding is `NEW` with `findingType` `AXE_RULE` and its `headImpact` is in `blockingAxeImpacts`, THE Policy_Evaluator SHALL add a `BLOCKING` reason `NEW_AXE_BLOCKING_IMPACT`.
2. WHEN a finding is `NEW` with `findingType` `KEYBOARD_SCENARIO`, THE Policy_Evaluator SHALL add a `BLOCKING` reason `NEW_KEYBOARD_FAILURE` regardless of impact.
3. WHEN a finding is `NEW` with `findingType` `AXE_RULE` and its `headImpact` is not in `blockingAxeImpacts`, THE Policy_Evaluator SHALL add a `WARNING` reason `NEW_AXE_NON_BLOCKING_IMPACT`.
4. WHEN a finding is `EXISTING`, THE Policy_Evaluator SHALL add an `INFO` reason `EXISTING_FINDING` and SHALL NOT block because it existed.
5. WHEN an `EXISTING` finding has `impactChange` `WORSENED`, THE Policy_Evaluator SHALL add a `WARNING` reason `EXISTING_IMPACT_WORSENED` and SHALL NOT block for it (open decision 10.3).
6. WHEN a finding is `RESOLVED`, THE Policy_Evaluator SHALL add an `INFO` reason `RESOLVED_FINDING`.
7. WHEN a finding is `AMBIGUOUS`, `UNMAPPED`, or `UNVERIFIED`, THE Policy_Evaluator SHALL add an `INCONCLUSIVE` reason `FINDING_AMBIGUOUS`, `FINDING_UNMAPPED`, or `FINDING_UNVERIFIED` respectively.

### Requirement 5: Comparison status rules

**User Story:** As a release owner, I want incomplete or rejected evidence to be visibly inconclusive, so that missing coverage is never mistaken for success.

#### Acceptance Criteria

1. WHEN the status is `INVALID_INPUT`, THE Policy_Evaluator SHALL add one `INCONCLUSIVE` reason `COMPARISON_INVALID_INPUT` per comparison problem, carrying the problem's `code`, `field`, and `side`.
2. WHEN the status is `INCOMPATIBLE`, THE Policy_Evaluator SHALL add one `INCONCLUSIVE` reason `COMPARISON_INCOMPATIBLE` per comparison problem, carrying the problem's `code`, `field`, and `side`.
3. WHEN a coverage entry is not comparable, THE Policy_Evaluator SHALL add one `INCONCLUSIVE` reason carrying `componentId`, `stateId`, `baseStatus`, `headStatus`, `baseErrorCode`, and `headErrorCode`, with a code that distinguishes the cause (decision P8): `COVERAGE_EXECUTION_ERROR` if either side's status is `EXECUTION_ERROR` or any affected check is `ERROR`; otherwise `COVERAGE_TARGET_MISSING` if either side is `TARGET_MISSING`; otherwise `COVERAGE_NOT_RUN` if either side is `NOT_RUN`; otherwise `COVERAGE_GAP`.
4. THE Policy_Evaluator SHALL NOT copy problem values (`baseValue`, `headValue`, `expectedValue`) into any reason.

### Requirement 6: Outcome

**User Story:** As a reviewer, I want one unambiguous outcome, so that the Check result is predictable.

#### Acceptance Criteria

1. IF any reason has severity `INCONCLUSIVE`, THEN THE Policy_Evaluator SHALL return `INCONCLUSIVE`.
2. IF no reason is `INCONCLUSIVE` and any reason is `BLOCKING`, THEN THE Policy_Evaluator SHALL return `BLOCK`.
3. OTHERWISE THE Policy_Evaluator SHALL return `PASS`.
4. THE Policy_Evaluator SHALL return `PASS` only when the status is `COMPARABLE_COMPLETE` and `decisionInputsComplete` is true.
5. WHEN the outcome is `INCONCLUSIVE`, THE Policy_Decision SHALL still contain every `BLOCKING`, `WARNING`, and `INFO` reason found, except under Requirement 3.2.

### Requirement 7: Decision content and determinism

**User Story:** As an auditor, I want stable decisions, so that the same comparison always yields the same record.

#### Acceptance Criteria

1. THE Policy_Decision SHALL contain `outcome`, `policyId`, `policyVersion`, `comparatorVersion`, `fingerprintVersion`, `comparisonStatus`, the echoed `ExpectedComparison`, the ordered reasons, and counts of reasons per severity (all four keys).
2. THE Policy_Evaluator SHALL order reasons by severity rank (`INCONCLUSIVE`, `BLOCKING`, `WARNING`, `INFO`), then code, componentId, stateId, ruleId, scenarioId, stableTargetId, fingerprint, problemCode, problemField, side, with absent values first.
3. WHEN two Comparison_Results differ only in the order of their findings, coverage, or problems, THE Policy_Evaluator SHALL return equal Policy_Decisions.
4. THE Policy_Decision JSON writer SHALL produce canonical UTF-8 JSON (sorted keys, no insignificant whitespace, null members omitted, no trailing newline), byte-identical for equal decisions.
5. THE Policy_Decision SHALL contain no timestamps, messages, selectors, help URLs, expected/observed text, evidence references, or problem values.

### Requirement 8: Check presentation mapping

**User Story:** As a pull request author, I want the Check to say clearly whether my change is blocked or the evidence is incomplete, so that I act on the right problem.

#### Acceptance Criteria

1. THE Check_Presentation SHALL map `PASS` to conclusion `success`, `BLOCK` to `failure`, and `INCONCLUSIVE` to `failure`, always with status `completed`.
2. THE Check_Presentation SHALL NOT produce conclusion `neutral`, `skipped`, `cancelled`, `timed_out`, or `action_required`.
3. THE Check_Presentation SHALL give `BLOCK` and `INCONCLUSIVE` different titles, and the `INCONCLUSIVE` summary SHALL state that the result is not a pass and that the evidence is incomplete or invalid.
4. THE Check_Presentation summary SHALL render only enum names, counts, IDs, fingerprints, reason codes, and problem codes/fields/sides. It SHALL treat every identifier and problem pointer as untrusted: each rendered value is Markdown-escaped and bounded to 120 characters, and it SHALL NOT render problem values, finding messages, selectors, help URLs, evidence paths, credentials, or any other text from the Comparison_Result.
5. THE Check_Presentation SHALL limit the title to 255 characters (conservative design limit) and the summary to 65535 characters (GitHub's Check output summary limit), and SHALL list at most 50 reasons (design display limit, unrelated to GitHub's annotation limit).
6. THE Check_Presentation summary SHALL include the limitation sentence: a pass covers only the selected, completed test states and is not a WCAG conformance claim.
7. THE Check_Presentation SHALL be deterministic: equal decisions produce identical presentations.
8. WHEN reasons are omitted, THE Check_Presentation SHALL state the number omitted per severity, SHALL keep the severity counts complete (counted over all reasons), and SHALL list `BLOCKING` reasons first so that confirmed blocking findings stay visible.
9. WHEN the outcome is `INCONCLUSIVE` and the decision has `BLOCKING` reasons, THE Check_Presentation title and summary SHALL state the number of confirmed blocking findings (decision P2).

### Requirement 9: Tests

**User Story:** As a maintainer, I want acceptance tests for every rule, so that policy changes are deliberate.

#### Acceptance Criteria

1. THE Backend_Project SHALL include JUnit 5 tests for every scenario in the design's acceptance table, including the real T14 comparison results (run A, run B, and a real `INCOMPATIBLE` pair).
2. THE Backend_Project SHALL extend `ArchitectureTest` so the policy core package obeys the same import restrictions as the comparator core.
3. WHEN `./mvnw clean verify` runs on a Java 21 runtime, THE Backend_Project SHALL report zero failures, errors, and skipped tests.
