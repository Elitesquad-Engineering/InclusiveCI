# Implementation Plan: Policy Evaluator

## Overview

Pure Java policy evaluation over the existing comparator `ComparisonResult`, in `Source/backend/` package `edu.sjsu.inclusiveci.findingevaluation.policy` (core) and `.policy.json` (writer). The default policy is a **provisional engineering default** (architect-approved P1–P8 for the MVP, pending team approval); implementing it does not make it a professor requirement.

Constraints (apply in every task):
- Create or modify files only under `Source/backend/src/` plus this spec's checkboxes. Do not modify the comparator's behavior or any type in `edu.sjsu.inclusiveci.findingevaluation.comparison` (read-only reuse). Do not modify `Source/scanner/`, `Source/contracts/` (manifest sha256 `80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac`), `Source/examples/`, `pom.xml` dependencies, `.github`, or `.kiro/project_context/`.
- No Spring, database, HTTP, GitHub API, rule engine, DSL, plugin mechanism, or new dependency. JUnit 5 only.
- Run Maven with Java 21: `export JAVA_HOME="$(/usr/libexec/java_home -v 21)"; export PATH="$JAVA_HOME/bin:$PATH"`, then `./mvnw` in `Source/backend`.
- No Git staging, commit, push, or branch changes.

## Tasks

- [x] 1. Implement the policy domain types
  - Create `PolicyOutcome`, `ReasonSeverity` (declaration order is sort rank), `ReasonCode` (string constants for every code in the design's decision table), `PolicySnapshot` (with `DEFAULT`), `PolicyReason`, `PolicyDecision`, and `CheckPresentation` exactly as in the design's Data Models
  - `PolicySnapshot` validates kebab-case `policyId`, semver `policyVersion`, non-empty `blockingAxeImpacts`, and copies the set; `PolicyDecision` copies its list and holds an unmodifiable sorted severity map
  - Tests (PT19): DEFAULT values; null and malformed snapshot fields rejected; immutability of the set, reasons list and severity map
  - _Requirements: 1.4, 2.1, 2.2, 2.3, 7.1_

- [x] 2. Implement `PolicyEvaluator.evaluate`
  - [x] 2.1 Implement the five-step algorithm from the design: version check, consistency check, reasons, sort and count, outcome with the PASS invariant
    - Consistency rules exactly as Requirement 3.2 (result-level invariants only; never re-run validation, compatibility, coverage or classification); each violation returns only `RESULT_INCONSISTENT`
    - Coverage-gap codes per Requirement 5.3: `COVERAGE_EXECUTION_ERROR`, `COVERAGE_TARGET_MISSING`, `COVERAGE_NOT_RUN`, `COVERAGE_GAP`
    - Reasons copy only enum values, manifest IDs, fingerprints, and problem `code`/`field`/`side`; never problem values
    - _Requirements: 1.1, 1.2, 3.1, 3.2, 3.3, 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 5.1, 5.2, 5.3, 5.4, 6.1, 6.2, 6.3, 6.4, 6.5, 7.2_
  - [x] 2.2 Write rule tests on constructed results (PT1, PT2, PT4, PT5, PT6, PT9, PT10, PT11, PT12, PT13)
    - Build `ComparisonResult` records directly with consistent counts; a shared assertion checks Property 1 (PASS ⇒ COMPARABLE_COMPLETE, `decisionInputsComplete`, no INCONCLUSIVE/BLOCKING reason) on every result
    - _Requirements: 3.1, 3.2, 4.1, 4.2, 4.3, 4.4, 4.5, 4.6, 4.7, 6.1, 6.2, 6.3, 6.4, 6.5, 9.1_
  - [x] 2.3 Write real-evidence tests (PT3, PT7, PT8) using the committed T14 resources through `JsonComparisonAdapter`
    - Run A → BLOCK with `NEW_AXE_BLOCKING_IMPACT` (`button-name`, `fp1:220be5f6…6e42`) and INFO `EXISTING_FINDING` (`label`); run B → INCONCLUSIVE with `COVERAGE_TARGET_MISSING` (payment-button/default COMPLETED→TARGET_MISSING) and `FINDING_UNVERIFIED`; swapped-slot pair → INCONCLUSIVE with `COMPARISON_INCOMPATIBLE` including `SIDE_MISMATCH`; `ComparisonResult.invalidInput` → `COMPARISON_INVALID_INPUT`
    - Reuse the T14 helpers (extract a small shared helper only if needed)
    - _Requirements: 4.1, 4.4, 5.1, 5.2, 5.3, 6.1, 6.2, 9.1_
  - [x] 2.4 Write order-independence tests (PT14, decision part)
    - 20 seeded shuffles of findings, coverage and problems give equal decisions
    - _Requirements: 7.2, 7.3_

- [x] 3. Implement `PolicyDecisionJsonWriter` and its tests
  - Canonical UTF-8 JSON with the same rules as the comparator's `ResultJsonWriter` (sorted keys, compact, null members omitted, all four severity counts, no trailing newline)
  - Tests: exact bytes for a small decision; byte-identical output across the PT14 shuffles; PT16 JSON part (a marker planted in finding message, selector, help URL and a problem `headValue` never appears)
  - _Requirements: 1.5, 7.4, 7.5, 5.4_

- [x] 4. Implement `CheckPresenter` and its tests
  - Conclusion, titles and summary layout exactly as the design's Check presentation section; every identifier and pointer treated as untrusted (escaped, newlines replaced, bounded to 120 characters); display order BLOCKING first; 50-reason and 65535/255-character limits
  - Tests: PT15 (conclusions, distinct BLOCK/INCONCLUSIVE titles, inconclusive "not a pass" sentence, limitation sentence, never `neutral`/`skipped`); PT12 presentation part (inconclusive title states the confirmed blocking count); PT16 presentation part (marker absent, `|*_<>` escaped, newline replaced, 500-character value bounded); PT17 (60 reasons, 3 BLOCKING last in decision order → 50 listed with BLOCKING first, 10 omitted with per-severity breakdown, full severity counts, length limits); presentations equal across PT14 shuffles
  - _Requirements: 8.1, 8.2, 8.3, 8.4, 8.5, 8.6, 8.7, 8.8, 8.9_

- [x] 5. Extend `ArchitectureTest` (PT18)
  - Apply the comparator-core import restrictions to `src/main/java/edu/sjsu/inclusiveci/findingevaluation/policy/` (excluding `json/`); assert the comparator core does not import the policy package; assert the scan found the policy files so it cannot pass vacuously
  - _Requirements: 1.3, 1.4, 9.2_

- [x] 6. Final checkpoint - Ensure all tests pass
  - Run `./mvnw clean verify` on Java 21; record `java -version`, exact test totals (previous 668 plus the new tests), zero failures, errors and skipped; confirm the manifest sha256 and that no comparator type changed (`git diff --stat` on the comparison package is empty)
  - Ensure all tests pass, ask the user if questions arise.
  - _Requirements: 9.3_

## Notes

- No optional property-test sub-tasks: jqwik was removed from the project, and Properties 1–4 are covered by the example and seeded-shuffle tests above.
- Decisions P1–P8 are architect-approved provisional defaults; they still need team approval before being described as the project's policy.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1"] },
    { "id": 1, "tasks": ["2.1"] },
    { "id": 2, "tasks": ["2.2", "2.3", "2.4", "3"] },
    { "id": 3, "tasks": ["4", "5"] },
    { "id": 4, "tasks": ["6"] }
  ]
}
```
