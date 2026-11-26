package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Task 8.5: engine scenarios T4, T5, and the RESOLVED-with-gap guard (design Testing Strategy rows
 * T4, T5, T-INV; Req 8). Every side is derived from the contract examples, paired with canonical
 * provenance, and must pass {@link EvidenceValidator} before it reaches the engine. Findings are
 * only allowed on {@code COMPLETED} targets, so a gap always comes with the finding on the
 * opposite side.
 */
class ComparisonEngineGapScenariosTest {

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

  private static final String PB = "payment-button";
  private static final String DEFAULT = "default";
  private static final String PB_SCENARIO = "payment-button-keyboard-activation";

  /** One gap variant: target status and the status given to its checks. */
  private record Gap(TargetStatus target, CheckStatus checks) {}

  private static final List<Gap> GAPS =
      List.of(
          new Gap(TargetStatus.EXECUTION_ERROR, CheckStatus.ERROR),
          new Gap(TargetStatus.NOT_RUN, CheckStatus.NOT_RUN),
          new Gap(TargetStatus.TARGET_MISSING, CheckStatus.NOT_RUN));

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

  private static Map<Classification, Integer> counts(Map<Classification, Integer> nonZero) {
    Map<Classification, Integer> m = new EnumMap<>(Classification.class);
    for (Classification c : Classification.values()) {
      m.put(c, nonZero.getOrDefault(c, 0));
    }
    return m;
  }

  private static ClassifiedFinding legacyLabelExisting() {
    return new ClassifiedFinding(
        Classification.EXISTING, FP_LEGACY_LABEL, FindingType.AXE_RULE, "legacy-debt", DEFAULT,
        "label", null, TargetMapping.DECLARED, "legacy-input", null, null, null, 1, 1,
        Impact.CRITICAL, Impact.CRITICAL, ImpactChange.UNCHANGED, List.of(), List.of());
  }

  private static ClassifiedFinding buttonName(
      Classification c, int baseCount, int headCount, Impact headImpact, List<String> baseRefs,
      List<String> headRefs) {
    return new ClassifiedFinding(
        c, FP_BUTTON_NAME, FindingType.AXE_RULE, PB, DEFAULT, "button-name", null,
        TargetMapping.DECLARED, PB, null, null, null, baseCount, headCount, null, headImpact, null,
        baseRefs, headRefs);
  }

  /** Expected coverage entry for {@code payment-button/default} with a gap on {@code side}. */
  private static CoverageEntry paymentButtonGap(Side side, Gap gap) {
    String checkStatus = gap.checks().name();
    String checkCode = "CHECK_" + checkStatus;
    boolean base = side == Side.BASE;
    return new CoverageEntry(
        PB, DEFAULT, false,
        base ? gap.target() : TargetStatus.COMPLETED,
        base ? TargetStatus.COMPLETED : gap.target(),
        base ? gap.target().name() : null,
        base ? null : gap.target().name(),
        List.of(
            new AffectedCheck(side, CheckType.AXE, null, checkStatus, checkCode),
            new AffectedCheck(side, CheckType.KEYBOARD_SCENARIO, PB_SCENARIO, checkStatus, checkCode)));
  }

  private static CoverageEntry entry(ComparisonResult r, String componentId, String stateId) {
    return r.coverage().stream()
        .filter(e -> e.componentId().equals(componentId) && e.stateId().equals(stateId))
        .findFirst()
        .orElseThrow();
  }

  /**
   * Asserts the coverage shape (7 entries, only {@code gapStates} not comparable, comparable
   * entries without affected checks) and the RESOLVED-with-gap guard over the whole result: every
   * finding in a non-comparable state is {@code UNVERIFIED}, so no {@code NEW}, {@code EXISTING},
   * {@code RESOLVED}, {@code AMBIGUOUS}, or {@code UNMAPPED} entry references a gap state; status
   * is {@code COMPARABLE_INCOMPLETE} and decisionInputsComplete is false.
   */
  private static void assertIncompleteWithGuard(ComparisonResult r, List<String> gapStates) {
    assertEquals(ComparisonStatus.COMPARABLE_INCOMPLETE, r.status());
    assertFalse(r.decisionInputsComplete());
    assertEquals(List.of(), r.problems());
    assertEquals(T1.expected(), r.expected());
    assertEquals(7, r.coverage().size());
    Map<String, Boolean> comparable = new HashMap<>();
    for (CoverageEntry e : r.coverage()) {
      String key = e.componentId() + "/" + e.stateId();
      comparable.put(key, e.comparable());
      assertEquals(!gapStates.contains(key), e.comparable(), key);
      if (e.comparable()) {
        assertEquals(List.of(), e.affectedChecks(), key);
      } else {
        assertFalse(e.affectedChecks().isEmpty(), key);
      }
    }
    for (ClassifiedFinding f : r.findings()) {
      String key = f.componentId() + "/" + f.stateId();
      if (!comparable.get(key)) {
        assertEquals(Classification.UNVERIFIED, f.classification(), f::toString);
      } else {
        assertNotEquals(Classification.UNVERIFIED, f.classification(), f::toString);
      }
    }
    int sum = r.counts().values().stream().mapToInt(Integer::intValue).sum();
    assertEquals(r.findings().size(), sum);
  }

