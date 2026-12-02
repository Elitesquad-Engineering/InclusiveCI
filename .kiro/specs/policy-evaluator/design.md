# Design Document: Policy Evaluator

## Overview

`PolicyEvaluator.evaluate(ComparisonResult, PolicySnapshot)` turns one comparator result into one `PolicyDecision` (`PASS`, `BLOCK`, `INCONCLUSIVE`) with ordered reasons. A separate pure mapper, `CheckPresenter`, turns a decision into the conclusion, title, and summary a future GitHub Checks adapter will publish. A canonical JSON writer serializes the decision for audit and later persistence.

The evaluator adds no classification logic. Every decision is derived from fields the comparator already produced: `status`, `problems`, `coverage`, `findings` (`classification`, `findingType`, `headImpact`, `impactChange`, identity fields, `fingerprint`), `counts`, and `decisionInputsComplete`.

Ownership follows the handoff proposal (engineering context section 4): Governance will own policy configuration; Finding Evaluation applies an immutable `PolicySnapshot`. Until Governance exists, the only snapshot is `PolicySnapshot.DEFAULT`, and the snapshot is passed in explicitly so a stored decision can name the policy that produced it.

**The default policy is a provisional engineering default, approved by the architect for MVP implementation (P1–P8 below). It is not a professor requirement and still needs team approval.**

### Design decisions

- **No rule engine.** The rules are a fixed `switch` over `Classification` and `FindingType`. The only tunable is `blockingAxeImpacts`, a set of `Impact` values.
- **Minimal consistency checks.** The evaluator checks only `ComparisonResult`-level output invariants of the engine (counts, the `decisionInputsComplete` formula, status vs. problems/coverage/findings). It never re-runs evidence validation, compatibility, coverage analysis or classification. `ComparisonResult` itself rejects only nulls, so these cross-field invariants are not enforced anywhere else for a result that did not come from the engine.
- **Fail closed in three places:** an unsupported comparator or fingerprint version, an internally inconsistent result, and the outcome rule (any `INCONCLUSIVE` reason wins). None of these throws, so a caller always gets a decision to publish.
- **`INCONCLUSIVE` beats `BLOCK`.** This follows the approved MVP table (rule 7: an incomplete comparison is never `PASS` and is `INCONCLUSIVE`). Blocking reasons are still listed in an inconclusive decision. Alternative recorded as open decision P2.
- **No untrusted text leaves the evaluator.** Reasons copy only enum values, manifest-declared IDs, fingerprints, and problem `code`/`field`/`side`. Problem values are dropped: `PROVENANCE_RELAXED_PRECONDITIONS` carries free text from uploaded provenance in `headValue`/`baseValue`.
- **Check mapping avoids success-like conclusions for incomplete evidence.** Per the architecture decision, `INCONCLUSIVE` maps to `failure` with its own title, never `neutral` or `skipped`, because GitHub may treat those as passing for required checks. Re-verify this against current GitHub documentation when the publisher is built.

## Architecture

```
ComparisonResult (existing, unchanged)          PolicySnapshot.DEFAULT
          │                                            │
          └──────────────► PolicyEvaluator ◄───────────┘
                              │ 1. version check  → RESULT_UNSUPPORTED_VERSION
                              │ 2. consistency    → RESULT_INCONSISTENT
                              │ 3. status/coverage/finding reasons
                              │ 4. sort reasons, count severities
                              │ 5. outcome: INCONCLUSIVE > BLOCKING > PASS
                              ▼
                        PolicyDecision ──► PolicyDecisionJsonWriter (canonical bytes)
                              │
                              └─────────► CheckPresenter ──► CheckPresentation
                                                             (conclusion, title, summary)
```

Packages:

| Package | Contents | May import |
|---|---|---|
| `edu.sjsu.inclusiveci.findingevaluation.policy` | `PolicyEvaluator`, `PolicySnapshot`, `PolicyDecision`, `PolicyOutcome`, `PolicyReason`, `ReasonSeverity`, `ReasonCode`, `CheckPresenter`, `CheckPresentation` | `java.util`, the comparator core package |
| `edu.sjsu.inclusiveci.findingevaluation.policy.json` | `PolicyDecisionJsonWriter` | Jackson (already a dependency), the policy package |

