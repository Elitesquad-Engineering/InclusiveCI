package edu.sjsu.inclusiveci.findingevaluation.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Smoke tests for {@link PolicyEvaluator}; the full rule tests are tasks 2.2 to 2.4. */
class PolicyEvaluatorSmokeTest {

  private static final ExpectedComparison EXPECTED =
      new ExpectedComparison(
          1L, 1, "123e4567-e89b-42d3-a456-426614174000", 1, BaseSelection.MERGE_BASE,
          "a".repeat(40), "b".repeat(40), "c".repeat(64), "d".repeat(64), "e".repeat(40));

  private static SortedMap<Classification, Integer> counts(List<ClassifiedFinding> findings) {
    SortedMap<Classification, Integer> counts = new TreeMap<>();
    for (Classification c : Classification.values()) {
      counts.put(c, 0);
    }
    findings.forEach(f -> counts.merge(f.classification(), 1, Integer::sum));
    return counts;
  }

  private static ComparisonResult complete(List<ClassifiedFinding> findings) {
    return new ComparisonResult(
        "0.1.0", "fp1", ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED, List.of(), List.of(),
        findings, counts(findings), true);
  }

  private static ClassifiedFinding newAxe(Impact head) {
    return new ClassifiedFinding(
        Classification.NEW, "fp1:" + "0".repeat(64), FindingType.AXE_RULE, "payment-button",
        "default", "button-name", null, TargetMapping.DECLARED, "pay-button", null, null,
        "#secret-selector", 0, 1, null, head, null, List.of(), List.of("evidence/head.json"));
  }

  @Test
  void cleanResultPasses() {
    PolicyDecision d = PolicyEvaluator.evaluate(complete(List.of()), PolicySnapshot.DEFAULT);
    assertEquals(PolicyOutcome.PASS, d.outcome());
    assertEquals(List.of(), d.reasons());
    assertEquals(4, d.severityCounts().size());
    assertEquals("inclusiveci-default", d.policyId());
  }

  @Test
  void newCriticalAxeBlocks() {
    PolicyDecision d =
        PolicyEvaluator.evaluate(complete(List.of(newAxe(Impact.CRITICAL))), PolicySnapshot.DEFAULT);
    assertEquals(PolicyOutcome.BLOCK, d.outcome());
    PolicyReason r = d.reasons().get(0);
    assertEquals(ReasonCode.NEW_AXE_BLOCKING_IMPACT, r.code());
    assertEquals(Impact.CRITICAL, r.impact());
    assertEquals("button-name", r.ruleId());
  }

  @Test
  void invalidInputCopiesProblemPointerButNotValues() {
    ComparisonResult result =
        ComparisonResult.invalidInput(
            EXPECTED, List.of(new Problem("SCHEMA_INVALID", "/x", Side.HEAD, "b", "secret", "e")));
    PolicyDecision d = PolicyEvaluator.evaluate(result, PolicySnapshot.DEFAULT);
    assertEquals(PolicyOutcome.INCONCLUSIVE, d.outcome());
    PolicyReason r = d.reasons().get(0);
    assertEquals(ReasonCode.COMPARISON_INVALID_INPUT, r.code());
    assertEquals("SCHEMA_INVALID", r.problemCode());
    assertEquals("/x", r.problemField());
    assertEquals(Side.HEAD, r.side());
    assertEquals(false, r.toString().contains("secret"));
  }

  @Test
  void countMismatchIsInconsistentOnly() {
    List<ClassifiedFinding> findings = List.of(newAxe(Impact.CRITICAL));
    ComparisonResult result =
        new ComparisonResult(
            "0.1.0", "fp1", ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED, List.of(), List.of(),
            findings, counts(List.of()), true);
    PolicyDecision d = PolicyEvaluator.evaluate(result, PolicySnapshot.DEFAULT);
    assertEquals(PolicyOutcome.INCONCLUSIVE, d.outcome());
    assertEquals(1, d.reasons().size());
    assertEquals(ReasonCode.RESULT_INCONSISTENT, d.reasons().get(0).code());
    assertNull(d.reasons().get(0).componentId());
  }

  @Test
  void nullArgumentsAreNamed() {
    assertEquals(
        "result",
        assertThrows(NullPointerException.class, () -> PolicyEvaluator.evaluate(null, PolicySnapshot.DEFAULT))
            .getMessage());
    assertEquals(
        "policy",
        assertThrows(NullPointerException.class, () -> PolicyEvaluator.evaluate(complete(List.of()), null))
            .getMessage());
  }
}
