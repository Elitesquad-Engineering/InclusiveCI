package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Task 8.2: {@link Classifier} branch coverage (Req 8.4, 10 to 13). The classifier reads only the
 * coverage entries and each side's findings, so these unit tests use the T1 example results as
 * templates, replace their findings with synthetic ones, and supply coverage entries directly. The
 * IDs are synthetic on purpose: the classifier must not depend on harness IDs. Engine-level scenario
 * tests with validated contract-derived sides are T1 to T11 (tasks 8.4 to 8.6).
 */
class ClassifierTest {

  private static final String COMP = "comp-a";
  private static final String OK = "state-ok";
  private static final String GAP = "state-gap";
  private static final String RULE = "rule-x";
  private static final String TARGET = "target-1";

  private static final List<CoverageEntry> COVERAGE =
      List.of(
          new CoverageEntry(
              COMP, GAP, false, TargetStatus.COMPLETED, TargetStatus.TARGET_MISSING, null,
              "TARGET_MISSING", List.of()),
          new CoverageEntry(
              COMP, OK, true, TargetStatus.COMPLETED, TargetStatus.COMPLETED, null, null, List.of()));

  // ---- fixtures ----

  private static Finding axe(String state, String rule, int occ, Impact impact, String selector, String... refs) {
    return new Finding(
        FindingType.AXE_RULE, COMP, state, rule, null, TargetMapping.DECLARED, TARGET, occ, impact,
        "message " + occ, null, selector, null, null, List.of(refs));
  }

  private static Finding axe(String state, int occ, Impact impact) {
    return axe(state, RULE, occ, impact, null, "ev/" + state + "/" + occ + ".json");
  }

  private static Finding unmapped(String state, int occ, String selector) {
    return new Finding(
        FindingType.AXE_RULE, COMP, state, RULE, null, TargetMapping.UNMAPPED, null, occ,
        Impact.SERIOUS, "unmapped", null, selector, null, null, List.of("ev/unmapped.json"));
  }

  private static Finding keyboard(String state, int occ) {
    return new Finding(
        FindingType.KEYBOARD_SCENARIO, COMP, state, null, "scenario-1", TargetMapping.DECLARED,
        TARGET, occ, Impact.CRITICAL, "kb", null, null, "expected", "observed", List.of("ev/kb.json"));
  }

  private static ScanResult withFindings(ScanResult r, List<Finding> findings) {
    return new ScanResult(
        r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(), r.side(),
        r.commitSha(), r.comparison(), r.scanner(), r.manifest(), r.configurationHash(),
        r.toolchain(), r.environment(), r.startedAt(), r.completedAt(), r.runStatus(), r.targets(),
        findings);
  }

  private static ValidatedSideEvidence side(ScanResult template, List<Finding> findings) {
    ScanResult r = withFindings(template, findings);
    return new ValidatedSideEvidence(r, ProvenanceFixtures.canonicalFor(r));
  }

  private static List<ClassifiedFinding> classify(List<Finding> base, List<Finding> head) {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    return Classifier.classify(COVERAGE, side(pair.base(), base), side(pair.head(), head));
  }

  private static ClassifiedFinding only(List<ClassifiedFinding> out) {
    assertEquals(1, out.size(), out::toString);
    return out.get(0);
  }

  // ---- declared groups in a comparable state ----

  @Test
  void headOnlyIsNewWithHeadImpact() {
    Finding h = axe(OK, RULE, 1, Impact.SERIOUS, null, "ev/b.json", "ev/a.json", "ev/b.json");
    ClassifiedFinding c = only(classify(List.of(), List.of(h)));
    assertEquals(Classification.NEW, c.classification());
    assertEquals(Fingerprinter.fp1(h), c.fingerprint());
    assertEquals(FindingType.AXE_RULE, c.findingType());
    assertEquals(COMP, c.componentId());
    assertEquals(OK, c.stateId());
    assertEquals(RULE, c.ruleId());
    assertNull(c.scenarioId());
    assertEquals(TargetMapping.DECLARED, c.targetMapping());
    assertEquals(TARGET, c.stableTargetId());
    assertNull(c.side());
    assertNull(c.occurrence());
    assertNull(c.selector());
    assertEquals(0, c.baseCount());
    assertEquals(1, c.headCount());
    assertNull(c.baseImpact());
    assertEquals(Impact.SERIOUS, c.headImpact());
    assertNull(c.impactChange());
    assertEquals(List.of(), c.baseEvidenceRefs());
    assertEquals(List.of("ev/a.json", "ev/b.json"), c.headEvidenceRefs());
  }

