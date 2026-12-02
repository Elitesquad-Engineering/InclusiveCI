package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Task 8.3: structural rules of {@link ComparisonEngine#compare}: status precedence, the {@code
 * INCOMPATIBLE} shape, the {@code decisionInputsComplete} truth table, counts consistency, and
 * input-order independence. Every side is derived from the T1 contract examples and passes {@link
 * EvidenceValidator} with canonical provenance. Classification scenarios T1 to T11 are tasks 8.4
 * to 8.6.
 */
class ComparisonEngineTest {

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();
  private static final ExampleDerivations.Pair T1 = ExampleDerivations.t1Pair();
  private static final ComparisonEngine ENGINE = new ComparisonEngine();

  private static ValidatedSideEvidence valid(ScanResult r) {
    ValidationOutcome outcome =
        EvidenceValidator.validate(r, ProvenanceFixtures.canonicalFor(r), MANIFEST);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, outcome::toString).evidence();
  }

  private static ComparisonResult compare(ExpectedComparison expected, ScanResult base, ScanResult head) {
    return ENGINE.compare(new ComparisonRequest(expected, valid(base), valid(head), MANIFEST));
  }

  private static ComparisonResult compare(ScanResult base, ScanResult head) {
    return compare(T1.expected(), base, head);
  }

  private static int manifestStates() {
    return MANIFEST.components().stream().mapToInt(c -> c.states().size()).sum();
  }

  /** Invariants every result must satisfy (design Property 11, structural part). */
  private static void assertResultInvariants(ComparisonResult r, ExpectedComparison expected) {
    assertEquals(ComparisonResult.COMPARATOR_VERSION, r.comparatorVersion());
    assertEquals("0.1.0", r.comparatorVersion());
    assertEquals("fp1", r.fingerprintVersion());
    assertEquals(expected, r.expected());
    assertEquals(EnumSet.allOf(Classification.class), r.counts().keySet());
    assertEquals(r.findings().size(), r.counts().values().stream().mapToInt(Integer::intValue).sum());
    for (Classification c : Classification.values()) {
      long n = r.findings().stream().filter(f -> f.classification() == c).count();
      assertEquals(n, (long) r.counts().get(c), c.name());
    }
    boolean expectedComplete =
        r.status() == ComparisonStatus.COMPARABLE_COMPLETE
            && r.counts().get(Classification.AMBIGUOUS) == 0
            && r.counts().get(Classification.UNMAPPED) == 0
            && r.counts().get(Classification.UNVERIFIED) == 0;
    assertEquals(expectedComplete, r.decisionInputsComplete());
    assertTrue(r.status() != ComparisonStatus.INVALID_INPUT, "engine never yields INVALID_INPUT");
    if (r.status() == ComparisonStatus.INCOMPATIBLE) {
      assertFalse(r.problems().isEmpty());
      assertTrue(r.coverage().isEmpty());
      assertTrue(r.findings().isEmpty());
    } else {
      assertTrue(r.problems().isEmpty());
      assertEquals(manifestStates(), r.coverage().size());
      boolean anyGap = r.coverage().stream().anyMatch(e -> !e.comparable());
      assertEquals(
          anyGap ? ComparisonStatus.COMPARABLE_INCOMPLETE : ComparisonStatus.COMPARABLE_COMPLETE,
          r.status());
    }
    assertSorted(r.problems(), EvidenceValidator.PROBLEM_ORDER::compare);
    assertSorted(r.coverage(), CoverageAnalyzer.ENTRY_ORDER::compare);
    assertSorted(r.findings(), Classifier.ORDER::compare);
  }

  private interface Cmp<T> {
    int compare(T a, T b);
  }

  private static <T> void assertSorted(List<T> list, Cmp<T> cmp) {
    for (int i = 1; i < list.size(); i++) {
      assertTrue(cmp.compare(list.get(i - 1), list.get(i)) <= 0, "unsorted at " + i + ": " + list);
    }
  }

  // ---- fixtures ----

  private static ExpectedComparison withRunId(ExpectedComparison e, String runId) {
    return new ExpectedComparison(
        e.repositoryId(), e.pullRequestNumber(), runId, e.attempt(), e.baseSelection(),
        e.baseSha(), e.headSha(), e.manifestSha256(), e.configurationHash(), e.scannerRevision());
  }

  /** Second {@code button-name} occurrence on HEAD: the group becomes AMBIGUOUS (b=0, h=2). */
  private static ScanResult headWithAmbiguous() {
    Finding f = ExampleDerivations.buttonNameFinding();
    Finding second =
        new Finding(
            f.findingType(), f.componentId(), f.stateId(), f.ruleId(), f.scenarioId(),
            f.targetMapping(), f.stableTargetId(), f.occurrence() + 1, f.impact(), f.message(),
            f.helpUrl(), f.selector(), f.expected(), f.observed(), f.evidenceRefs());
    return ExampleDerivations.withFinding(T1.head(), second);
  }

  /** UNMAPPED {@code label} node on HEAD {@code legacy-debt/default} (AXE already FAILED). */
  private static ScanResult headWithUnmapped() {
    Finding legacy =
        T1.head().findings().stream().filter(f -> "label".equals(f.ruleId())).findFirst().orElseThrow();
    Finding unmapped =
        new Finding(
            legacy.findingType(), legacy.componentId(), legacy.stateId(), legacy.ruleId(), null,
            TargetMapping.UNMAPPED, null, legacy.occurrence() + 1, legacy.impact(),
            legacy.message(), legacy.helpUrl(), "#unmapped-node", null, null, legacy.evidenceRefs());
    return ExampleDerivations.withFinding(T1.head(), unmapped);
  }

  // ---- status precedence and result shape ----

  @Test
  void compatiblePairWithoutGapsIsComparableComplete() {
    ComparisonResult r = compare(T1.base(), T1.head());
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, r.status());
    assertTrue(r.coverage().stream().allMatch(CoverageEntry::comparable));
    assertTrue(r.decisionInputsComplete());
    assertResultInvariants(r, T1.expected());
  }

  @Test
  void compatibilityProblemsGiveIncompatibleWithNothingClassified() {
    ExpectedComparison wrong = withRunId(T1.expected(), "11111111-2222-4333-8444-555555555555");
    ComparisonResult r = compare(wrong, T1.base(), T1.head());
    assertEquals(ComparisonStatus.INCOMPATIBLE, r.status());
    assertEquals(
        CompatibilityChecker.check(wrong, valid(T1.base()), valid(T1.head()), MANIFEST), r.problems());
    assertTrue(r.problems().stream().allMatch(p -> p.code().equals(CompatibilityChecker.RUN_ID_MISMATCH)));
    assertEquals(List.of(), r.coverage());
    assertEquals(List.of(), r.findings());
    assertTrue(r.counts().values().stream().allMatch(n -> n == 0));
    assertFalse(r.decisionInputsComplete());
    assertResultInvariants(r, wrong);
  }

  @Test
  void incompatibleTakesPrecedenceOverCoverageGaps() {
    ExpectedComparison wrong = withRunId(T1.expected(), "11111111-2222-4333-8444-555555555555");
    ScanResult gapHead =
        ExampleDerivations.withTargetStatus(
            T1.head(), "payment-button", "default", TargetStatus.TARGET_MISSING);
    ComparisonResult r = compare(wrong, T1.base(), gapHead);
    assertEquals(ComparisonStatus.INCOMPATIBLE, r.status());
    assertEquals(List.of(), r.coverage());
    assertEquals(List.of(), r.findings());
    assertFalse(r.decisionInputsComplete());
    assertResultInvariants(r, wrong);
  }

  @Test
  void anyCoverageGapGivesComparableIncomplete() {
    ScanResult gapHead =
        ExampleDerivations.withTargetStatus(
            T1.head(), "email-field", "default", TargetStatus.TARGET_MISSING);
    ComparisonResult r = compare(T1.base(), gapHead);
    assertEquals(ComparisonStatus.COMPARABLE_INCOMPLETE, r.status());
    assertEquals(1, r.coverage().stream().filter(e -> !e.comparable()).count());
    assertEquals(0, r.counts().get(Classification.UNVERIFIED));
    assertFalse(r.decisionInputsComplete());
    assertResultInvariants(r, T1.expected());
  }

  // ---- decisionInputsComplete truth table ----

  @Test
  void decisionInputsCompleteTruthTable() {
    ScanResult unverifiedHead =
        ExampleDerivations.withTargetStatus(
            T1.head(), "legacy-debt", "default", TargetStatus.EXECUTION_ERROR, CheckStatus.ERROR);
    record Case(String name, ScanResult base, ScanResult head, ComparisonStatus status,
        Classification review, boolean complete) {}
    List<Case> cases =
        List.of(
            new Case("complete, no review classes", T1.base(), T1.head(),
                ComparisonStatus.COMPARABLE_COMPLETE, null, true),
            new Case("complete, AMBIGUOUS", T1.base(), headWithAmbiguous(),
                ComparisonStatus.COMPARABLE_COMPLETE, Classification.AMBIGUOUS, false),
            new Case("complete, UNMAPPED", T1.base(), headWithUnmapped(),
                ComparisonStatus.COMPARABLE_COMPLETE, Classification.UNMAPPED, false),
            new Case("incomplete, UNVERIFIED", T1.base(), unverifiedHead,
                ComparisonStatus.COMPARABLE_INCOMPLETE, Classification.UNVERIFIED, false));
    for (Case c : cases) {
      ComparisonResult r = compare(c.base(), c.head());
      assertEquals(c.status(), r.status(), c.name());
      if (c.review() != null) {
        assertTrue(r.counts().get(c.review()) > 0, c.name());
      }
      assertEquals(c.complete(), r.decisionInputsComplete(), c.name());
      assertResultInvariants(r, T1.expected());
    }
  }

  // ---- determinism ----

  @Test
  void resultIsIndependentOfInputOrder() {
    ScanResult base =
        ExampleDerivations.withTargetStatus(
            T1.base(), "email-field", "default", TargetStatus.EXECUTION_ERROR, CheckStatus.ERROR);
    ScanResult head = headWithUnmapped();
    head = ExampleDerivations.withFinding(head, ExampleDerivations.keyboardFinding());
    ComparisonResult expected = compare(base, head);
    assertResultInvariants(expected, T1.expected());

    Random random = new Random(11);
    for (int i = 0; i < 20; i++) {
      assertEquals(expected, compare(shuffled(base, random), shuffled(head, random)), "round " + i);
    }
  }

  private static ScanResult shuffled(ScanResult r, Random random) {
    List<TargetExecution> targets = new ArrayList<>();
    for (TargetExecution t : r.targets()) {
      List<Check> checks = new ArrayList<>(t.checks());
      Collections.shuffle(checks, random);
      targets.add(
          new TargetExecution(
              t.componentId(), t.stateId(), t.status(), t.error(), t.startedAt(), t.completedAt(),
              checks));
    }
    Collections.shuffle(targets, random);
    List<Finding> findings = new ArrayList<>();
    for (Finding f : r.findings()) {
      List<String> refs = new ArrayList<>(f.evidenceRefs());
      Collections.shuffle(refs, random);
      findings.add(
          new Finding(
              f.findingType(), f.componentId(), f.stateId(), f.ruleId(), f.scenarioId(),
              f.targetMapping(), f.stableTargetId(), f.occurrence(), f.impact(), f.message(),
              f.helpUrl(), f.selector(), f.expected(), f.observed(), refs));
    }
    Collections.shuffle(findings, random);
    return new ScanResult(
        r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(), r.side(),
        r.commitSha(), r.comparison(), r.scanner(), r.manifest(), r.configurationHash(),
        r.toolchain(), r.environment(), r.startedAt(), r.completedAt(), r.runStatus(), targets,
        findings);
  }

  @Test
  void rejectsNullRequest() {
    assertThrows(NullPointerException.class, () -> ENGINE.compare(null));
  }
}
