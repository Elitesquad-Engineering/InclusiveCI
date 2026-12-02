package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Task 8.4: engine scenarios T1, T2, T3, T7, T11 (design Testing Strategy). Every side is derived
 * from the contract examples, paired with canonical provenance, and must pass {@link
 * EvidenceValidator} before it reaches the engine. Expected fingerprints are literal known
 * answers: sha256 of the canonical identity array, computed outside the code under test.
 */
class ComparisonEngineScenariosTest {

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();
  private static final ExampleDerivations.Pair T1 = ExampleDerivations.t1Pair();
  private static final ComparisonEngine ENGINE = new ComparisonEngine();

  /** sha256 of {@code ["fp1","AXE_RULE","payment-button","default","button-name","payment-button"]}. */
  private static final String FP_BUTTON_NAME =
      "fp1:220be5f653a45adeb455b834091c2baa9a3b5314b7e15b0614ded5a936c16e42";

  /** sha256 of {@code ["fp1","AXE_RULE","legacy-debt","default","label","legacy-input"]}. */
  private static final String FP_LEGACY_LABEL =
      "fp1:e5b4a7781dc935f5677d9fd22d613028390e66f916f57921ec9af0a036bdaee4";

  /**
   * sha256 of {@code
   * ["fp1","KEYBOARD_SCENARIO","help-tooltip","tooltip-open","tooltip-keyboard-open","tooltip-trigger"]}.
   */
  private static final String FP_TOOLTIP_KEYBOARD =
      "fp1:7435a0be3a2b336ad28ee93f7a60f25c1a4351adb9d5213046ef0585cc96c1bb";

  private static final String BUTTON_AXE_REF = "artifacts/head/payment-button/default/axe.json";
  private static final String TOOLTIP_TRACE_REF = "artifacts/head/help-tooltip/tooltip-open/trace.zip";

  // ---- helpers ----