  @Test
  void baseOnlyIsResolvedWithBaseImpact() {
    Finding b = axe(OK, 1, Impact.MINOR);
    ClassifiedFinding c = only(classify(List.of(b), List.of()));
    assertEquals(Classification.RESOLVED, c.classification());
    assertEquals(Fingerprinter.fp1(b), c.fingerprint());
    assertEquals(1, c.baseCount());
    assertEquals(0, c.headCount());
    assertEquals(Impact.MINOR, c.baseImpact());
    assertNull(c.headImpact());
    assertNull(c.impactChange());
    assertEquals(b.evidenceRefs(), c.baseEvidenceRefs());
    assertEquals(List.of(), c.headEvidenceRefs());
  }

  @Test
  void bothSidesIsExistingWithEachImpactChange() {
    Object[][] cases = {
      {Impact.SERIOUS, Impact.CRITICAL, ImpactChange.WORSENED},
      {Impact.CRITICAL, Impact.SERIOUS, ImpactChange.IMPROVED},
      {Impact.MODERATE, Impact.MODERATE, ImpactChange.UNCHANGED},
      {Impact.UNKNOWN, Impact.SERIOUS, ImpactChange.UNKNOWN},
      {Impact.SERIOUS, Impact.UNKNOWN, ImpactChange.UNKNOWN},
    };
    for (Object[] k : cases) {
      Impact bi = (Impact) k[0];
      Impact hi = (Impact) k[1];
      ClassifiedFinding c = only(classify(List.of(axe(OK, 1, bi)), List.of(axe(OK, 1, hi))));
      assertEquals(Classification.EXISTING, c.classification(), bi + "->" + hi);
      assertEquals(1, c.baseCount());
      assertEquals(1, c.headCount());
      assertEquals(bi, c.baseImpact());
      assertEquals(hi, c.headImpact());
      assertEquals(k[2], c.impactChange(), bi + "->" + hi);
    }
  }

  @Test
  void existingMatchIgnoresOccurrenceSelectorMessageAndImpact() {
    Finding b = axe(OK, RULE, 1, Impact.MINOR, "#old", "ev/base.json");
    Finding h = axe(OK, RULE, 7, Impact.CRITICAL, "#new", "ev/head.json");
    ClassifiedFinding c = only(classify(List.of(b), List.of(h)));
    assertEquals(Classification.EXISTING, c.classification());
    assertEquals(List.of("ev/base.json"), c.baseEvidenceRefs());
    assertEquals(List.of("ev/head.json"), c.headEvidenceRefs());
  }

  @Test
  void differentIdentityIsNotMatched() {
    List<ClassifiedFinding> out =
        classify(
            List.of(axe(OK, "rule-a", 1, Impact.MINOR, null)),
            List.of(axe(OK, "rule-b", 1, Impact.MINOR, null)));
    assertEquals(2, out.size());
    assertEquals(Classification.RESOLVED, out.get(0).classification());
    assertEquals("rule-a", out.get(0).ruleId());
    assertEquals(Classification.NEW, out.get(1).classification());
    assertEquals("rule-b", out.get(1).ruleId());
  }

  @Test
  void keyboardFindingsFollowTheSameRules() {
    Finding k = keyboard(OK, 1);
    ClassifiedFinding c = only(classify(List.of(), List.of(k)));
    assertEquals(Classification.NEW, c.classification());
    assertEquals(FindingType.KEYBOARD_SCENARIO, c.findingType());
    assertEquals("scenario-1", c.scenarioId());
    assertNull(c.ruleId());
    assertEquals(Fingerprinter.fp1(k), c.fingerprint());

    assertEquals(
        Classification.EXISTING, only(classify(List.of(keyboard(OK, 1)), List.of(k))).classification());
    assertEquals(
        Classification.RESOLVED, only(classify(List.of(keyboard(OK, 1)), List.of())).classification());
  }

