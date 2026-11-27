package edu.sjsu.inclusiveci.findingevaluation.policy;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.AffectedCheck;
import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Test helpers that build {@link ComparisonResult} records directly, and the shared Property 1
 * assertion applied to every evaluated decision.
 */
final class PolicyTestResults {

  static final ExpectedComparison EXPECTED =
      new ExpectedComparison(
          1L, 7, "123e4567-e89b-42d3-a456-426614174000", 1, BaseSelection.MERGE_BASE,
          "a".repeat(40), "b".repeat(40), "c".repeat(64), "d".repeat(64), "e".repeat(40));

  private PolicyTestResults() {}

  // ------------------------------------------------------------------ results

  /** All six classification keys, each equal to the number of findings with that classification. */
  static SortedMap<Classification, Integer> counts(List<ClassifiedFinding> findings) {
    SortedMap<Classification, Integer> counts = new TreeMap<>();
    for (Classification c : Classification.values()) {
      counts.put(c, 0);
    }
    findings.forEach(f -> counts.merge(f.classification(), 1, Integer::sum));
    return counts;
  }

  /**
   * A consistent result: counts derived from the findings, {@code decisionInputsComplete} derived by
   * the engine formula.
   */
  static ComparisonResult result(
      ComparisonStatus status,
      List<Problem> problems,
      List<CoverageEntry> coverage,
      List<ClassifiedFinding> findings) {
    SortedMap<Classification, Integer> counts = counts(findings);
    boolean complete =
        status == ComparisonStatus.COMPARABLE_COMPLETE
            && counts.get(Classification.AMBIGUOUS)
                    + counts.get(Classification.UNMAPPED)
                    + counts.get(Classification.UNVERIFIED)
                == 0;
    return new ComparisonResult(
        ComparisonResult.COMPARATOR_VERSION,
        ComparisonResult.FINGERPRINT_VERSION,
        status,
        EXPECTED,
        problems,
        coverage,
        findings,
        counts,
        complete);
  }

  /** {@code COMPARABLE_COMPLETE} with one comparable state per distinct finding state (or one). */
  static ComparisonResult complete(ClassifiedFinding... findings) {
    List<ClassifiedFinding> list = List.of(findings);
    List<CoverageEntry> coverage =
        list.stream()
            .map(f -> f.componentId() + "\u0000" + f.stateId())
            .distinct()
            .map(k -> k.split("\u0000"))
            .map(k -> comparable(k[0], k[1]))
            .toList();
    if (coverage.isEmpty()) {
      coverage = List.of(comparable("payment-button", "default"));
    }
    return result(ComparisonStatus.COMPARABLE_COMPLETE, List.of(), coverage, list);
  }

  // ------------------------------------------------------------------ coverage

  static CoverageEntry comparable(String componentId, String stateId) {
    return new CoverageEntry(
        componentId, stateId, true, TargetStatus.COMPLETED, TargetStatus.COMPLETED, null, null,
        List.of());
  }

  static CoverageEntry gap(
      String componentId,
      String stateId,
      TargetStatus base,
      TargetStatus head,
      String baseErrorCode,
      String headErrorCode,
      AffectedCheck... checks) {
    return new CoverageEntry(
        componentId, stateId, false, base, head, baseErrorCode, headErrorCode, List.of(checks));
  }

  // ------------------------------------------------------------------ findings

  static String fp(char c) {
    return "fp1:" + String.valueOf(c).repeat(64);
  }

  static ClassifiedFinding axe(
      Classification classification,
      String componentId,
      String stateId,
      String ruleId,
      String stableTargetId,
      String fingerprint,
      Impact baseImpact,
      Impact headImpact,
      ImpactChange impactChange) {
    return new ClassifiedFinding(
        classification, fingerprint, FindingType.AXE_RULE, componentId, stateId, ruleId, null,
        TargetMapping.DECLARED, stableTargetId, null, null, null,
        baseImpact == null ? 0 : 1, headImpact == null ? 0 : 1, baseImpact, headImpact,
        impactChange,
        baseImpact == null ? List.of() : List.of("evidence/base.json"),
        headImpact == null ? List.of() : List.of("evidence/head.json"));
  }

  static ClassifiedFinding newAxe(String ruleId, char fpChar, Impact head) {
    return axe(
        Classification.NEW, "payment-button", "default", ruleId, "pay-button", fp(fpChar), null,
        head, null);
  }