The policy core obeys the same purity rules as the comparator core (no Jackson, networknt, `java.io`, `java.nio`, `java.net`, `java.time`, randomness, Spring, SQL, Jakarta), enforced by extending `ArchitectureTest`. The comparator package does not depend on the policy package.

## Components and Interfaces

| Component | Interface | Notes |
|---|---|---|
| `PolicyEvaluator` | `public static PolicyDecision evaluate(ComparisonResult result, PolicySnapshot policy)` | Pure; never throws for a non-null result |
| `PolicySnapshot` | `record PolicySnapshot(String policyId, String policyVersion, Set<Impact> blockingAxeImpacts)`; `static final DEFAULT` | Validates kebab-case id, semver version, non-empty set; `Set.copyOf` |
| `PolicyDecision` | record, Data Models | Immutable, defensive copies |
| `PolicyReason` | record, Data Models | All identity fields nullable except `code`, `severity` |
| `ReasonCode` | `final class` of `String` constants | Codes are stable API |
| `CheckPresenter` | `public static CheckPresentation present(PolicyDecision decision)` | Pure string building, Markdown escaping, limits |
| `PolicyDecisionJsonWriter` | `public static byte[] write(PolicyDecision decision)` | Same canonical rules as `ResultJsonWriter` |

### Evaluation algorithm

1. **Version.** If `comparatorVersion` ≠ `0.1.0` or `fingerprintVersion` ≠ `fp1`: return `INCONCLUSIVE` with the single reason `RESULT_UNSUPPORTED_VERSION`.
2. **Consistency** (Req 3.2). Any violation: return `INCONCLUSIVE` with the single reason `RESULT_INCONSISTENT`. Checked: six count keys present; each count equals the number of findings with that classification; `decisionInputsComplete == (status == COMPARABLE_COMPLETE && AMBIGUOUS+UNMAPPED+UNVERIFIED == 0)`; `INVALID_INPUT`/`INCOMPATIBLE` have empty findings and coverage and ≥1 problem; `COMPARABLE_*` have no problems; `COMPARABLE_COMPLETE` has no non-comparable coverage entry; `COMPARABLE_INCOMPLETE` has at least one.
3. **Reasons.**
   - `INVALID_INPUT` → one `COMPARISON_INVALID_INPUT` per problem; `INCOMPATIBLE` → one `COMPARISON_INCOMPATIBLE` per problem (fields `problemCode`, `problemField`, `side`).
   - Each non-comparable coverage entry → `COVERAGE_EXECUTION_ERROR` (either status `EXECUTION_ERROR` or any affected check `ERROR`), else `COVERAGE_TARGET_MISSING`, else `COVERAGE_NOT_RUN`, else `COVERAGE_GAP` (decision P8).
   - Each finding → the reasons in the decision table below (an `EXISTING` finding can yield two: `EXISTING_FINDING` and `EXISTING_IMPACT_WORSENED`).
4. **Order and count.** Sort by Req 7.2; count per severity (all four keys, zeros included).
5. **Outcome.** `INCONCLUSIVE` if any `INCONCLUSIVE` reason; else `BLOCK` if any `BLOCKING`; else `PASS`. Then assert the invariant `PASS ⇒ status == COMPARABLE_COMPLETE && decisionInputsComplete` (an `IllegalStateException` here is a programming error; steps 2 and 5 make it unreachable).

### Proposed decision table (Default_Policy)