  private static void assertNoNewOrResolvedFor(ComparisonResult r, String componentId, String stateId) {
    assertTrue(
        r.findings().stream()
            .filter(f -> f.componentId().equals(componentId) && f.stateId().equals(stateId))
            .noneMatch(
                f -> f.classification() == Classification.NEW
                    || f.classification() == Classification.RESOLVED),
        r.findings()::toString);
  }

  // ---- T4 ----

  @Test
  void t4HeadTargetMissingMakesBaseFindingUnverifiedNotResolved() {
    ScanResult base =
        ExampleDerivations.withFinding(T1.base(), ExampleDerivations.buttonNameFinding());
    ScanResult head =
        ExampleDerivations.withTargetStatus(T1.head(), PB, DEFAULT, TargetStatus.TARGET_MISSING);
    ComparisonResult r = compare(base, head);

    assertIncompleteWithGuard(r, List.of("payment-button/default"));
    assertEquals(
        paymentButtonGap(Side.HEAD, new Gap(TargetStatus.TARGET_MISSING, CheckStatus.NOT_RUN)),
        entry(r, PB, DEFAULT));
    assertEquals(
        List.of(
            legacyLabelExisting(),
            buttonName(Classification.UNVERIFIED, 1, 0, null, List.of(BUTTON_AXE_REF), List.of())),
        r.findings());
    assertEquals(
        counts(Map.of(Classification.EXISTING, 1, Classification.UNVERIFIED, 1)), r.counts());
    assertNoNewOrResolvedFor(r, PB, DEFAULT);
    assertTrue(r.findings().stream().noneMatch(f -> f.classification() == Classification.RESOLVED));
  }

  // ---- T5 ----

  /**
   * Gap matrix on {@code payment-button/default}: EXECUTION_ERROR with ERROR checks, NOT_RUN, and
   * TARGET_MISSING, each on HEAD (BASE has {@code button-name}) and on BASE (HEAD has {@code
   * button-name}). The finding is UNVERIFIED in every case, never RESOLVED or NEW.
   */
  @TestFactory
  Stream<DynamicTest> t5GapMatrixMakesOppositeSideFindingUnverified() {
    List<DynamicTest> tests = new ArrayList<>();
    for (Side gapSide : Side.values()) {
      for (Gap gap : GAPS) {
        tests.add(
            DynamicTest.dynamicTest(
                gapSide + " " + gap.target() + " / checks " + gap.checks(),
                () -> assertGapCase(gapSide, gap)));
      }
    }
    return tests.stream();
  }

  private static void assertGapCase(Side gapSide, Gap gap) {
    ScanResult base;
    ScanResult head;
    ClassifiedFinding expectedButton;
    if (gapSide == Side.HEAD) {
      base = ExampleDerivations.withFinding(T1.base(), ExampleDerivations.buttonNameFinding());
      head = ExampleDerivations.withTargetStatus(T1.head(), PB, DEFAULT, gap.target(), gap.checks());
      expectedButton =
          buttonName(Classification.UNVERIFIED, 1, 0, null, List.of(BUTTON_AXE_REF), List.of());
    } else {
      // Without the gap this HEAD finding would be NEW (T1).
      base = ExampleDerivations.withTargetStatus(T1.base(), PB, DEFAULT, gap.target(), gap.checks());
      head = T1.head();
      expectedButton =
          buttonName(Classification.UNVERIFIED, 0, 1, null, List.of(), List.of(BUTTON_AXE_REF));
    }
    ComparisonResult r = compare(base, head);

    assertIncompleteWithGuard(r, List.of("payment-button/default"));
    assertEquals(paymentButtonGap(gapSide, gap), entry(r, PB, DEFAULT));
    assertEquals(List.of(legacyLabelExisting(), expectedButton), r.findings());
    assertEquals(
        counts(Map.of(Classification.EXISTING, 1, Classification.UNVERIFIED, 1)), r.counts());
    assertNoNewOrResolvedFor(r, PB, DEFAULT);
  }