  @Test
  void repeatedIdentityIsAmbiguousForTheWholeGroup() {
    int[][] counts = {{2, 2}, {1, 2}, {2, 1}, {2, 0}, {0, 2}};
    for (int[] bh : counts) {
      List<Finding> base = new ArrayList<>();
      List<Finding> head = new ArrayList<>();
      for (int i = 1; i <= bh[0]; i++) {
        base.add(axe(OK, i, Impact.SERIOUS));
      }
      for (int i = 1; i <= bh[1]; i++) {
        head.add(axe(OK, i, Impact.CRITICAL));
      }
      String label = "(" + bh[0] + "," + bh[1] + ")";
      ClassifiedFinding c = only(classify(base, head));
      assertEquals(Classification.AMBIGUOUS, c.classification(), label);
      assertEquals(bh[0], c.baseCount(), label);
      assertEquals(bh[1], c.headCount(), label);
      assertEquals(Fingerprinter.fp1(axe(OK, 1, Impact.MINOR)), c.fingerprint(), label);
      assertNull(c.baseImpact(), label);
      assertNull(c.headImpact(), label);
      assertNull(c.impactChange(), label);
      assertNull(c.occurrence(), label);
      assertEquals(bh[0], c.baseEvidenceRefs().size(), label);
      assertEquals(bh[1], c.headEvidenceRefs().size(), label);
    }
  }

  // ---- unmapped findings in a comparable state ----

  @Test
  void unmappedOnBothSidesIsNeverMatched() {
    // Same rule, occurrence, and selector on both sides: still two separate UNMAPPED entries.
    Finding b = unmapped(OK, 1, "#same");
    Finding h = unmapped(OK, 1, "#same");
    List<ClassifiedFinding> out = classify(List.of(b), List.of(h));
    assertEquals(2, out.size());
    for (ClassifiedFinding c : out) {
      assertEquals(Classification.UNMAPPED, c.classification());
      assertNull(c.fingerprint());
      assertNull(c.stableTargetId());
      assertEquals(TargetMapping.UNMAPPED, c.targetMapping());
      assertEquals(RULE, c.ruleId());
      assertEquals(1, c.occurrence());
      assertEquals("#same", c.selector());
      assertNull(c.baseImpact());
      assertNull(c.headImpact());
      assertNull(c.impactChange());
    }
    ClassifiedFinding base = out.get(0);
    ClassifiedFinding head = out.get(1);
    assertEquals(Side.BASE, base.side());
    assertEquals(1, base.baseCount());
    assertEquals(0, base.headCount());
    assertEquals(List.of("ev/unmapped.json"), base.baseEvidenceRefs());
    assertEquals(List.of(), base.headEvidenceRefs());
    assertEquals(Side.HEAD, head.side());
    assertEquals(0, head.baseCount());
    assertEquals(1, head.headCount());
    assertEquals(List.of(), head.baseEvidenceRefs());
    assertEquals(List.of("ev/unmapped.json"), head.headEvidenceRefs());
  }

  @Test
  void unmappedOnOneSideIsUnmappedNotNewOrResolved() {
    assertEquals(
        Classification.UNMAPPED, only(classify(List.of(), List.of(unmapped(OK, 1, "#h")))).classification());
    assertEquals(
        Classification.UNMAPPED, only(classify(List.of(unmapped(OK, 1, "#b")), List.of())).classification());
  }

  // ---- gap state ----

  @Test
  void declaredFindingsInAGapStateAreUnverifiedGroups() {
    List<ClassifiedFinding> out =
        classify(
            List.of(axe(GAP, RULE, 1, Impact.SERIOUS, null), keyboard(GAP, 1)),
            List.of(axe(GAP, RULE, 1, Impact.SERIOUS, null)));
    assertEquals(2, out.size());
    ClassifiedFinding axeGroup = out.get(0);
    assertEquals(Classification.UNVERIFIED, axeGroup.classification());
    assertEquals(FindingType.AXE_RULE, axeGroup.findingType());
    assertEquals(1, axeGroup.baseCount());
    assertEquals(1, axeGroup.headCount());
    assertTrue(axeGroup.fingerprint().startsWith("fp1:"));
    assertNull(axeGroup.baseImpact());
    assertNull(axeGroup.headImpact());
    assertNull(axeGroup.impactChange());
    ClassifiedFinding kbGroup = out.get(1);
    assertEquals(Classification.UNVERIFIED, kbGroup.classification());
    assertEquals(FindingType.KEYBOARD_SCENARIO, kbGroup.findingType());
    assertEquals(1, kbGroup.baseCount());
    assertEquals(0, kbGroup.headCount());
  }