| Comparison input | Reason code | Severity | Effect on outcome |
|---|---|---|---|
| unsupported `comparatorVersion`/`fingerprintVersion` | `RESULT_UNSUPPORTED_VERSION` | INCONCLUSIVE | INCONCLUSIVE |
| inconsistent result | `RESULT_INCONSISTENT` | INCONCLUSIVE | INCONCLUSIVE |
| status `INVALID_INPUT` (per problem) | `COMPARISON_INVALID_INPUT` | INCONCLUSIVE | INCONCLUSIVE |
| status `INCOMPATIBLE` (per problem) | `COMPARISON_INCOMPATIBLE` | INCONCLUSIVE | INCONCLUSIVE |
| non-comparable coverage entry | `COVERAGE_EXECUTION_ERROR` / `COVERAGE_TARGET_MISSING` / `COVERAGE_NOT_RUN` / `COVERAGE_GAP` | INCONCLUSIVE | INCONCLUSIVE |
| `UNVERIFIED` finding | `FINDING_UNVERIFIED` | INCONCLUSIVE | INCONCLUSIVE |
| `AMBIGUOUS` finding | `FINDING_AMBIGUOUS` | INCONCLUSIVE | INCONCLUSIVE |
| `UNMAPPED` finding | `FINDING_UNMAPPED` | INCONCLUSIVE | INCONCLUSIVE |
| `NEW` `AXE_RULE`, headImpact ∈ {critical, serious, unknown} | `NEW_AXE_BLOCKING_IMPACT` | BLOCKING | BLOCK |
| `NEW` `KEYBOARD_SCENARIO` (any impact) | `NEW_KEYBOARD_FAILURE` | BLOCKING | BLOCK |
| `NEW` `AXE_RULE`, headImpact ∈ {moderate, minor} | `NEW_AXE_NON_BLOCKING_IMPACT` | WARNING | none |
| `EXISTING` with `impactChange` `WORSENED` | `EXISTING_IMPACT_WORSENED` (+ `EXISTING_FINDING`) | WARNING | none (open decision 10.3) |
| `EXISTING` | `EXISTING_FINDING` | INFO | none |
| `RESOLVED` | `RESOLVED_FINDING` | INFO | none |

Note: `status` `COMPARABLE_INCOMPLETE` and `decisionInputsComplete` false never need a reason of their own. The consistency check guarantees each is explained by at least one `COVERAGE_*` or `FINDING_*` inconclusive reason.

### Check presentation

| Outcome | status | conclusion | Title (≤ 255 chars) |
|---|---|---|---|
| PASS | completed | success | `InclusiveCI: no new blocking accessibility findings` |
| BLOCK | completed | failure | `InclusiveCI: N new blocking accessibility finding(s)` |
| INCONCLUSIVE | completed | failure | `InclusiveCI: inconclusive — evidence incomplete or invalid (not a pass)`, plus `; N confirmed blocking finding(s)` when the decision has BLOCKING reasons |

Summary (Markdown, ≤ 65535 chars): outcome line; for `INCONCLUSIVE`, the sentence "This is not a pass: the accessibility evidence was incomplete, invalid, or ambiguous." and, when present, "N confirmed blocking finding(s) were also found."; policy id/version; comparison status; severity counts over **all** reasons; a table of at most 50 reasons in display order BLOCKING, INCONCLUSIVE, WARNING, INFO (then the decision order), so confirmed blocking findings are listed first; when truncated, "N reasons omitted (b BLOCKING, i INCONCLUSIVE, w WARNING, n INFO)"; the limitation sentence (Req 8.6). Every rendered value is treated as untrusted and bounded to 120 characters (longer values end in `…`). Every rendered value appears only inside a table cell and is escaped with a backslash for `\`, `` ` ``, `*`, `_`, `[`, `]`, `<`, `>`, `#` and `|`; CR and LF become a space. Valid kebab-case IDs therefore render unchanged.

