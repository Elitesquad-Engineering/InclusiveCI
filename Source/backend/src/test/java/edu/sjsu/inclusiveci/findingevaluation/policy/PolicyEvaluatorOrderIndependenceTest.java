package edu.sjsu.inclusiveci.findingevaluation.policy;

import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.axe;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.comparable;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.evaluate;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.fp;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.gap;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.newKeyboard;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.result;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.unmapped;
import static java.util.Comparator.naturalOrder;
import static java.util.Comparator.nullsFirst;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.AffectedCheck;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * PT14 (decision part), Property 3: permuting findings, coverage and problems of a result yields an
 * equal {@link PolicyDecision} (Req 7.3), and the reasons are ordered per Req 7.2.
 */
class PolicyEvaluatorOrderIndependenceTest {

  private static final int SEEDS = 20;

  /**
   * The Req 7.2 ordering rule, written independently of {@code PolicyEvaluator.REASON_ORDER}:
   * severity rank, then code, componentId, stateId, ruleId, scenarioId, stableTargetId,
   * fingerprint, problemCode, problemField, side, absent values first.
   */
  private static final Comparator<PolicyReason> REQ_7_2 =
      Comparator.comparing(PolicyReason::severity)
          .thenComparing(PolicyReason::code)
          .thenComparing(PolicyReason::componentId, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::stateId, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::ruleId, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::scenarioId, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::stableTargetId, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::fingerprint, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::problemCode, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::problemField, nullsFirst(naturalOrder()))
          .thenComparing(PolicyReason::side, nullsFirst(naturalOrder()));

  // ------------------------------------------------------------------ tests

  @Test
  void richIncompleteResultIsOrderIndependent() {
    ComparisonResult result = richIncomplete();
    PolicyDecision decision = assertOrderIndependent(result);

    assertEquals(PolicyOutcome.INCONCLUSIVE, decision.outcome());
    // The input really exercises every severity and every coverage cause.
    assertEquals(EnumSet.allOf(ReasonSeverity.class), severitiesOf(decision));
    Set<String> codes = decision.reasons().stream().map(PolicyReason::code).collect(Collectors.toSet());
    assertTrue(
        codes.containsAll(
            List.of(
                ReasonCode.COVERAGE_EXECUTION_ERROR, ReasonCode.COVERAGE_TARGET_MISSING,
                ReasonCode.COVERAGE_NOT_RUN, ReasonCode.COVERAGE_GAP,
                ReasonCode.FINDING_AMBIGUOUS, ReasonCode.FINDING_UNMAPPED,
                ReasonCode.FINDING_UNVERIFIED, ReasonCode.NEW_AXE_BLOCKING_IMPACT,
                ReasonCode.NEW_KEYBOARD_FAILURE, ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT,
                ReasonCode.EXISTING_FINDING, ReasonCode.EXISTING_IMPACT_WORSENED,
                ReasonCode.RESOLVED_FINDING)),
        "codes: " + codes);
    // Ties that are decided only by late Req 7.2 keys are present in the output.
    assertTrue(hasAdjacentTieThrough(decision, STABLE_TARGET_ID), "fingerprint tie");
    assertTrue(hasAdjacentTieThrough(decision, SCENARIO_ID), "stableTargetId tie");
  }

  @Test
  void incompatibleResultWithManyProblemsIsOrderIndependent() {
    ComparisonResult result =
        result(
            ComparisonStatus.INCOMPATIBLE,
            List.of(
                new Problem("SIDE_MISMATCH", "/side", Side.HEAD, "HEAD", "BASE", null),
                new Problem("SIDE_MISMATCH", "/side", Side.BASE, "BASE", "HEAD", null),
                new Problem("SIDE_MISMATCH", "/side", null, null, null, null),
                new Problem("RUN_ID_MISMATCH", "/runId", null, "run-1", "run-2", null),
                new Problem("MANIFEST_MISMATCH", "/manifestSha256", Side.HEAD, "x", "y", "z"),
                new Problem("MANIFEST_MISMATCH", "", Side.HEAD, null, null, null),
                new Problem("MANIFEST_MISMATCH", "/manifestSha256/0", Side.HEAD, null, null, null)),
            List.of(),
            List.of());
    PolicyDecision decision = assertOrderIndependent(result);

    assertEquals(PolicyOutcome.INCONCLUSIVE, decision.outcome());
    assertEquals(7, decision.reasons().size());
    assertTrue(
        decision.reasons().stream()
            .allMatch(r -> r.code().equals(ReasonCode.COMPARISON_INCOMPATIBLE)));
    assertTrue(hasAdjacentTieThrough(decision, PROBLEM_FIELD), "side tie");
  }

