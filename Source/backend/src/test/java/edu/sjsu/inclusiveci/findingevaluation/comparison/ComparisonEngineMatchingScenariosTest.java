package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Task 8.6: engine scenarios T8 (UNMAPPED), T9 (AMBIGUOUS count model), T10 (impact change) from the
 * design Testing Strategy. BASE is {@code valid-clean-base}; HEAD starts as the same content
 * re-sided, so only the findings added per test differ. Every side must be schema-conformant and
 * pass {@link EvidenceValidator} before it reaches the full {@link ComparisonEngine}.
 */
class ComparisonEngineMatchingScenariosTest {

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();
  private static final ExampleDerivations.Pair T1 = ExampleDerivations.t1Pair();
  private static final ComparisonEngine ENGINE = new ComparisonEngine();

  /** sha256 of {@code ["fp1","AXE_RULE","payment-button","default","button-name","payment-button"]}. */
  private static final String FP_BUTTON_NAME =
      "fp1:220be5f653a45adeb455b834091c2baa9a3b5314b7e15b0614ded5a936c16e42";

  /** sha256 of {@code ["fp1","AXE_RULE","legacy-debt","default","label","legacy-input"]}. */
  private static final String FP_LEGACY_LABEL =
      "fp1:e5b4a7781dc935f5677d9fd22d613028390e66f916f57921ec9af0a036bdaee4";

  private static final String UNMAPPED_SELECTOR = "div.checkout > button:nth-of-type(3)";

  // ---- helpers ----