GitHub facts (architect-verified): the Check output summary limit is 65,535 characters; the 255-character title and 50-reason display limits are our design choices (not GitHub's annotation limit); creating a Check requires a GitHub App with Checks write permission; required checks can treat `neutral` and `skipped` as successful, so `INCONCLUSIVE` uses `failure`. No finding message, selector, help URL, evidence path, problem value, or timestamp is rendered.

## Data Models

```java
public enum PolicyOutcome { PASS, BLOCK, INCONCLUSIVE }

public enum ReasonSeverity { INCONCLUSIVE, BLOCKING, WARNING, INFO }   // declaration order = sort rank

public record PolicySnapshot(String policyId, String policyVersion, Set<Impact> blockingAxeImpacts) {
  public static final PolicySnapshot DEFAULT =
      new PolicySnapshot("inclusiveci-default", "0.1.0", Set.of(Impact.CRITICAL, Impact.SERIOUS, Impact.UNKNOWN));
}

public record PolicyReason(
    String code, ReasonSeverity severity,
    Classification classification,            // null for status/coverage/consistency reasons
    FindingType findingType,
    String componentId, String stateId, String ruleId, String scenarioId, String stableTargetId,
    String fingerprint, Impact impact, ImpactChange impactChange,
    String problemCode, String problemField, Side side,
    TargetStatus baseStatus, TargetStatus headStatus, String baseErrorCode, String headErrorCode) {}

public record PolicyDecision(
    PolicyOutcome outcome,
    String policyId, String policyVersion,
    String comparatorVersion, String fingerprintVersion,
    ComparisonStatus comparisonStatus,
    ExpectedComparison expected,
    List<PolicyReason> reasons,                     // sorted, Req 7.2
    SortedMap<ReasonSeverity, Integer> severityCounts) {}  // all four keys

public record CheckPresentation(String status, String conclusion, String title, String summary) {}
```

`PolicyReason.impact` is `headImpact` for `NEW`, `baseImpact` for `RESOLVED`, `headImpact` for `EXISTING`, null otherwise.

## Correctness Properties

### Property 1: Never pass on incomplete evidence
For every `ComparisonResult`, `outcome == PASS` implies `status == COMPARABLE_COMPLETE`, `decisionInputsComplete`, and no `INCONCLUSIVE` or `BLOCKING` reason.
**Validates: Requirements 3, 5, 6**

### Property 2: Existing debt alone never blocks
A result whose findings are all `EXISTING` or `RESOLVED` and whose status is `COMPARABLE_COMPLETE` yields `PASS`.
**Validates: Requirements 4.4, 4.5, 4.6**

### Property 3: Order independence
Permuting `findings`, `coverage`, or `problems` yields an equal decision and identical JSON bytes.
**Validates: Requirements 7.3, 7.4**

### Property 4: No untrusted text in output
No problem value, message, selector, help URL, or evidence reference from the input appears in the decision JSON or the Check summary.
**Validates: Requirements 5.4, 7.5, 8.4**

## Error Handling

| Condition | Behavior |
|---|---|
| null `result` or `policy` | `NullPointerException` naming the argument |
| invalid `PolicySnapshot` fields | `IllegalArgumentException` at construction |
| unsupported versions | `INCONCLUSIVE`, `RESULT_UNSUPPORTED_VERSION` |
| inconsistent result | `INCONCLUSIVE`, `RESULT_INCONSISTENT` (only reason) |
| PASS invariant violated after step 5 | `IllegalStateException` (unreachable; programming error) |

## Testing Strategy

JUnit 5 only (jqwik stays removed; Properties 1–4 are exercised by example tests plus seeded shuffles). Results are built two ways: (a) `ComparisonResult` records constructed directly in the test, and (b) real T14 results produced by `JsonComparisonAdapter` from the committed `t14/` resources.

| # | Input | Expected |
|---|---|---|
| PT1 | clean `COMPARABLE_COMPLETE`, no findings | PASS, no reasons, conclusion success |
| PT2 | only legacy `label` EXISTING critical, impactChange UNCHANGED (constructed result) | PASS + INFO `EXISTING_FINDING` |
| PT3 | T14 run A (real) | BLOCK: `NEW_AXE_BLOCKING_IMPACT` for `button-name`; INFO `EXISTING_FINDING` for `label` |
| PT4 | NEW `tooltip-keyboard-open`, impact unknown | BLOCK `NEW_KEYBOARD_FAILURE` |
| PT5 | NEW AXE minor; NEW AXE moderate | PASS + WARNING `NEW_AXE_NON_BLOCKING_IMPACT` |
| PT6 | NEW AXE impact unknown | BLOCK (default set contains UNKNOWN) |
| PT7 | T14 run B (real, missing target); constructed EXECUTION_ERROR and NOT_RUN gaps | INCONCLUSIVE: `COVERAGE_TARGET_MISSING` (payment-button/default COMPLETED→TARGET_MISSING) + `FINDING_UNVERIFIED`; EXECUTION_ERROR gap → `COVERAGE_EXECUTION_ERROR`; NOT_RUN gap → `COVERAGE_NOT_RUN`; title is the inconclusive title |
| PT8 | `ComparisonResult.invalidInput(...)`; real T14 swapped-slot pair (INCOMPATIBLE) | INCONCLUSIVE, one reason per problem with code/field/side, no values |
| PT9 | one AMBIGUOUS; one UNMAPPED | INCONCLUSIVE `FINDING_AMBIGUOUS` / `FINDING_UNMAPPED` |
| PT10 | RESOLVED only | PASS + INFO `RESOLVED_FINDING` |
| PT11 | EXISTING WORSENED | PASS + WARNING `EXISTING_IMPACT_WORSENED` |
| PT12 | COMPARABLE_INCOMPLETE that also has a NEW critical in a comparable state | INCONCLUSIVE, the BLOCKING reason still listed; Check title and summary state "1 confirmed blocking finding" |
| PT13 | inconsistent results (count mismatch; `decisionInputsComplete` true with an UNVERIFIED; INCOMPATIBLE with findings); unsupported `fingerprintVersion` | INCONCLUSIVE with only `RESULT_INCONSISTENT` / `RESULT_UNSUPPORTED_VERSION` |
| PT14 | seeded shuffles of findings/coverage/problems (20 seeds) | equal decisions, identical JSON bytes, identical presentations |
| PT15 | presentation: all three outcomes | conclusions success/failure/failure; BLOCK and INCONCLUSIVE titles differ; limitation sentence present; no `neutral`/`skipped` |
| PT16 | presentation safety: marker text in a finding message, selector, help URL and in a problem `headValue`; an identifier and a problem pointer containing `|*_<>`, a newline and 500 characters | marker absent from summary and JSON; Markdown characters escaped; newline replaced; value bounded to 120 characters |
| PT17 | 60 reasons including 3 BLOCKING placed last in decision order | summary lists 50 with all 3 BLOCKING first, states 10 omitted with the per-severity breakdown, severity counts cover all 60, ≤ 65535 chars; title ≤ 255 |
| PT18 | `ArchitectureTest` extended | policy core imports obey comparator-core restrictions; comparator core does not import the policy package |
| PT19 | `PolicySnapshot` | DEFAULT values; rejects bad id/version/empty set; set is immutable |

## Open decisions (provisional defaults, need team approval)

The architect approved these as provisional engineering defaults for the MVP. They are not professor requirements.

| ID | Question | Provisional decision |
|---|---|---|
| P1 | Which NEW axe impacts block | critical, serious and unknown |
| P2 | Incomplete evidence plus a confirmed NEW blocking finding | INCONCLUSIVE; the blocking findings stay prominently reported (title, summary, listed first) |
| P3 | Does a WORSENED EXISTING finding block (engineering open decision 10.3) | no; WARNING |
| P4 | Do all NEW keyboard failures block | yes |
| P5 | NEW moderate/minor axe findings | WARNING |
| P6 | INCONCLUSIVE Check conclusion | `completed`/`failure` with a distinct title; never `neutral` or `skipped` |
| P7 | Exceptions/waivers | deferred to Governance |
| P8 | Incomplete vs execution error (engineering open decision 10.4) | both INCONCLUSIVE, with distinct reasons (`COVERAGE_EXECUTION_ERROR`, `COVERAGE_TARGET_MISSING`, `COVERAGE_NOT_RUN`) |

## Future work

Ingestion and persistence of `ComparisonResult` + `PolicyDecision` (PostgreSQL, Flyway) with decision, audit record and publication command in one transaction; GitHub App and Check Run publisher consuming `CheckPresentation`; Governance-owned policy configuration and exceptions.