  static ClassifiedFinding newKeyboard(String scenarioId, char fpChar, Impact head) {
    return new ClassifiedFinding(
        Classification.NEW, fp(fpChar), FindingType.KEYBOARD_SCENARIO, "tooltip", "default", null,
        scenarioId, TargetMapping.DECLARED, "tooltip-trigger", null, null, null, 0, 1, null, head,
        null, List.of(), List.of("evidence/head.json"));
  }

  static ClassifiedFinding unmapped(Side side, String selector, Impact impact) {
    return new ClassifiedFinding(
        Classification.UNMAPPED, null, FindingType.AXE_RULE, "payment-button", "default",
        "color-contrast", null, TargetMapping.UNMAPPED, null, side, 0, selector,
        side == Side.BASE ? 1 : 0, side == Side.HEAD ? 1 : 0,
        side == Side.BASE ? impact : null, side == Side.HEAD ? impact : null, null,
        side == Side.BASE ? List.of("evidence/base.json") : List.of(),
        side == Side.HEAD ? List.of("evidence/head.json") : List.of());
  }

  // ------------------------------------------------------------------ expected reasons

  /** Expected finding reason: identity fields from the input finding, impact given explicitly. */
  static PolicyReason findingReason(
      String code, ReasonSeverity severity, ClassifiedFinding f, Impact impact) {
    return new PolicyReason(
        code, severity, f.classification(), f.findingType(), f.componentId(), f.stateId(),
        f.ruleId(), f.scenarioId(), f.stableTargetId(), f.fingerprint(), impact, f.impactChange(),
        null, null, f.side(), null, null, null, null);
  }

  static PolicyReason coverageReason(String code, CoverageEntry e) {
    return new PolicyReason(
        code, ReasonSeverity.INCONCLUSIVE, null, null, e.componentId(), e.stateId(), null, null,
        null, null, null, null, null, null, null, e.baseStatus(), e.headStatus(),
        e.baseErrorCode(), e.headErrorCode());
  }

  static PolicyReason problemReason(String code, String problemCode, String field, Side side) {
    return new PolicyReason(
        code, ReasonSeverity.INCONCLUSIVE, null, null, null, null, null, null, null, null, null,
        null, problemCode, field, side, null, null, null, null);
  }

  static PolicyReason bareReason(String code) {
    return new PolicyReason(
        code, ReasonSeverity.INCONCLUSIVE, null, null, null, null, null, null, null, null, null,
        null, null, null, null, null, null, null, null);
  }

  static SortedMap<ReasonSeverity, Integer> severityCounts(
      int inconclusive, int blocking, int warning, int info) {
    SortedMap<ReasonSeverity, Integer> m = new TreeMap<>();
    m.put(ReasonSeverity.INCONCLUSIVE, inconclusive);
    m.put(ReasonSeverity.BLOCKING, blocking);
    m.put(ReasonSeverity.WARNING, warning);
    m.put(ReasonSeverity.INFO, info);
    return m;
  }

  // ------------------------------------------------------------------ evaluation + Property 1

  /** Evaluates without throwing and checks Property 1 on the decision. */
  static PolicyDecision evaluate(ComparisonResult result, PolicySnapshot policy) {
    PolicyDecision decision = assertDoesNotThrow(() -> PolicyEvaluator.evaluate(result, policy));
    assertProperty1(result, decision);
    return decision;
  }

  static PolicyDecision evaluate(ComparisonResult result) {
    return evaluate(result, PolicySnapshot.DEFAULT);
  }

  /**
   * Property 1: PASS implies COMPARABLE_COMPLETE, {@code decisionInputsComplete}, and no
   * INCONCLUSIVE or BLOCKING reason.
   */
  static void assertProperty1(ComparisonResult result, PolicyDecision decision) {
    if (decision.outcome() != PolicyOutcome.PASS) {
      return;
    }
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, decision.comparisonStatus(), "P1 status");
    assertTrue(result.decisionInputsComplete(), "P1 decisionInputsComplete");
    assertTrue(
        decision.reasons().stream()
            .noneMatch(
                r ->
                    r.severity() == ReasonSeverity.INCONCLUSIVE
                        || r.severity() == ReasonSeverity.BLOCKING),
            "P1 no INCONCLUSIVE/BLOCKING reason");
  }

  /** Asserts outcome, full ordered reason list and severity counts. */
  static void assertDecision(
      PolicyDecision decision,
      PolicyOutcome outcome,
      List<PolicyReason> reasons,
      SortedMap<ReasonSeverity, Integer> counts) {
    assertEquals(outcome, decision.outcome(), "outcome");
    assertEquals(reasons, decision.reasons(), "reasons");
    assertEquals(counts, decision.severityCounts(), "severityCounts");
  }
}