  @Test
  void unmappedFindingsInAGapStateAreUnverifiedPerFinding() {
    List<ClassifiedFinding> out =
        classify(List.of(unmapped(GAP, 1, "#b")), List.of(unmapped(GAP, 2, "#h")));
    assertEquals(2, out.size());
    assertEquals(Classification.UNVERIFIED, out.get(0).classification());
    assertEquals(Side.BASE, out.get(0).side());
    assertEquals(1, out.get(0).occurrence());
    assertEquals("#b", out.get(0).selector());
    assertNull(out.get(0).fingerprint());
    assertEquals(Classification.UNVERIFIED, out.get(1).classification());
    assertEquals(Side.HEAD, out.get(1).side());
    assertEquals(2, out.get(1).occurrence());
    assertEquals("#h", out.get(1).selector());
  }

  @Test
  void gapStateNeverYieldsMatchedClassesWhileComparableStateDoes() {
    List<ClassifiedFinding> out =
        classify(
            List.of(axe(GAP, 1, Impact.SERIOUS), axe(OK, 1, Impact.SERIOUS)),
            List.of());
    assertEquals(2, out.size());
    for (ClassifiedFinding c : out) {
      Classification expected = c.stateId().equals(GAP) ? Classification.UNVERIFIED : Classification.RESOLVED;
      assertEquals(expected, c.classification(), c.stateId());
    }
  }

  // ---- determinism and preconditions ----

  @Test
  void outputIsSortedAndIndependentOfInputOrder() {
    List<Finding> base =
        new ArrayList<>(
            List.of(
                axe(OK, "rule-b", 1, Impact.SERIOUS, null, "ev/z.json", "ev/a.json"),
                axe(OK, "rule-a", 1, Impact.MINOR, null),
                unmapped(OK, 2, "#u2"),
                unmapped(OK, 1, "#u1"),
                keyboard(OK, 1),
                axe(GAP, "rule-c", 1, Impact.SERIOUS, null),
                axe(OK, "rule-d", 1, Impact.SERIOUS, null),
                axe(OK, "rule-d", 2, Impact.SERIOUS, null)));
    List<Finding> head =
        new ArrayList<>(
            List.of(
                axe(OK, "rule-b", 3, Impact.CRITICAL, null, "ev/m.json"),
                axe(OK, "rule-e", 1, Impact.MODERATE, null),
                unmapped(OK, 1, "#u1"),
                unmapped(GAP, 1, "#g")));
    List<ClassifiedFinding> expected = classify(base, head);

    List<ClassifiedFinding> sorted = new ArrayList<>(expected);
    sorted.sort(Classifier.ORDER);
    assertEquals(sorted, expected);

    Random random = new Random(7);
    for (int i = 0; i < 20; i++) {
      List<Finding> b = shuffled(base, random);
      List<Finding> h = shuffled(head, random);
      assertEquals(expected, classify(b, h));
    }
  }

  private static List<Finding> shuffled(List<Finding> findings, Random random) {
    List<Finding> out = new ArrayList<>();
    for (Finding f : findings) {
      List<String> refs = new ArrayList<>(f.evidenceRefs());
      Collections.shuffle(refs, random);
      out.add(
          new Finding(
              f.findingType(), f.componentId(), f.stateId(), f.ruleId(), f.scenarioId(),
              f.targetMapping(), f.stableTargetId(), f.occurrence(), f.impact(), f.message(),
              f.helpUrl(), f.selector(), f.expected(), f.observed(), refs));
    }
    Collections.shuffle(out, random);
    return out;
  }

  @Test
  void findingOnAStateWithoutCoverageIsRejected() {
    Finding stray = axe("state-undeclared", 1, Impact.MINOR);
    assertThrows(IllegalArgumentException.class, () -> classify(List.of(), List.of(stray)));
  }
}