  private static ValidatedSideEvidence valid(ScanResult r) {
    ValidationOutcome outcome =
        EvidenceValidator.validate(r, ProvenanceFixtures.canonicalFor(r), MANIFEST);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, outcome::toString).evidence();
  }

  private static ComparisonResult compare(ScanResult base, ScanResult head) {
    assertEquals(Side.BASE, base.side());
    assertEquals(Side.HEAD, head.side());
    return ENGINE.compare(new ComparisonRequest(T1.expected(), valid(base), valid(head), MANIFEST));
  }

  private static Map<Classification, Integer> counts(int newCount, int existing, int resolved) {
    Map<Classification, Integer> m = new EnumMap<>(Classification.class);
    for (Classification c : Classification.values()) {
      m.put(c, 0);
    }
    m.put(Classification.NEW, newCount);
    m.put(Classification.EXISTING, existing);
    m.put(Classification.RESOLVED, resolved);
    return m;
  }

  private static void assertCompleteAndAllComparable(ComparisonResult r) {
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, r.status());
    assertTrue(r.decisionInputsComplete());
    assertEquals(List.of(), r.problems());
    assertEquals(T1.expected(), r.expected());
    assertEquals("0.1.0", r.comparatorVersion());
    assertEquals("fp1", r.fingerprintVersion());
    assertEquals(7, r.coverage().size());
    assertTrue(r.coverage().stream().allMatch(CoverageEntry::comparable), r.coverage()::toString);
  }

  private static ClassifiedFinding legacyLabelExisting() {
    return new ClassifiedFinding(
        Classification.EXISTING, FP_LEGACY_LABEL, FindingType.AXE_RULE, "legacy-debt", "default",
        "label", null, TargetMapping.DECLARED, "legacy-input", null, null, null, 1, 1,
        Impact.CRITICAL, Impact.CRITICAL, ImpactChange.UNCHANGED, List.of(), List.of());
  }

  private static ClassifiedFinding buttonName(
      Classification c, int baseCount, int headCount, Impact baseImpact, Impact headImpact,
      ImpactChange change, List<String> baseRefs, List<String> headRefs) {
    return new ClassifiedFinding(
        c, FP_BUTTON_NAME, FindingType.AXE_RULE, "payment-button", "default", "button-name", null,
        TargetMapping.DECLARED, "payment-button", null, null, null, baseCount, headCount,
        baseImpact, headImpact, change, baseRefs, headRefs);
  }

  private static boolean isButtonName(Finding f) {
    return "button-name".equals(f.ruleId());
  }

  // ---- T1 ----

  @Test
  void t1CleanBaseVsButtonRegression() {
    ComparisonResult r = compare(T1.base(), T1.head());
    assertCompleteAndAllComparable(r);
    assertEquals(
        List.of(
            legacyLabelExisting(),
            buttonName(Classification.NEW, 0, 1, null, Impact.CRITICAL, null, List.of(),
                List.of(BUTTON_AXE_REF))),
        r.findings());
    assertEquals(counts(1, 1, 0), r.counts());
  }

  // ---- T2 ----

  @Test
  void t2SameFindingsOnBothSidesAreAllExisting() {
    ScanResult base = ExampleDerivations.asSide(T1.head(), Side.BASE);
    ComparisonResult r = compare(base, T1.head());
    assertCompleteAndAllComparable(r);
    assertEquals(
        List.of(
            legacyLabelExisting(),
            buttonName(Classification.EXISTING, 1, 1, Impact.CRITICAL, Impact.CRITICAL,
                ImpactChange.UNCHANGED, List.of(BUTTON_AXE_REF), List.of(BUTTON_AXE_REF))),
        r.findings());
    assertEquals(counts(0, 2, 0), r.counts());
  }

  // ---- T3 ----

  @Test
  void t3FindingOnlyInBaseIsResolved() {
    ScanResult base = ExampleDerivations.withFinding(T1.base(), ExampleDerivations.buttonNameFinding());
    ScanResult head =
        ExampleDerivations.withoutFindings(T1.head(), ComparisonEngineScenariosTest::isButtonName);
    ComparisonResult r = compare(base, head);
    assertCompleteAndAllComparable(r);
    assertEquals(
        List.of(
            legacyLabelExisting(),
            buttonName(Classification.RESOLVED, 1, 0, Impact.CRITICAL, null, null,
                List.of(BUTTON_AXE_REF), List.of())),
        r.findings());
    assertEquals(counts(0, 1, 1), r.counts());
  }

  // ---- T7 ----

  @Test
  void t7SelectorMessageAndHelpUrlChangesStayExisting() {
    Finding f = ExampleDerivations.buttonNameFinding();
    Finding changed =
        new Finding(
            f.findingType(), f.componentId(), f.stateId(), f.ruleId(), f.scenarioId(),
            f.targetMapping(), f.stableTargetId(), f.occurrence(), f.impact(),
            "Buttons must have discernible text (reworded)",
            "https://dequeuniversity.com/rules/axe/4.15/button-name",
            "div.payment-wrapper > [data-testid=\"payment-button\"]",
            f.expected(), f.observed(), f.evidenceRefs());
    assertNotEquals(f.selector(), changed.selector());
    assertNotEquals(f.message(), changed.message());
    assertNotEquals(f.helpUrl(), changed.helpUrl());
    assertEquals(Fingerprinter.fp1(f), Fingerprinter.fp1(changed));

    ScanResult base = ExampleDerivations.asSide(T1.head(), Side.BASE);
    ScanResult head =
        ExampleDerivations.withFinding(
            ExampleDerivations.withoutFindings(T1.head(), ComparisonEngineScenariosTest::isButtonName),
            changed);
    ComparisonResult r = compare(base, head);
    assertCompleteAndAllComparable(r);
    assertEquals(
        List.of(
            legacyLabelExisting(),
            buttonName(Classification.EXISTING, 1, 1, Impact.CRITICAL, Impact.CRITICAL,
                ImpactChange.UNCHANGED, List.of(BUTTON_AXE_REF), List.of(BUTTON_AXE_REF))),
        r.findings());
    assertEquals(counts(0, 2, 0), r.counts());
  }

  // ---- T11 ----

  @Test
  void t11KeyboardFindingOnHeadIsNew() {
    ScanResult head = ExampleDerivations.t11KeyboardHead();
    assertEquals(T1.base().runId(), head.runId());
    ComparisonResult r = compare(T1.base(), head);
    assertCompleteAndAllComparable(r);
    ClassifiedFinding tooltip =
        new ClassifiedFinding(
            Classification.NEW, FP_TOOLTIP_KEYBOARD, FindingType.KEYBOARD_SCENARIO, "help-tooltip",
            "tooltip-open", null, "tooltip-keyboard-open", TargetMapping.DECLARED,
            "tooltip-trigger", null, null, null, 0, 1, null, Impact.UNKNOWN, null, List.of(),
            List.of(TOOLTIP_TRACE_REF));
    assertEquals(List.of(tooltip, legacyLabelExisting()), r.findings());
    assertEquals(counts(1, 1, 0), r.counts());
  }
}