  @Test
  void t5BaseGapMakesHeadKeyboardFindingUnverifiedNotNew() {
    ScanResult base =
        ExampleDerivations.withTargetStatus(
            T1.base(), "help-tooltip", "tooltip-open", TargetStatus.EXECUTION_ERROR,
            CheckStatus.ERROR);
    ScanResult head = ExampleDerivations.t11KeyboardHead();
    ComparisonResult r = compare(base, head);

    assertIncompleteWithGuard(r, List.of("help-tooltip/tooltip-open"));
    assertEquals(
        new CoverageEntry(
            "help-tooltip", "tooltip-open", false, TargetStatus.EXECUTION_ERROR,
            TargetStatus.COMPLETED, "EXECUTION_ERROR", null,
            List.of(
                new AffectedCheck(Side.BASE, CheckType.AXE, null, "ERROR", "CHECK_ERROR"),
                new AffectedCheck(
                    Side.BASE, CheckType.KEYBOARD_SCENARIO, "tooltip-keyboard-open", "ERROR",
                    "CHECK_ERROR"))),
        entry(r, "help-tooltip", "tooltip-open"));
    ClassifiedFinding tooltip =
        new ClassifiedFinding(
            Classification.UNVERIFIED, FP_TOOLTIP_KEYBOARD, FindingType.KEYBOARD_SCENARIO,
            "help-tooltip", "tooltip-open", null, "tooltip-keyboard-open", TargetMapping.DECLARED,
            "tooltip-trigger", null, null, null, 0, 1, null, null, null, List.of(),
            List.of(TOOLTIP_TRACE_REF));
    assertEquals(List.of(tooltip, legacyLabelExisting()), r.findings());
    assertEquals(
        counts(Map.of(Classification.EXISTING, 1, Classification.UNVERIFIED, 1)), r.counts());
    assertNoNewOrResolvedFor(r, "help-tooltip", "tooltip-open");
  }

  @Test
  void t5GapStateWithoutFindingsIsIncompleteWithoutUnverifiedEntries() {
    ScanResult head =
        ExampleDerivations.withTargetStatus(
            T1.head(), "confirmation-modal", "modal-open", TargetStatus.NOT_RUN);
    ComparisonResult r = compare(T1.base(), head);

    assertIncompleteWithGuard(r, List.of("confirmation-modal/modal-open"));
    assertEquals(
        new CoverageEntry(
            "confirmation-modal", "modal-open", false, TargetStatus.COMPLETED,
            TargetStatus.NOT_RUN, null, "NOT_RUN",
            List.of(
                new AffectedCheck(Side.HEAD, CheckType.AXE, null, "NOT_RUN", "CHECK_NOT_RUN"),
                new AffectedCheck(
                    Side.HEAD, CheckType.KEYBOARD_SCENARIO, "modal-focus-contained", "NOT_RUN",
                    "CHECK_NOT_RUN"))),
        entry(r, "confirmation-modal", "modal-open"));
    // Comparable states are still classified; the gap only blocks decisionInputsComplete.
    assertEquals(
        List.of(
            legacyLabelExisting(),
            buttonName(Classification.NEW, 0, 1, Impact.CRITICAL, List.of(),
                List.of(BUTTON_AXE_REF))),
        r.findings());
    assertEquals(counts(Map.of(Classification.NEW, 1, Classification.EXISTING, 1)), r.counts());
    assertTrue(r.findings().stream().noneMatch(f -> f.classification() == Classification.UNVERIFIED));
  }

  // ---- T-INV (INCOMPATIBLE part; INVALID_INPUT is Task 9) ----

  @Test
  void incompatibleResultHasNoFindingsAndIsNotDecisionComplete() {
    ScanResult base =
        ExampleDerivations.withFinding(T1.base(), ExampleDerivations.buttonNameFinding());
    ScanResult h =
        ExampleDerivations.withTargetStatus(T1.head(), PB, DEFAULT, TargetStatus.TARGET_MISSING);
    ScanResult head =
        new ScanResult(
            h.schemaVersion(), h.runId(), h.attempt(), h.repository(), h.pullRequestNumber(),
            h.side(), h.commitSha(), h.comparison(), h.scanner(), h.manifest(),
            h.configurationHash(), h.toolchain(),
            new Environment(
                h.environment().viewportWidth(), h.environment().viewportHeight(), "en-GB"),
            h.startedAt(), h.completedAt(), h.runStatus(), h.targets(), h.findings());
    ComparisonResult r = compare(base, head);

    assertEquals(ComparisonStatus.INCOMPATIBLE, r.status());
    assertFalse(r.decisionInputsComplete());
    assertTrue(
        r.problems().stream().anyMatch(p -> p.code().equals("ENVIRONMENT_MISMATCH")),
        r.problems()::toString);
    assertEquals(List.of(), r.coverage());
    assertEquals(List.of(), r.findings());
    assertEquals(counts(Map.of()), r.counts());
  }
}
