package edu.sjsu.inclusiveci.findingevaluation.policy;

import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.EXPECTED;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.assertDecision;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.axe;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.bareReason;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.comparable;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.complete;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.counts;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.coverageReason;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.evaluate;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.findingReason;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.fp;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.gap;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.newAxe;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.newKeyboard;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.problemReason;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.result;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.severityCounts;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.unmapped;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Rule tests on constructed {@link ComparisonResult} records (design PT1, PT2, PT4, PT5, PT6, PT9,
 * PT10, PT11, PT12, PT13, coverage codes P8, problem-value exclusion). Every decision goes through
 * {@link PolicyTestResults#evaluate}, which asserts it does not throw and checks Property 1.
 */
class PolicyEvaluatorRulesTest {

  private static final ReasonSeverity INCONCLUSIVE = ReasonSeverity.INCONCLUSIVE;
  private static final ReasonSeverity BLOCKING = ReasonSeverity.BLOCKING;
  private static final ReasonSeverity WARNING = ReasonSeverity.WARNING;
  private static final ReasonSeverity INFO = ReasonSeverity.INFO;

  // ------------------------------------------------------------------ PASS / BLOCK / WARNING rules

  @Test
  void pt1CleanCompleteResultPassesWithNoReasons() {
    PolicyDecision d = evaluate(complete());
    assertDecision(d, PolicyOutcome.PASS, List.of(), severityCounts(0, 0, 0, 0));
    assertEquals(PolicySnapshot.DEFAULT.policyId(), d.policyId());
    assertEquals(PolicySnapshot.DEFAULT.policyVersion(), d.policyVersion());
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, d.comparisonStatus());
    assertEquals(EXPECTED, d.expected());
  }

  @Test
  void pt2LegacyExistingCriticalLabelPassesWithInfo() {
    ClassifiedFinding label =
        axe(Classification.EXISTING, "payment-form", "default", "label", "card-number-input",
            fp('1'), Impact.CRITICAL, Impact.CRITICAL, ImpactChange.UNCHANGED);
    PolicyDecision d = evaluate(complete(label));
    assertDecision(
        d,
        PolicyOutcome.PASS,
        List.of(findingReason(ReasonCode.EXISTING_FINDING, INFO, label, Impact.CRITICAL)),
        severityCounts(0, 0, 0, 1));
  }

  @Test
  void pt4NewKeyboardFailureWithUnknownImpactBlocks() {
    ClassifiedFinding kb = newKeyboard("tooltip-keyboard-open", '2', Impact.UNKNOWN);
    PolicyDecision d = evaluate(complete(kb));
    assertDecision(
        d,
        PolicyOutcome.BLOCK,
        List.of(findingReason(ReasonCode.NEW_KEYBOARD_FAILURE, BLOCKING, kb, Impact.UNKNOWN)),
        severityCounts(0, 1, 0, 0));
    assertEquals("tooltip-keyboard-open", d.reasons().get(0).scenarioId());
  }

  @Test
  void pt5NewMinorAndModerateAxeFindingsWarnButPass() {
    ClassifiedFinding moderate = newAxe("color-contrast", '3', Impact.MODERATE);
    ClassifiedFinding minor = newAxe("region", '4', Impact.MINOR);
    PolicyDecision d = evaluate(complete(minor, moderate));
    assertDecision(
        d,
        PolicyOutcome.PASS,
        List.of(
            findingReason(ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, WARNING, moderate, Impact.MODERATE),
            findingReason(ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, WARNING, minor, Impact.MINOR)),
        severityCounts(0, 0, 2, 0));
  }

  @Test
  void pt6NewAxeUnknownImpactBlocksUnderDefault() {
    ClassifiedFinding unknown = newAxe("button-name", '5', Impact.UNKNOWN);
    assertDecision(
        evaluate(complete(unknown)),
        PolicyOutcome.BLOCK,
        List.of(findingReason(ReasonCode.NEW_AXE_BLOCKING_IMPACT, BLOCKING, unknown, Impact.UNKNOWN)),
        severityCounts(0, 1, 0, 0));
  }

  @Test
  void pt6NewAxeSeriousBlocksUnderDefault() {
    ClassifiedFinding serious = newAxe("link-name", '6', Impact.SERIOUS);
    assertDecision(
        evaluate(complete(serious)),
        PolicyOutcome.BLOCK,
        List.of(findingReason(ReasonCode.NEW_AXE_BLOCKING_IMPACT, BLOCKING, serious, Impact.SERIOUS)),
        severityCounts(0, 1, 0, 0));
  }

  @Test
  void pt6CustomBlockingSetMakesSeriousAWarning() {
    PolicySnapshot criticalOnly =
        new PolicySnapshot("critical-only", "1.0.0", Set.of(Impact.CRITICAL));
    ClassifiedFinding serious = newAxe("link-name", '6', Impact.SERIOUS);
    ClassifiedFinding critical = newAxe("button-name", '7', Impact.CRITICAL);

    PolicyDecision seriousOnly = evaluate(complete(serious), criticalOnly);
    assertDecision(
        seriousOnly,
        PolicyOutcome.PASS,
        List.of(
            findingReason(ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, WARNING, serious, Impact.SERIOUS)),
        severityCounts(0, 0, 1, 0));
    assertEquals("critical-only", seriousOnly.policyId());
    assertEquals("1.0.0", seriousOnly.policyVersion());

    assertDecision(
        evaluate(complete(serious, critical), criticalOnly),
        PolicyOutcome.BLOCK,
        List.of(
            findingReason(ReasonCode.NEW_AXE_BLOCKING_IMPACT, BLOCKING, critical, Impact.CRITICAL),
            findingReason(ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, WARNING, serious, Impact.SERIOUS)),
        severityCounts(0, 1, 1, 0));
  }

  @Test
  void pt10ResolvedOnlyPassesWithInfoCarryingBaseImpact() {
    ClassifiedFinding resolved =
        axe(Classification.RESOLVED, "payment-button", "default", "button-name", "pay-button",
            fp('8'), Impact.SERIOUS, null, null);
    PolicyDecision d = evaluate(complete(resolved));
    assertDecision(
        d,
        PolicyOutcome.PASS,
        List.of(findingReason(ReasonCode.RESOLVED_FINDING, INFO, resolved, Impact.SERIOUS)),
        severityCounts(0, 0, 0, 1));
    assertEquals(Impact.SERIOUS, d.reasons().get(0).impact());
  }

  @Test
  void pt11ExistingWorsenedPassesWithInfoAndWarning() {
    ClassifiedFinding worsened =
        axe(Classification.EXISTING, "payment-form", "default", "label", "card-number-input",
            fp('9'), Impact.MODERATE, Impact.SERIOUS, ImpactChange.WORSENED);
    PolicyDecision d = evaluate(complete(worsened));
    assertDecision(
        d,
        PolicyOutcome.PASS,
        List.of(
            findingReason(ReasonCode.EXISTING_IMPACT_WORSENED, WARNING, worsened, Impact.SERIOUS),
            findingReason(ReasonCode.EXISTING_FINDING, INFO, worsened, Impact.SERIOUS)),
        severityCounts(0, 0, 1, 1));
    assertEquals(ImpactChange.WORSENED, d.reasons().get(0).impactChange());
  }

  // ------------------------------------------------------------------ INCONCLUSIVE rules

  @Test
  void pt9AmbiguousFindingIsInconclusive() {
    ClassifiedFinding ambiguous =
        axe(Classification.AMBIGUOUS, "payment-button", "default", "button-name", "pay-button",
            fp('a'), null, null, null);
    ComparisonResult r = complete(ambiguous);
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, r.status());
    assertFalse(r.decisionInputsComplete());
    assertDecision(
        evaluate(r),
        PolicyOutcome.INCONCLUSIVE,
        List.of(findingReason(ReasonCode.FINDING_AMBIGUOUS, INCONCLUSIVE, ambiguous, null)),
        severityCounts(1, 0, 0, 0));
  }

  @Test
  void pt9UnmappedFindingIsInconclusive() {
    ClassifiedFinding um = unmapped(Side.HEAD, "#secret-selector", Impact.SERIOUS);
    ComparisonResult r = complete(um);
    assertFalse(r.decisionInputsComplete());
    PolicyDecision d = evaluate(r);
    assertDecision(
        d,
        PolicyOutcome.INCONCLUSIVE,
        List.of(findingReason(ReasonCode.FINDING_UNMAPPED, INCONCLUSIVE, um, null)),
        severityCounts(1, 0, 0, 0));
    assertEquals(Side.HEAD, d.reasons().get(0).side());
    assertFalse(d.reasons().get(0).toString().contains("#secret-selector"));
  }

  @Test
  void pt12IncompleteWithConfirmedBlockingIsInconclusiveAndKeepsBlockingReason() {
    ClassifiedFinding critical = newAxe("button-name", 'b', Impact.CRITICAL);
    ClassifiedFinding unverified =
        axe(Classification.UNVERIFIED, "payment-button", "open", "button-name", "pay-button",
            fp('c'), null, Impact.CRITICAL, null);
    CoverageEntry gap =
        gap("payment-button", "open", TargetStatus.COMPLETED, TargetStatus.TARGET_MISSING, null,
            "TARGET_NOT_FOUND");
    ComparisonResult r =
        result(
            ComparisonStatus.COMPARABLE_INCOMPLETE,
            List.of(),
            List.of(comparable("payment-button", "default"), gap),
            List.of(critical, unverified));
    PolicyDecision d = evaluate(r);
    assertDecision(
        d,
        PolicyOutcome.INCONCLUSIVE,
        List.of(
            coverageReason(ReasonCode.COVERAGE_TARGET_MISSING, gap),
            findingReason(ReasonCode.FINDING_UNVERIFIED, INCONCLUSIVE, unverified, null),
            findingReason(ReasonCode.NEW_AXE_BLOCKING_IMPACT, BLOCKING, critical, Impact.CRITICAL)),
        severityCounts(2, 1, 0, 0));
    assertEquals(1, d.severityCounts().get(BLOCKING));
    assertEquals(ComparisonStatus.COMPARABLE_INCOMPLETE, d.comparisonStatus());
  }

  // ------------------------------------------------------------------ coverage codes (P8)

  static Stream<Arguments> coverageCases() {
    return Stream.of(
        Arguments.of(
            "execution error status",
            gap("payment-button", "open", TargetStatus.COMPLETED, TargetStatus.EXECUTION_ERROR,
                null, "BROWSER_CRASHED"),
            ReasonCode.COVERAGE_EXECUTION_ERROR),
        Arguments.of(
            "completed both sides, affected check ERROR",
            gap("payment-button", "open", TargetStatus.COMPLETED, TargetStatus.COMPLETED, null,
                null, new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.ERROR,
                    "AXE_TIMEOUT")),
            ReasonCode.COVERAGE_EXECUTION_ERROR),
        Arguments.of(
            "target missing",
            gap("payment-button", "open", TargetStatus.TARGET_MISSING, TargetStatus.COMPLETED,
                "TARGET_NOT_FOUND", null),
            ReasonCode.COVERAGE_TARGET_MISSING),
        Arguments.of(
            "not run",
            gap("payment-button", "open", TargetStatus.COMPLETED, TargetStatus.NOT_RUN, null, null),
            ReasonCode.COVERAGE_NOT_RUN),
        Arguments.of(
            "execution error takes precedence over target missing",
            gap("payment-button", "open", TargetStatus.EXECUTION_ERROR,
                TargetStatus.TARGET_MISSING, "PAGE_LOAD_FAILED", "TARGET_NOT_FOUND"),
            ReasonCode.COVERAGE_EXECUTION_ERROR),
        Arguments.of(
            "completed both sides, affected check NOT_RUN only",
            gap("payment-button", "open", TargetStatus.COMPLETED, TargetStatus.COMPLETED, null,
                null, new AffectedCheck(Side.BASE, CheckType.KEYBOARD_SCENARIO,
                    "tooltip-keyboard-open", AffectedCheck.NOT_RUN, null)),
            ReasonCode.COVERAGE_GAP));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("coverageCases")
  void coverageGapCodes(String name, CoverageEntry gap, String expectedCode) {
    ComparisonResult r =
        result(
            ComparisonStatus.COMPARABLE_INCOMPLETE,
            List.of(),
            List.of(comparable("payment-button", "default"), gap),
            List.of());
    assertDecision(
        evaluate(r),
        PolicyOutcome.INCONCLUSIVE,
        List.of(coverageReason(expectedCode, gap)),
        severityCounts(1, 0, 0, 0));
  }

  // ------------------------------------------------------------------ PT13 fail closed

  private static ComparisonResult raw(
      ComparisonStatus status,
      List<Problem> problems,
      List<CoverageEntry> coverage,
      List<ClassifiedFinding> findings,
      SortedMap<Classification, Integer> counts,
      boolean decisionInputsComplete) {
    return new ComparisonResult(
        ComparisonResult.COMPARATOR_VERSION, ComparisonResult.FINGERPRINT_VERSION, status,
        EXPECTED, problems, coverage, findings, counts, decisionInputsComplete);
  }

  static Stream<Arguments> inconsistentResults() {
    ClassifiedFinding critical = newAxe("button-name", 'd', Impact.CRITICAL);
    ClassifiedFinding unverified =
        axe(Classification.UNVERIFIED, "payment-button", "default", "button-name", "pay-button",
            fp('e'), null, Impact.CRITICAL, null);
    List<CoverageEntry> ok = List.of(comparable("payment-button", "default"));
    CoverageEntry missing =
        gap("payment-button", "open", TargetStatus.COMPLETED, TargetStatus.TARGET_MISSING, null,
            null);
    Problem problem = new Problem("SIDE_MISMATCH", "/comparison/side", Side.HEAD, null, null, null);
    SortedMap<Classification, Integer> missingKey = counts(List.of());
    missingKey.remove(Classification.UNVERIFIED);
    return Stream.of(
        Arguments.of(
            "count mismatch",
            raw(ComparisonStatus.COMPARABLE_COMPLETE, List.of(), ok, List.of(critical),
                counts(List.of()), true)),
        Arguments.of(
            "missing count key",
            raw(ComparisonStatus.COMPARABLE_COMPLETE, List.of(), ok, List.of(), missingKey, true)),
        Arguments.of(
            "decisionInputsComplete true with an UNVERIFIED finding",
            raw(ComparisonStatus.COMPARABLE_COMPLETE, List.of(), ok, List.of(unverified),
                counts(List.of(unverified)), true)),
        Arguments.of(
            "INCOMPATIBLE with findings",
            raw(ComparisonStatus.INCOMPATIBLE, List.of(problem), List.of(), List.of(critical),
                counts(List.of(critical)), false)),
        Arguments.of(
            "INCOMPATIBLE with no problems",
            raw(ComparisonStatus.INCOMPATIBLE, List.of(), List.of(), List.of(), counts(List.of()),
                false)),
        Arguments.of(
            "COMPARABLE_COMPLETE with problems",
            raw(ComparisonStatus.COMPARABLE_COMPLETE, List.of(problem), ok, List.of(),
                counts(List.of()), true)),
        Arguments.of(
            "COMPARABLE_COMPLETE with a non-comparable coverage entry",
            raw(ComparisonStatus.COMPARABLE_COMPLETE, List.of(), List.of(ok.get(0), missing),
                List.of(), counts(List.of()), true)),
        Arguments.of(
            "COMPARABLE_INCOMPLETE without a non-comparable coverage entry",
            raw(ComparisonStatus.COMPARABLE_INCOMPLETE, List.of(), ok, List.of(),
                counts(List.of()), false)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("inconsistentResults")
  void pt13InconsistentResultYieldsOnlyResultInconsistent(String name, ComparisonResult r) {
    assertDecision(
        evaluate(r),
        PolicyOutcome.INCONCLUSIVE,
        List.of(bareReason(ReasonCode.RESULT_INCONSISTENT)),
        severityCounts(1, 0, 0, 0));
  }

  static Stream<Arguments> unsupportedVersions() {
    return Stream.of(Arguments.of("0.1.0", "fp2"), Arguments.of("9.9.9", "fp1"));
  }

  @ParameterizedTest(name = "comparator {0}, fingerprint {1}")
  @MethodSource("unsupportedVersions")
  void pt13UnsupportedVersionYieldsOnlyUnsupportedVersion(
      String comparatorVersion, String fingerprintVersion) {
    // A NEW critical finding that would otherwise block must not appear.
    List<ClassifiedFinding> findings = List.of(newAxe("button-name", 'f', Impact.CRITICAL));
    ComparisonResult r =
        new ComparisonResult(
            comparatorVersion, fingerprintVersion, ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED,
            List.of(), List.of(comparable("payment-button", "default")), findings,
            counts(findings), true);
    PolicyDecision d = evaluate(r);
    assertDecision(
        d,
        PolicyOutcome.INCONCLUSIVE,
        List.of(bareReason(ReasonCode.RESULT_UNSUPPORTED_VERSION)),
        severityCounts(1, 0, 0, 0));
    assertEquals(comparatorVersion, d.comparatorVersion());
    assertEquals(fingerprintVersion, d.fingerprintVersion());
  }

  // ------------------------------------------------------------------ problem values never copied

  @Nested
  class ProblemValues {
    private static final String MARKER = "MARKER-7f3a9c";

    private Problem problem(String code, String field, Side side) {
      return new Problem(code, field, side, MARKER + "-base", MARKER + "-head", MARKER + "-exp");
    }

    private void assertNoMarker(PolicyDecision d) {
      for (PolicyReason reason : d.reasons()) {
        assertFalse(reason.toString().contains(MARKER), reason.toString());
      }
      assertFalse(d.toString().contains(MARKER));
    }

    @Test
    void invalidInputReasonsCarryCodeFieldSideOnly() {
      ComparisonResult r =
          ComparisonResult.invalidInput(
              EXPECTED,
              List.of(
                  problem("SCHEMA_INVALID", "/findings/0/impact", Side.HEAD),
                  problem("PROVENANCE_RELAXED_PRECONDITIONS", "/provenance", Side.BASE)));
      PolicyDecision d = evaluate(r);
      assertDecision(
          d,
          PolicyOutcome.INCONCLUSIVE,
          List.of(
              problemReason(ReasonCode.COMPARISON_INVALID_INPUT,
                  "PROVENANCE_RELAXED_PRECONDITIONS", "/provenance", Side.BASE),
              problemReason(ReasonCode.COMPARISON_INVALID_INPUT, "SCHEMA_INVALID",
                  "/findings/0/impact", Side.HEAD)),
          severityCounts(2, 0, 0, 0));
      assertNoMarker(d);
    }

    @Test
    void incompatibleReasonsCarryCodeFieldSideOnly() {
      ComparisonResult r =
          result(
              ComparisonStatus.INCOMPATIBLE,
              List.of(
                  problem("SIDE_MISMATCH", "/comparison/side", Side.HEAD),
                  problem("BASE_SHA_MISMATCH", "/comparison/baseSha", null)),
              List.of(),
              List.of());
      PolicyDecision d = evaluate(r);
      assertDecision(
          d,
          PolicyOutcome.INCONCLUSIVE,
          List.of(
              problemReason(ReasonCode.COMPARISON_INCOMPATIBLE, "BASE_SHA_MISMATCH",
                  "/comparison/baseSha", null),
              problemReason(ReasonCode.COMPARISON_INCOMPATIBLE, "SIDE_MISMATCH",
                  "/comparison/side", Side.HEAD)),
          severityCounts(2, 0, 0, 0));
      assertNoMarker(d);
    }
  }
}
