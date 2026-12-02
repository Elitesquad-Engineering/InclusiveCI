package edu.sjsu.inclusiveci.findingevaluation.policy;

import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.assertDecision;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.evaluate;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.problemReason;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.severityCounts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * PT3, PT7, PT8: the policy evaluator on REAL comparator results produced by {@code
 * JsonComparisonAdapter} from the committed, SHA-256-pinned T14 scanner output. Every decision is
 * also checked against Property 1 by {@link PolicyTestResults#evaluate}.
 */
class PolicyEvaluatorRealEvidenceTest {

  private static final String FP_BUTTON_NAME = JsonComparisonRealEvidenceT14Test.FP_BUTTON_NAME;
  private static final String FP_LEGACY_LABEL = JsonComparisonRealEvidenceT14Test.FP_LEGACY_LABEL;

  private static final PolicyReason EXISTING_LABEL =
      new PolicyReason(
          ReasonCode.EXISTING_FINDING, ReasonSeverity.INFO, Classification.EXISTING,
          FindingType.AXE_RULE, "legacy-debt", "default", "label", null, "legacy-input",
          FP_LEGACY_LABEL, Impact.CRITICAL, ImpactChange.UNCHANGED, null, null, null, null, null,
          null, null);

  private static ExpectedComparison runAExpected() {
    return JsonComparisonRealEvidenceT14Test.expected(
        JsonComparisonRealEvidenceT14Test.RUN_A,
        JsonComparisonRealEvidenceT14Test.R0,
        JsonComparisonRealEvidenceT14Test.R1,
        JsonComparisonRealEvidenceT14Test.SCANNER_REVISION);
  }

  @Test
  void pt3_runA_newButtonNameBlocksAndLegacyLabelIsInfo() {
    ComparisonResult result = JsonComparisonRealEvidenceT14Test.runA();
    PolicyDecision decision = evaluate(result);

    PolicyReason buttonName =
        new PolicyReason(
            ReasonCode.NEW_AXE_BLOCKING_IMPACT, ReasonSeverity.BLOCKING, Classification.NEW,
            FindingType.AXE_RULE, "payment-button", "default", "button-name", null,
            "payment-button", FP_BUTTON_NAME, Impact.CRITICAL, null, null, null, null, null, null,
            null, null);
    assertDecision(
        decision,
        PolicyOutcome.BLOCK,
        List.of(buttonName, EXISTING_LABEL),
        severityCounts(0, 1, 0, 1));
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, decision.comparisonStatus());
    assertEquals(result.expected(), decision.expected());
    assertEquals(runAExpected(), decision.expected());
    assertEquals(PolicySnapshot.DEFAULT.policyId(), decision.policyId());
    assertEquals(PolicySnapshot.DEFAULT.policyVersion(), decision.policyVersion());
    assertEquals(ComparisonResult.COMPARATOR_VERSION, decision.comparatorVersion());
    assertEquals(ComparisonResult.FINGERPRINT_VERSION, decision.fingerprintVersion());
  }

  @Test
  void pt7_runB_missingTargetIsInconclusiveNotResolved() {
    ComparisonResult result = JsonComparisonRealEvidenceT14Test.runB();
    PolicyDecision decision = evaluate(result);

    CoverageEntry gap =
        result.coverage().stream()
            .filter(c -> c.componentId().equals("payment-button") && c.stateId().equals("default"))
            .findFirst()
            .orElseThrow();
    // The coverage reason copies the real entry's statuses and error codes.
    assertEquals("TARGET_MISSING", gap.headErrorCode());
    PolicyReason targetMissing =
        new PolicyReason(
            ReasonCode.COVERAGE_TARGET_MISSING, ReasonSeverity.INCONCLUSIVE, null, null,
            "payment-button", "default", null, null, null, null, null, null, null, null, null,
            TargetStatus.COMPLETED, TargetStatus.TARGET_MISSING, gap.baseErrorCode(),
            "TARGET_MISSING");
    PolicyReason unverified =
        new PolicyReason(
            ReasonCode.FINDING_UNVERIFIED, ReasonSeverity.INCONCLUSIVE, Classification.UNVERIFIED,
            FindingType.AXE_RULE, "payment-button", "default", "button-name", null,
            "payment-button", FP_BUTTON_NAME, null, null, null, null, null, null, null, null,
            null);

    assertDecision(
        decision,
        PolicyOutcome.INCONCLUSIVE,
        List.of(targetMissing, unverified, EXISTING_LABEL),
        severityCounts(2, 0, 0, 1));
    assertEquals(null, gap.baseErrorCode());
    assertTrue(decision.reasons().stream().noneMatch(r -> r.severity() == ReasonSeverity.BLOCKING));
    assertTrue(
        decision.reasons().stream().noneMatch(r -> r.code().equals(ReasonCode.RESOLVED_FINDING)));
    assertEquals(ComparisonStatus.COMPARABLE_INCOMPLETE, decision.comparisonStatus());
    assertEquals(result.expected(), decision.expected());
  }

  @Test
  void pt8a_realSwappedSlotsAreInconclusiveWithOneReasonPerProblem() {
    ComparisonResult result =
        JsonComparisonRealEvidenceT14Test.compare(
            runAExpected(),
            JsonComparisonRealEvidenceT14Test.side("A-head"),
            JsonComparisonRealEvidenceT14Test.side("A-base"));
    assertEquals(ComparisonStatus.INCOMPATIBLE, result.status());
    PolicyDecision decision = evaluate(result);

    assertProblemReasons(result, decision, ReasonCode.COMPARISON_INCOMPATIBLE);
    assertTrue(
        decision.reasons().stream().anyMatch(r -> "SIDE_MISMATCH".equals(r.problemCode())),
        "SIDE_MISMATCH reason");
    assertNoProblemValues(result, decision);
  }

  @Test
  void pt8b_invalidInputIsInconclusiveWithoutProblemValues() {
    Problem problem =
        new Problem(
            "PROVENANCE_RELAXED_PRECONDITIONS", "/preconditions", Side.HEAD, null,
            "relaxed: dirty-tree-allowed MARKER-7f3a", null);
    ComparisonResult result = ComparisonResult.invalidInput(runAExpected(), List.of(problem));
    PolicyDecision decision = evaluate(result);

    assertDecision(
        decision,
        PolicyOutcome.INCONCLUSIVE,
        List.of(
            problemReason(
                ReasonCode.COMPARISON_INVALID_INPUT, "PROVENANCE_RELAXED_PRECONDITIONS",
                "/preconditions", Side.HEAD)),
        severityCounts(1, 0, 0, 0));
    assertEquals(ComparisonStatus.INVALID_INPUT, decision.comparisonStatus());
    assertFalse(decision.toString().contains("MARKER-7f3a"));
    assertNoProblemValues(result, decision);
  }

  @Test
  void pt8c_realMixedRunsAreInconclusiveIncludingRunIdMismatch() {
    ComparisonResult result =
        JsonComparisonRealEvidenceT14Test.compare(
            runAExpected(),
            JsonComparisonRealEvidenceT14Test.side("A-base"),
            JsonComparisonRealEvidenceT14Test.side("B-head"));
    assertEquals(ComparisonStatus.INCOMPATIBLE, result.status());
    PolicyDecision decision = evaluate(result);

    assertProblemReasons(result, decision, ReasonCode.COMPARISON_INCOMPATIBLE);
    assertTrue(
        decision.reasons().stream().anyMatch(r -> "RUN_ID_MISMATCH".equals(r.problemCode())),
        "RUN_ID_MISMATCH reason");
    assertNoProblemValues(result, decision);
  }

  // ---------------------------------------------------------------- helpers

  /** INCONCLUSIVE with exactly one problem reason per real problem, all INCONCLUSIVE. */
  private static void assertProblemReasons(
      ComparisonResult result, PolicyDecision decision, String code) {
    assertEquals(PolicyOutcome.INCONCLUSIVE, decision.outcome());
    assertFalse(result.problems().isEmpty());
    List<PolicyReason> expected =
        result.problems().stream()
            .map(p -> problemReason(code, p.code(), p.field(), p.side()))
            .sorted(PolicyEvaluator.REASON_ORDER)
            .toList();
    assertEquals(expected, decision.reasons());
    assertEquals(severityCounts(expected.size(), 0, 0, 0), decision.severityCounts());
  }

  /**
   * No problem value reaches a reason. Values that are also {@link Side} names (SIDE_MISMATCH
   * reports "BASE"/"HEAD") or very short legitimately coincide with the copied {@code side} enum,
   * so for those only the reasons' string fields are checked; longer values must not appear
   * anywhere in a reason's string form.
   */
  private static void assertNoProblemValues(ComparisonResult result, PolicyDecision decision) {
    List<String> values =
        result.problems().stream()
            .flatMap(p -> Stream.of(p.baseValue(), p.headValue(), p.expectedValue()))
            .filter(Objects::nonNull)
            .filter(v -> !v.isEmpty())
            .distinct()
            .toList();
    List<String> sideNames = Arrays.stream(Side.values()).map(Side::name).toList();
    for (PolicyReason reason : decision.reasons()) {
      String text = reason.toString();
      for (String value : values) {
        assertFalse(
            Stream.of(reason.code(), reason.problemCode(), reason.problemField())
                .filter(Objects::nonNull)
                .anyMatch(s -> s.contains(value)),
            "problem value in reason fields: " + value);
        if (value.length() >= 8 && !sideNames.contains(value)) {
          assertFalse(text.contains(value), "problem value in reason: " + value);
        }
      }
    }
  }
}