  @Test
  void realT14RunAIsOrderIndependent() {
    PolicyDecision decision = assertOrderIndependent(JsonComparisonRealEvidenceT14Test.runA());
    assertEquals(PolicyOutcome.BLOCK, decision.outcome());
  }

  @Test
  void realT14RunBIsOrderIndependent() {
    PolicyDecision decision = assertOrderIndependent(JsonComparisonRealEvidenceT14Test.runB());
    assertEquals(PolicyOutcome.INCONCLUSIVE, decision.outcome());
  }

  // ------------------------------------------------------------------ core assertion

  /**
   * Evaluates the result twice (equal decisions), checks Req 7.2 order on the output, then for 20
   * fixed seeds rebuilds the result with shuffled findings, coverage and problems and asserts an
   * equal decision. Also asserts that at least one seed changed the input order.
   */
  private static PolicyDecision assertOrderIndependent(ComparisonResult result) {
    PolicyDecision decision = evaluate(result);
    assertEquals(decision, evaluate(result), "same result evaluated twice");
    assertSortedPerReq72(decision);

    boolean anyOrderChanged = false;
    for (long seed = 1; seed <= SEEDS; seed++) {
      ComparisonResult shuffled = shuffle(result, new Random(seed));
      anyOrderChanged |=
          !shuffled.findings().equals(result.findings())
              || !shuffled.coverage().equals(result.coverage())
              || !shuffled.problems().equals(result.problems());
      assertEquals(decision, evaluate(shuffled), "seed " + seed);
    }
    assertTrue(anyOrderChanged, "no seed changed the input order");
    return decision;
  }

  private static ComparisonResult shuffle(ComparisonResult r, Random random) {
    return new ComparisonResult(
        r.comparatorVersion(),
        r.fingerprintVersion(),
        r.status(),
        r.expected(),
        shuffled(r.problems(), random),
        shuffled(r.coverage(), random),
        shuffled(r.findings(), random),
        r.counts(),
        r.decisionInputsComplete());
  }

  private static <T> List<T> shuffled(List<T> list, Random random) {
    List<T> copy = new ArrayList<>(list);
    Collections.shuffle(copy, random);
    return copy;
  }

  private static void assertSortedPerReq72(PolicyDecision decision) {
    List<PolicyReason> reasons = decision.reasons();
    for (int i = 1; i < reasons.size(); i++) {
      assertTrue(
          REQ_7_2.compare(reasons.get(i - 1), reasons.get(i)) <= 0,
          "reasons " + (i - 1) + " and " + i + " out of Req 7.2 order");
    }
  }

  private static Set<ReasonSeverity> severitiesOf(PolicyDecision decision) {
    Set<ReasonSeverity> set = EnumSet.noneOf(ReasonSeverity.class);
    decision.reasons().forEach(r -> set.add(r.severity()));
    return set;
  }

  /** The Req 7.2 keys in order; indexes below name the last key two reasons share. */
  private static final List<Function<PolicyReason, ?>> REQ_7_2_KEYS =
      List.of(
          PolicyReason::severity, PolicyReason::code, PolicyReason::componentId,
          PolicyReason::stateId, PolicyReason::ruleId, PolicyReason::scenarioId,
          PolicyReason::stableTargetId, PolicyReason::fingerprint, PolicyReason::problemCode,
          PolicyReason::problemField, PolicyReason::side);

  private static final int SCENARIO_ID = 5;
  private static final int STABLE_TARGET_ID = 6;
  private static final int PROBLEM_FIELD = 9;

  /**
   * True when two adjacent, unequal reasons share every Req 7.2 key up to and including index
   * {@code lastEqualKey}, i.e. their order is decided only by a later key.
   */
  private static boolean hasAdjacentTieThrough(PolicyDecision decision, int lastEqualKey) {
    List<PolicyReason> reasons = decision.reasons();
    for (int i = 1; i < reasons.size(); i++) {
      PolicyReason a = reasons.get(i - 1);
      PolicyReason b = reasons.get(i);
      if (a.equals(b)) {
        continue;
      }
      boolean tie = true;
      for (int k = 0; k <= lastEqualKey && tie; k++) {
        tie = Objects.equals(REQ_7_2_KEYS.get(k).apply(a), REQ_7_2_KEYS.get(k).apply(b));
      }
      if (tie) {
        return true;
      }
    }
    return false;
  }