  private static ValidatedSideEvidence valid(ScanResult r) {
    assertEquals(List.of(), ExampleDerivations.schemaViolations(r), "schema-conformant");
    ValidationOutcome outcome =
        EvidenceValidator.validate(r, ProvenanceFixtures.canonicalFor(r), MANIFEST);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, outcome::toString).evidence();
  }

  private static ComparisonResult compare(ScanResult base, ScanResult head) {
    assertEquals(Side.BASE, base.side());
    assertEquals(Side.HEAD, head.side());
    return ENGINE.compare(new ComparisonRequest(T1.expected(), valid(base), valid(head), MANIFEST));
  }

  /** {@code valid-clean-base} (BASE, legacy label only) plus {@code added}. */
  private static ScanResult base(List<Finding> added) {
    return withAll(T1.base(), added);
  }

  /** {@code valid-clean-base} re-sided as HEAD plus {@code added}. */
  private static ScanResult head(List<Finding> added) {
    return withAll(ExampleDerivations.asSide(T1.base(), Side.HEAD), added);
  }

  private static ScanResult withAll(ScanResult r, List<Finding> added) {
    ScanResult out = r;
    for (Finding f : added) {
      out = ExampleDerivations.withFinding(out, f);
    }
    return out;
  }

  private static Finding declaredAxe(
      String ruleId, int occurrence, Impact impact, String selector, List<String> refs) {
    return new Finding(
        FindingType.AXE_RULE, "payment-button", "default", ruleId, null, TargetMapping.DECLARED,
        "payment-button", occurrence, impact, "Derived " + ruleId + " finding", null, selector,
        null, null, refs);
  }

  private static Finding unmappedAxe(int occurrence, String selector, List<String> refs) {
    return new Finding(
        FindingType.AXE_RULE, "payment-button", "default", "button-name", null,
        TargetMapping.UNMAPPED, null, occurrence, Impact.SERIOUS,
        "Buttons must have discernible text", null, selector, null, null, refs);
  }

  private static Finding withImpact(Finding f, Impact impact) {
    return new Finding(
        f.findingType(), f.componentId(), f.stateId(), f.ruleId(), f.scenarioId(),
        f.targetMapping(), f.stableTargetId(), f.occurrence(), impact, f.message(), f.helpUrl(),
        f.selector(), f.expected(), f.observed(), f.evidenceRefs());
  }

  private static String ref(Side side, String name) {
    return "artifacts/" + side.name().toLowerCase() + "/payment-button/default/" + name + ".json";
  }

  private static Map<Classification, Integer> counts(Object... pairs) {
    Map<Classification, Integer> m = new EnumMap<>(Classification.class);
    for (Classification c : Classification.values()) {
      m.put(c, 0);
    }
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((Classification) pairs[i], (Integer) pairs[i + 1]);
    }
    return m;
  }

  private static void assertCompatibleAllComparable(ComparisonResult r) {
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, r.status());
    assertEquals(List.of(), r.problems());
    assertEquals(T1.expected(), r.expected());
    assertEquals(7, r.coverage().size());
    assertTrue(r.coverage().stream().allMatch(CoverageEntry::comparable), r.coverage()::toString);
  }

  private static ClassifiedFinding legacyLabelExisting() {
    return new ClassifiedFinding(
        Classification.EXISTING, FP_LEGACY_LABEL, FindingType.AXE_RULE, "legacy-debt", "default",
        "label", null, TargetMapping.DECLARED, "legacy-input", null, null, null, 1, 1,
        Impact.CRITICAL, Impact.CRITICAL, ImpactChange.UNCHANGED, List.of(), List.of());
  }

  private static ClassifiedFinding unmappedEntry(Side side, int occurrence, List<String> refs) {
    boolean isBase = side == Side.BASE;
    return new ClassifiedFinding(
        Classification.UNMAPPED, null, FindingType.AXE_RULE, "payment-button", "default",
        "button-name", null, TargetMapping.UNMAPPED, null, side, occurrence, UNMAPPED_SELECTOR,
        isBase ? 1 : 0, isBase ? 0 : 1, null, null, null, isBase ? refs : List.of(),
        isBase ? List.of() : refs);
  }

  private static void assertNoMatchedClass(ComparisonResult r) {
    for (ClassifiedFinding f : r.findings()) {
      if (!"payment-button".equals(f.componentId())) {
        continue;
      }
      assertFalse(
          Set.of(Classification.NEW, Classification.EXISTING, Classification.RESOLVED)
              .contains(f.classification()),
          f::toString);
    }
  }

  // ---- T8: UNMAPPED is never matched ----

  @Test
  void t8UnmappedOnlyInHeadIsUnmappedNeverNew() {
    List<String> refs = List.of(ref(Side.HEAD, "axe"));
    ComparisonResult r =
        compare(base(List.of()), head(List.of(unmappedAxe(1, UNMAPPED_SELECTOR, refs))));
    assertCompatibleAllComparable(r);
    assertEquals(List.of(legacyLabelExisting(), unmappedEntry(Side.HEAD, 1, refs)), r.findings());
    assertEquals(counts(Classification.EXISTING, 1, Classification.UNMAPPED, 1), r.counts());
    assertNoMatchedClass(r);
    assertFalse(r.decisionInputsComplete());
  }

  @Test
  void t8UnmappedOnlyInBaseIsUnmappedNeverResolved() {
    List<String> refs = List.of(ref(Side.BASE, "axe"));
    ComparisonResult r =
        compare(base(List.of(unmappedAxe(1, UNMAPPED_SELECTOR, refs))), head(List.of()));
    assertCompatibleAllComparable(r);
    assertEquals(List.of(legacyLabelExisting(), unmappedEntry(Side.BASE, 1, refs)), r.findings());
    assertEquals(counts(Classification.EXISTING, 1, Classification.UNMAPPED, 1), r.counts());
    assertNoMatchedClass(r);
    assertFalse(r.decisionInputsComplete());
  }

  @Test
  void t8UnmappedOnBothSidesWithSameSelectorIsTwoUnmappedEntriesNeverExisting() {
    List<String> baseRefs = List.of(ref(Side.BASE, "axe"));
    List<String> headRefs = List.of(ref(Side.HEAD, "axe"));
    ComparisonResult r =
        compare(
            base(List.of(unmappedAxe(1, UNMAPPED_SELECTOR, baseRefs))),
            head(List.of(unmappedAxe(1, UNMAPPED_SELECTOR, headRefs))));
    assertCompatibleAllComparable(r);
    assertEquals(
        List.of(
            legacyLabelExisting(),
            unmappedEntry(Side.BASE, 1, baseRefs),
            unmappedEntry(Side.HEAD, 1, headRefs)),
        r.findings());
    assertEquals(counts(Classification.EXISTING, 1, Classification.UNMAPPED, 2), r.counts());
    assertNoMatchedClass(r);
    assertFalse(r.decisionInputsComplete());
  }

  // ---- T9: any side with more than one finding in a group is AMBIGUOUS ----

  /** Rule id and (b, h) per group; all on payment-button/default, stable target payment-button. */
  private static final List<Object[]> GROUPS =
      List.of(
          new Object[] {"button-name", 2, 2},
          new Object[] {"color-contrast", 1, 2},
          new Object[] {"image-alt", 2, 1},
          new Object[] {"link-name", 2, 0},
          new Object[] {"region", 0, 2});

  private static List<Finding> groupFindings(Side side, boolean swapHeadOccurrences) {
    List<Finding> out = new ArrayList<>();
    for (Object[] g : GROUPS) {
      String rule = (String) g[0];
      int n = (Integer) (side == Side.BASE ? g[1] : g[2]);
      for (int i = 1; i <= n; i++) {
        // Selector "sel-i" names the DOM node. In the swapped variant HEAD numbers the nodes in the
        // opposite order, so occurrence 1 on BASE and HEAD point at different nodes.
        int occurrence = (side == Side.HEAD && swapHeadOccurrences && n == 2) ? 3 - i : i;
        out.add(
            declaredAxe(
                rule, occurrence, Impact.SERIOUS, "[data-node=\"" + rule + "-" + i + "\"]",
                List.of(ref(side, rule + "-" + i))));
      }
    }
    return out;
  }

  private static ClassifiedFinding ambiguous(String rule, int b, int h) {
    List<String> baseRefs = new ArrayList<>();
    for (int i = 1; i <= b; i++) {
      baseRefs.add(ref(Side.BASE, rule + "-" + i));
    }
    List<String> headRefs = new ArrayList<>();
    for (int i = 1; i <= h; i++) {
      headRefs.add(ref(Side.HEAD, rule + "-" + i));
    }
    String fp = Fingerprinter.fp1(declaredAxe(rule, 1, Impact.SERIOUS, null, List.of()));
    return new ClassifiedFinding(
        Classification.AMBIGUOUS, fp, FindingType.AXE_RULE, "payment-button", "default", rule,
        null, TargetMapping.DECLARED, "payment-button", null, null, null, b, h, null, null, null,
        baseRefs, headRefs);
  }

  private static ComparisonResult t9Result(boolean swapHeadOccurrences) {
    return compare(
        base(groupFindings(Side.BASE, false)),
        head(groupFindings(Side.HEAD, swapHeadOccurrences)));
  }

  @Test
  void t9MultiFindingGroupsAreAmbiguousWithCountsAndControlStaysExisting() {
    ComparisonResult r = t9Result(false);
    assertCompatibleAllComparable(r);
    List<ClassifiedFinding> expected = new ArrayList<>();
    expected.add(legacyLabelExisting()); // control group (1,1)
    for (Object[] g : GROUPS) {
      expected.add(ambiguous((String) g[0], (Integer) g[1], (Integer) g[2]));
    }
    assertEquals(expected, r.findings());
    assertEquals(counts(Classification.EXISTING, 1, Classification.AMBIGUOUS, 5), r.counts());
    assertNoMatchedClass(r);
    assertFalse(r.decisionInputsComplete());

    Set<String> fps = new HashSet<>();
    r.findings().forEach(f -> fps.add(f.fingerprint()));
    assertEquals(6, fps.size(), "one fingerprint per group");
  }

  @Test
  void t9SwappedOccurrenceNumbersDoNotPairFindings() {
    ComparisonResult aligned = t9Result(false);
    ComparisonResult swapped = t9Result(true);
    // The HEAD inputs differ only in occurrence numbering, which must not influence matching.
    assertNotEquals(groupFindings(Side.HEAD, false), groupFindings(Side.HEAD, true));
    assertEquals(aligned, swapped);
    ClassifiedFinding buttonName =
        swapped.findings().stream()
            .filter(f -> "button-name".equals(f.ruleId()))
            .findFirst()
            .orElseThrow();
    assertEquals(Classification.AMBIGUOUS, buttonName.classification());
    assertEquals(2, buttonName.baseCount());
    assertEquals(2, buttonName.headCount());
    assertFalse(swapped.decisionInputsComplete());
  }

  // ---- T10: impact change of EXISTING findings ----

  static Stream<Arguments> impactCases() {
    return Stream.of(
        Arguments.of(Impact.SERIOUS, Impact.CRITICAL, ImpactChange.WORSENED),
        Arguments.of(Impact.CRITICAL, Impact.SERIOUS, ImpactChange.IMPROVED),
        Arguments.of(Impact.SERIOUS, Impact.SERIOUS, ImpactChange.UNCHANGED),
        Arguments.of(Impact.UNKNOWN, Impact.CRITICAL, ImpactChange.UNKNOWN),
        Arguments.of(Impact.SERIOUS, Impact.UNKNOWN, ImpactChange.UNKNOWN));
  }

  @ParameterizedTest(name = "{0} -> {1} is {2}")
  @MethodSource("impactCases")
  void t10ExistingImpactChange(Impact baseImpact, Impact headImpact, ImpactChange change) {
    Finding f = ExampleDerivations.buttonNameFinding();
    Finding b = withImpact(f, baseImpact);
    Finding h = withImpact(f, headImpact);
    assertEquals(FP_BUTTON_NAME, Fingerprinter.fp1(b));
    assertEquals(FP_BUTTON_NAME, Fingerprinter.fp1(h));

    ComparisonResult r = compare(base(List.of(b)), head(List.of(h)));
    assertCompatibleAllComparable(r);
    assertTrue(r.decisionInputsComplete());
    List<String> refs = f.evidenceRefs();
    ClassifiedFinding expected =
        new ClassifiedFinding(
            Classification.EXISTING, FP_BUTTON_NAME, FindingType.AXE_RULE, "payment-button",
            "default", "button-name", null, TargetMapping.DECLARED, "payment-button", null, null,
            null, 1, 1, baseImpact, headImpact, change, refs, refs);
    assertEquals(List.of(legacyLabelExisting(), expected), r.findings());
    assertEquals(counts(Classification.EXISTING, 2), r.counts());
  }
}
