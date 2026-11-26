package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Task 8.1: {@link CoverageAnalyzer} (Req 8.1 to 8.3). Sides are derived from the contract examples
 * with {@link ExampleDerivations} and must pass {@link EvidenceValidator}, except the defensive
 * cases, which build {@link ValidatedSideEvidence} directly to simulate a malformed {@code
 * COMPLETED} target the validator would reject.
 */
class CoverageAnalyzerTest {

  private static final String PAYMENT = "payment-button";
  private static final String DEFAULT = "default";
  private static final String PAYMENT_SCENARIO = "payment-button-keyboard-activation";

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();

  private static ValidatedSideEvidence validated(Side side, ScanResult r) {
    ValidationOutcome outcome =
        EvidenceValidator.validate(side, r, ProvenanceFixtures.canonicalFor(r), MANIFEST);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, outcome::toString).evidence();
  }

  private static List<CoverageEntry> analyze(ScanResult base, ScanResult head) {
    return CoverageAnalyzer.analyze(MANIFEST, validated(Side.BASE, base), validated(Side.HEAD, head));
  }

  private static CoverageEntry entry(List<CoverageEntry> entries, String componentId, String stateId) {
    return entries.stream()
        .filter(e -> e.componentId().equals(componentId) && e.stateId().equals(stateId))
        .findFirst()
        .orElseThrow();
  }

  private static int manifestStateCount() {
    return MANIFEST.components().stream().mapToInt(c -> c.states().size()).sum();
  }

  private static void assertOnlyGap(List<CoverageEntry> entries, String componentId, String stateId) {
    for (CoverageEntry e : entries) {
      boolean gap = e.componentId().equals(componentId) && e.stateId().equals(stateId);
      assertEquals(!gap, e.comparable(), e.componentId() + "/" + e.stateId());
      if (!gap) {
        assertTrue(e.affectedChecks().isEmpty());
        assertEquals(TargetStatus.COMPLETED, e.baseStatus());
        assertEquals(TargetStatus.COMPLETED, e.headStatus());
      }
    }
  }

  @Test
  void t1PairIsFullyComparableWithOneEntryPerManifestState() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    List<CoverageEntry> entries = analyze(pair.base(), pair.head());
    assertEquals(manifestStateCount(), entries.size());
    assertEquals(7, entries.size());
    for (CoverageEntry e : entries) {
      assertTrue(e.comparable(), e.componentId() + "/" + e.stateId());
      assertEquals(TargetStatus.COMPLETED, e.baseStatus());
      assertEquals(TargetStatus.COMPLETED, e.headStatus());
      assertEquals(null, e.baseErrorCode());
      assertEquals(null, e.headErrorCode());
      assertTrue(e.affectedChecks().isEmpty());
    }
  }

  @Test
  void entriesAreSortedByComponentIdThenStateId() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    List<CoverageEntry> entries = analyze(pair.base(), pair.head());
    List<CoverageEntry> sorted = new ArrayList<>(entries);
    sorted.sort(CoverageAnalyzer.ENTRY_ORDER);
    assertEquals(sorted, entries);
    assertEquals("confirmation-modal", entries.get(0).componentId());
    assertEquals(PAYMENT, entries.get(entries.size() - 1).componentId());
  }

  @Test
  void targetOrderDoesNotChangeTheResult() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult head =
        ExampleDerivations.withTargetStatus(pair.head(), PAYMENT, DEFAULT, TargetStatus.TARGET_MISSING);
    List<CoverageEntry> expected = analyze(pair.base(), head);
    UnaryOperator<ScanResult> shuffle =
        r -> {
          List<TargetExecution> targets = new ArrayList<>(r.targets());
          Collections.shuffle(targets, new Random(42));
          List<TargetExecution> shuffled =
              targets.stream()
                  .map(
                      t -> {
                        List<Check> checks = new ArrayList<>(t.checks());
                        Collections.reverse(checks);
                        return new TargetExecution(
                            t.componentId(), t.stateId(), t.status(), t.error(), t.startedAt(),
                            t.completedAt(), checks);
                      })
                  .toList();
          return new ScanResult(
              r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(),
              r.side(), r.commitSha(), r.comparison(), r.scanner(), r.manifest(),
              r.configurationHash(), r.toolchain(), r.environment(), r.startedAt(),
              r.completedAt(), r.runStatus(), shuffled, r.findings());
        };
    assertEquals(expected, analyze(shuffle.apply(pair.base()), shuffle.apply(head)));
  }

  @Test
  void headTargetMissingMakesOnlyThatStateAGap() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult head =
        ExampleDerivations.withTargetStatus(pair.head(), PAYMENT, DEFAULT, TargetStatus.TARGET_MISSING);
    List<CoverageEntry> entries = analyze(pair.base(), head);
    assertEquals(7, entries.size());
    assertOnlyGap(entries, PAYMENT, DEFAULT);
    CoverageEntry gap = entry(entries, PAYMENT, DEFAULT);
    assertEquals(TargetStatus.COMPLETED, gap.baseStatus());
    assertEquals(TargetStatus.TARGET_MISSING, gap.headStatus());
    assertEquals(null, gap.baseErrorCode());
    assertEquals("TARGET_MISSING", gap.headErrorCode());
    assertEquals(
        List.of(
            new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.NOT_RUN, "CHECK_NOT_RUN"),
            new AffectedCheck(
                Side.HEAD, CheckType.KEYBOARD_SCENARIO, PAYMENT_SCENARIO, AffectedCheck.NOT_RUN,
                "CHECK_NOT_RUN")),
        gap.affectedChecks());
  }

  @Test
  void baseExecutionErrorWithErrorChecks() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult base =
        ExampleDerivations.withTargetStatus(
            pair.base(), PAYMENT, DEFAULT, TargetStatus.EXECUTION_ERROR, CheckStatus.ERROR);
    List<CoverageEntry> entries = analyze(base, pair.head());
    assertOnlyGap(entries, PAYMENT, DEFAULT);
    CoverageEntry gap = entry(entries, PAYMENT, DEFAULT);
    assertEquals(TargetStatus.EXECUTION_ERROR, gap.baseStatus());
    assertEquals(TargetStatus.COMPLETED, gap.headStatus());
    assertEquals("EXECUTION_ERROR", gap.baseErrorCode());
    assertEquals(null, gap.headErrorCode());
    assertEquals(
        List.of(
            new AffectedCheck(Side.BASE, CheckType.AXE, null, AffectedCheck.ERROR, "CHECK_ERROR"),
            new AffectedCheck(
                Side.BASE, CheckType.KEYBOARD_SCENARIO, PAYMENT_SCENARIO, AffectedCheck.ERROR,
                "CHECK_ERROR")),
        gap.affectedChecks());
  }

  @Test
  void notRunTargetWithoutChecksReportsMissingChecks() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult head =
        ExampleDerivations.withTargetStatus(pair.head(), PAYMENT, DEFAULT, TargetStatus.NOT_RUN);
    // A NOT_RUN target may omit its checks; the validator only requires checks on COMPLETED targets.
    head = replaceTarget(head, PAYMENT, DEFAULT, t -> withChecks(t, List.of()));
    List<CoverageEntry> entries = analyze(pair.base(), head);
    assertOnlyGap(entries, PAYMENT, DEFAULT);
    CoverageEntry gap = entry(entries, PAYMENT, DEFAULT);
    assertEquals(TargetStatus.NOT_RUN, gap.headStatus());
    assertEquals("NOT_RUN", gap.headErrorCode());
    assertEquals(
        List.of(
            new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.MISSING, null),
            new AffectedCheck(
                Side.HEAD, CheckType.KEYBOARD_SCENARIO, PAYMENT_SCENARIO, AffectedCheck.MISSING,
                null)),
        gap.affectedChecks());
  }

  @Test
  void gapOnBothSidesListsAffectedChecksOfBothSidesInOrder() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult base =
        ExampleDerivations.withTargetStatus(pair.base(), PAYMENT, DEFAULT, TargetStatus.NOT_RUN);
    ScanResult head =
        ExampleDerivations.withTargetStatus(
            pair.head(), PAYMENT, DEFAULT, TargetStatus.EXECUTION_ERROR, CheckStatus.ERROR);
    List<CoverageEntry> entries = analyze(base, head);
    assertOnlyGap(entries, PAYMENT, DEFAULT);
    CoverageEntry gap = entry(entries, PAYMENT, DEFAULT);
    assertEquals(TargetStatus.NOT_RUN, gap.baseStatus());
    assertEquals(TargetStatus.EXECUTION_ERROR, gap.headStatus());
    assertEquals("NOT_RUN", gap.baseErrorCode());
    assertEquals("EXECUTION_ERROR", gap.headErrorCode());
    assertEquals(
        List.of(
            new AffectedCheck(Side.BASE, CheckType.AXE, null, AffectedCheck.NOT_RUN, "CHECK_NOT_RUN"),
            new AffectedCheck(
                Side.BASE, CheckType.KEYBOARD_SCENARIO, PAYMENT_SCENARIO, AffectedCheck.NOT_RUN,
                "CHECK_NOT_RUN"),
            new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.ERROR, "CHECK_ERROR"),
            new AffectedCheck(
                Side.HEAD, CheckType.KEYBOARD_SCENARIO, PAYMENT_SCENARIO, AffectedCheck.ERROR,
                "CHECK_ERROR")),
        gap.affectedChecks());
  }

  @Test
  void comparabilityIgnoresFindings() {
    // HEAD has button-name on payment-button/default, BASE has none; the state stays comparable.
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    CoverageEntry e = entry(analyze(pair.base(), pair.head()), PAYMENT, DEFAULT);
    assertFalse(pair.head().findings().isEmpty());
    assertTrue(e.comparable());
  }

  // Defensive cases: malformed COMPLETED targets that the validator would reject.

  @Test
  void completedTargetWithMissingRequiredCheckIsNotComparable() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult head =
        replaceTarget(
            pair.head(), PAYMENT, DEFAULT,
            t -> withChecks(t, t.checks().stream().filter(c -> c.checkType() != CheckType.AXE).toList()));
    CoverageEntry e = entry(analyzeUnvalidated(pair.base(), head), PAYMENT, DEFAULT);
    assertFalse(e.comparable());
    assertEquals(TargetStatus.COMPLETED, e.headStatus());
    assertEquals(
        List.of(new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.MISSING, null)),
        e.affectedChecks());
  }

  @Test
  void completedTargetWithNonTerminalCheckIsNotComparable() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult base =
        replaceTarget(
            pair.base(), PAYMENT, DEFAULT,
            t -> withChecks(
                t,
                t.checks().stream()
                    .map(c -> c.checkType() == CheckType.KEYBOARD_SCENARIO
                        ? new Check(c.checkType(), c.scenarioId(), CheckStatus.NOT_RUN,
                            new ExecutionError("X", "x"))
                        : c)
                    .toList()));
    CoverageEntry e = entry(analyzeUnvalidated(base, pair.head()), PAYMENT, DEFAULT);
    assertFalse(e.comparable());
    assertEquals(
        List.of(new AffectedCheck(
            Side.BASE, CheckType.KEYBOARD_SCENARIO, PAYMENT_SCENARIO, AffectedCheck.NOT_RUN, "X")),
        e.affectedChecks());
  }

  @Test
  void absentTargetRecordIsRejected() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    ScanResult head = withTargets(pair.head(), pair.head().targets().stream()
        .filter(t -> !(t.componentId().equals(PAYMENT) && t.stateId().equals(DEFAULT))).toList());
    assertThrows(IllegalArgumentException.class, () -> analyzeUnvalidated(pair.base(), head));
  }

  // Helpers

  private static List<CoverageEntry> analyzeUnvalidated(ScanResult base, ScanResult head) {
    return CoverageAnalyzer.analyze(
        MANIFEST,
        new ValidatedSideEvidence(base, ProvenanceFixtures.canonicalFor(base)),
        new ValidatedSideEvidence(head, ProvenanceFixtures.canonicalFor(head)));
  }

  private static TargetExecution withChecks(TargetExecution t, List<Check> checks) {
    return new TargetExecution(
        t.componentId(), t.stateId(), t.status(), t.error(), t.startedAt(), t.completedAt(), checks);
  }

  private static ScanResult replaceTarget(
      ScanResult r, String componentId, String stateId, UnaryOperator<TargetExecution> change) {
    return withTargets(r, r.targets().stream()
        .map(t -> t.componentId().equals(componentId) && t.stateId().equals(stateId)
            ? change.apply(t) : t)
        .toList());
  }

  private static ScanResult withTargets(ScanResult r, List<TargetExecution> targets) {
    return new ScanResult(
        r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(),
        r.side(), r.commitSha(), r.comparison(), r.scanner(), r.manifest(), r.configurationHash(),
        r.toolchain(), r.environment(), r.startedAt(), r.completedAt(), r.runStatus(), targets,
        r.findings());
  }
}