  // ------------------------------------------------------------------ inputs

  /** COMPARABLE_INCOMPLETE with every classification, late-key ties and four kinds of gap. */
  private static ComparisonResult richIncomplete() {
    List<CoverageEntry> coverage =
        List.of(
            comparable("payment-button", "default"),
            comparable("tooltip", "default"),
            comparable("legacy-debt", "default"),
            gap("payment-button", "disabled", TargetStatus.COMPLETED, TargetStatus.EXECUTION_ERROR,
                null, "BROWSER_CRASH"),
            gap("payment-button", "loading", TargetStatus.COMPLETED, TargetStatus.COMPLETED, null,
                null, new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.ERROR,
                    "AXE_TIMEOUT")),
            gap("tooltip", "open", TargetStatus.TARGET_MISSING, TargetStatus.COMPLETED,
                "TARGET_MISSING", null),
            gap("tooltip", "hover", TargetStatus.COMPLETED, TargetStatus.NOT_RUN, null, null),
            gap("legacy-debt", "focus", TargetStatus.COMPLETED, TargetStatus.COMPLETED, null, null,
                new AffectedCheck(Side.BASE, CheckType.KEYBOARD_SCENARIO, "focus-visible",
                    AffectedCheck.MISSING, null)));

    List<ClassifiedFinding> findings =
        List.of(
            // NEW axe, blocking impacts; two differ only in fingerprint, two only in stableTargetId.
            newAxe("button-name", "pay-button", 'a', Impact.CRITICAL),
            newAxe("button-name", "pay-button", 'b', Impact.CRITICAL),
            newAxe("button-name", "cancel-button", 'c', Impact.SERIOUS),
            newAxe("aria-allowed-attr", "pay-button", 'd', Impact.UNKNOWN),
            // NEW axe, non-blocking.
            newAxe("color-contrast", "pay-button", 'e', Impact.MODERATE),
            newAxe("color-contrast", "pay-button", 'f', Impact.MINOR),
            // NEW keyboard.
            newKeyboard("tooltip-keyboard-open", '1', Impact.UNKNOWN),
            newKeyboard("tooltip-keyboard-open", '2', Impact.SERIOUS),
            newKeyboard("tooltip-escape-close", '3', null),
            // EXISTING unchanged and worsened.
            axe(Classification.EXISTING, "legacy-debt", "default", "label", "legacy-input", fp('g'),
                Impact.CRITICAL, Impact.CRITICAL, ImpactChange.UNCHANGED),
            axe(Classification.EXISTING, "legacy-debt", "default", "label", "legacy-input", fp('h'),
                Impact.MODERATE, Impact.SERIOUS, ImpactChange.WORSENED),
            // RESOLVED, tie on everything but fingerprint.
            axe(Classification.RESOLVED, "legacy-debt", "default", "image-alt", "logo", fp('i'),
                Impact.SERIOUS, null, null),
            axe(Classification.RESOLVED, "legacy-debt", "default", "image-alt", "logo", fp('j'),
                Impact.SERIOUS, null, null),
            // AMBIGUOUS, UNVERIFIED.
            axe(Classification.AMBIGUOUS, "payment-button", "default", "region", "pay-button",
                fp('k'), Impact.MODERATE, Impact.MODERATE, null),
            axe(Classification.UNVERIFIED, "tooltip", "open", "aria-tooltip-name",
                "tooltip-trigger", fp('l'), Impact.SERIOUS, null, null),
            axe(Classification.UNVERIFIED, "tooltip", "open", "aria-tooltip-name",
                "tooltip-trigger", fp('m'), Impact.SERIOUS, null, null),
            // UNMAPPED: no fingerprint, differ only in side; two identical-reason duplicates.
            unmapped(Side.BASE, ".a", Impact.SERIOUS),
            unmapped(Side.HEAD, ".b", Impact.SERIOUS),
            unmapped(Side.HEAD, ".c", Impact.SERIOUS));

    return result(ComparisonStatus.COMPARABLE_INCOMPLETE, List.of(), coverage, findings);
  }

  private static ClassifiedFinding newAxe(
      String ruleId, String stableTargetId, char fpChar, Impact head) {
    return axe(
        Classification.NEW, "payment-button", "default", ruleId, stableTargetId, fp(fpChar), null,
        head, null);
  }
}
