package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.SortedMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Null rejection, optional components, and defensive copies of the domain records (Req 1.3, 1.4, 14.1). */
class DomainRecordsTest {

  private static final String SHA40 = "b".repeat(40);
  private static final String SHA64 = "d".repeat(64);

  // ---------------------------------------------------------------- fixtures

  static ExecutionError error() {
    return new ExecutionError("TARGET_NOT_FOUND", "target missing");
  }

  static Check axeCheck() {
    return new Check(CheckType.AXE, null, CheckStatus.PASSED, null);
  }

  static Check keyboardErrorCheck() {
    return new Check(CheckType.KEYBOARD_SCENARIO, "tooltip-keyboard-open", CheckStatus.ERROR, error());
  }

  static TargetExecution completedTarget() {
    return new TargetExecution(
        "payment-button",
        "default",
        TargetStatus.COMPLETED,
        null,
        "2026-01-01T00:00:00Z",
        "2026-01-01T00:00:01Z",
        List.of(axeCheck()));
  }

  static Finding declaredAxeFinding() {
    return new Finding(
        FindingType.AXE_RULE,
        "payment-button",
        "default",
        "button-name",
        null,
        TargetMapping.DECLARED,
        "payment-button",
        0,
        Impact.CRITICAL,
        "Buttons must have discernible text",
        "https://dequeuniversity.com/rules/axe/4.10/button-name",
        "#pay",
        null,
        null,
        List.of("artifacts/head/payment-button/default/axe.json"));
  }

  static Finding keyboardFinding() {
    return new Finding(
        FindingType.KEYBOARD_SCENARIO,
        "help-tooltip",
        "tooltip-open",
        null,
        "tooltip-keyboard-open",
        TargetMapping.DECLARED,
        "help-tooltip-trigger",
        0,
        Impact.SERIOUS,
        "Tooltip does not open with keyboard",
        null,
        null,
        "tooltip visible",
        "tooltip hidden",
        List.of());
  }

  static ScanResult scanResult() {
    return new ScanResult(
        "2.0.0",
        ExpectedComparisonTest.RUN_ID,
        1,
        new Repository(1L, "org/repo"),
        42,
        Side.HEAD,
        SHA40,
        new ComparisonRef(BaseSelection.MERGE_BASE, SHA40, SHA40),
        new ScannerRef("inclusiveci-scanner", "0.1.0", SHA40),
        new ManifestRef("demo", "1.0.0", SHA64),
        SHA64,
        new Toolchain("22.0.0", "1.50.0", "4.10.0", new Browser("chromium", "130"), SHA64, false),
        new Environment(1280, 720, "en-US"),
        "2026-01-01T00:00:00Z",
        "2026-01-01T00:00:05Z",
        RunStatus.COMPLETE,
        List.of(completedTarget()),
        List.of(declaredAxeFinding()));
  }

  static Provenance provenance() {
    return new Provenance(
        "1.1.0",
        "canonical",
        List.of(),
        new ProvenanceScanner("inclusiveci-scanner", "0.1.0", SHA40, true, List.of()),
        SHA64,
        new BuildProvenance("scanner-build", SHA40, "Source/examples/component-harness", SHA64, SHA64),
        SHA64,
        List.of(new WithheldDiagnosis(List.of("a.json"))),
        List.of("a.json", "b.json"),
        List.of(new EvidenceDigest("a.json", SHA64), new EvidenceDigest("b.json", SHA64)));
  }

  static ManifestState manifestState() {
    return new ManifestState(
        "tooltip-open",
        true,
        List.of(new KeyboardScenarioDecl("tooltip-keyboard-open", "help-tooltip-trigger")));
  }

  static TrustedManifest manifest() {
    return new TrustedManifest(
        "demo",
        "1.0.0",
        SHA64,
        new ManifestEnvironment("chromium", 1280, 720, "en-US"),
        List.of(new ManifestComponent("help-tooltip", List.of("help-tooltip-trigger"), List.of(manifestState()))));
  }

  static AffectedCheck affectedCheck() {
    return new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.MISSING, null);
  }

  static CoverageEntry gapEntry() {
    return new CoverageEntry(
        "payment-button",
        "default",
        false,
        TargetStatus.COMPLETED,
        TargetStatus.TARGET_MISSING,
        null,
        "TARGET_NOT_FOUND",
        List.of(affectedCheck()));
  }

  static ClassifiedFinding existingFinding() {
    return new ClassifiedFinding(
        Classification.EXISTING,
        "fp1:" + SHA64,
        FindingType.AXE_RULE,
        "payment-button",
        "default",
        "button-name",
        null,
        TargetMapping.DECLARED,
        "payment-button",
        null,
        null,
        null,
        1,
        1,
        Impact.SERIOUS,
        Impact.CRITICAL,
        ImpactChange.WORSENED,
        List.of("base.json"),
        List.of("head.json"));
  }

  static ClassifiedFinding unmappedFinding() {
    return new ClassifiedFinding(
        Classification.UNMAPPED,
        null,
        FindingType.AXE_RULE,
        "payment-button",
        "default",
        "color-contrast",
        null,
        TargetMapping.UNMAPPED,
        null,
        Side.HEAD,
        3,
        "div > span",
        0,
        1,
        null,
        null,
        null,
        List.of(),
        List.of("head.json"));
  }

  static ComparisonResult comparisonResult() {
    EnumMap<Classification, Integer> counts = new EnumMap<>(Classification.class);
    for (Classification c : Classification.values()) {
      counts.put(c, 0);
    }
    counts.put(Classification.EXISTING, 1);
    return new ComparisonResult(
        ComparisonResult.COMPARATOR_VERSION,
        ComparisonResult.FINGERPRINT_VERSION,
        ComparisonStatus.COMPARABLE_INCOMPLETE,
        ExpectedComparisonTest.valid(),
        List.of(new Problem("SCANNER_MISMATCH", "/scanner/revision", Side.HEAD, "a", "b", "c")),
        List.of(gapEntry()),
        List.of(existingFinding()),
        new java.util.TreeMap<>(counts),
        false);
  }

  // ---------------------------------------------------------------- null rejection

  static Stream<Arguments> requiredComponents() {
    return Stream.of(
        required(scanResult(), "schemaVersion", "runId", "repository", "side", "commitSha",
            "comparison", "scanner", "manifest", "configurationHash", "toolchain", "environment",
            "startedAt", "completedAt", "runStatus", "targets", "findings"),
        required(completedTarget(), "componentId", "stateId", "status", "checks"),
        required(axeCheck(), "checkType", "status"),
        required(declaredAxeFinding(), "findingType", "componentId", "stateId", "targetMapping",
            "impact", "message", "evidenceRefs"),
        required(provenance(), "provenanceVersion", "mode", "relaxedCanonicalPreconditions",
            "scanner", "build", "configurationHash", "withheldDiagnoses", "evidenceFiles",
            "evidenceDigests"),
        required(new EvidenceDigest("a.json", SHA64), "path", "sha256"),
        required(manifest(), "manifestId", "manifestVersion", "sha256", "environment", "components"),
        required(manifestState(), "stateId", "keyboardScenarios"),
        required(comparisonResult(), "comparatorVersion", "fingerprintVersion", "status",
            "expected", "problems", "coverage", "findings", "counts"),
        required(existingFinding(), "classification", "findingType", "componentId", "stateId",
            "targetMapping", "baseEvidenceRefs", "headEvidenceRefs"),
        required(gapEntry(), "componentId", "stateId", "baseStatus", "headStatus", "affectedChecks"),
        required(affectedCheck(), "side", "checkType", "status"))
        .flatMap(Function.identity());
  }

  private static Stream<Arguments> required(Record record, String... names) {
    return Arrays.stream(names)
        .map(n -> Arguments.of(record.getClass().getSimpleName() + "." + n, record, n));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requiredComponents")
  void nullRequiredComponentIsRejected(String label, Record record, String component) {
    NullPointerException e =
        assertThrows(NullPointerException.class, () -> RecordReflection.with(record, component, null));
    assertEquals(component, e.getMessage());
  }

  /** Every non-primitive component not listed as required must accept null (it is optional). */
  @ParameterizedTest(name = "{0}")
  @MethodSource("optionalComponents")
  void optionalComponentIsPreservedWhenPresentAndNullWhenAbsent(
      String label, Record record, String component) {
    Object present = RecordReflection.get(record, component);
    assertTrue(present != null, label + " fixture should populate the optional component");
    assertEquals(present, RecordReflection.get(RecordReflection.with(record, component, present), component));
    Record absent = RecordReflection.with(record, component, null);
    assertNull(RecordReflection.get(absent, component));
  }

  static Stream<Arguments> optionalComponents() {
    return Stream.of(
        optional(completedTarget(), "startedAt", "completedAt"),
        optional(
            new TargetExecution("c", "s", TargetStatus.EXECUTION_ERROR, error(), "t0", "t1", List.of()),
            "error"),
        optional(keyboardErrorCheck(), "scenarioId", "error"),
        optional(declaredAxeFinding(), "ruleId", "stableTargetId", "helpUrl", "selector"),
        optional(keyboardFinding(), "scenarioId", "expected", "observed"),
        optional(provenance(), "dependenciesLockfileSha256"),
        optional(existingFinding(), "fingerprint", "ruleId", "stableTargetId", "baseImpact",
            "headImpact", "impactChange"),
        optional(unmappedFinding(), "side", "occurrence", "selector"),
        optional(RecordReflection.with(existingFinding(), "scenarioId", "sc"), "scenarioId"),
        optional(gapEntry(), "headErrorCode"),
        optional(RecordReflection.with(gapEntry(), "baseErrorCode", "E"), "baseErrorCode"),
        optional(new AffectedCheck(Side.BASE, CheckType.KEYBOARD_SCENARIO, "sc", AffectedCheck.ERROR, "E"),
            "scenarioId", "errorCode"),
        optional(new BuildProvenance("scanner-build", SHA40, "app", SHA64, SHA64),
            "distTreeHashBefore", "distTreeHashAfter"))
        .flatMap(Function.identity());
  }

  private static Stream<Arguments> optional(Record record, String... names) {
    return required(record, names);
  }

  /** The required and optional lists together cover every reference component of each record. */
  @Test
  void requiredAndOptionalListsCoverEveryReferenceComponent() {
    List<String> covered = new ArrayList<>();
    Stream.concat(requiredComponents(), optionalComponents())
        .forEach(a -> covered.add((String) a.get()[0]));
    for (Record record :
        List.<Record>of(scanResult(), completedTarget(), axeCheck(), declaredAxeFinding(), provenance(),
            new EvidenceDigest("a", SHA64), manifest(), manifestState(), comparisonResult(),
            existingFinding(), gapEntry(), affectedCheck())) {
      for (RecordComponent rc : record.getClass().getRecordComponents()) {
        if (!rc.getType().isPrimitive()) {
          String label = record.getClass().getSimpleName() + "." + rc.getName();
          assertTrue(covered.contains(label), label + " is neither required nor optional in this test");
        }
      }
    }
  }

  // ---------------------------------------------------------------- defensive copies

  static Stream<Arguments> listComponents() {
    return Stream.of(
        Arguments.of(scanResult(), "targets", completedTarget()),
        Arguments.of(scanResult(), "findings", declaredAxeFinding()),
        Arguments.of(completedTarget(), "checks", axeCheck()),
        Arguments.of(declaredAxeFinding(), "evidenceRefs", "x.json"),
        Arguments.of(provenance(), "relaxedCanonicalPreconditions", "x"),
        Arguments.of(provenance(), "withheldDiagnoses", new WithheldDiagnosis(List.of())),
        Arguments.of(provenance(), "evidenceFiles", "x.json"),
        Arguments.of(provenance(), "evidenceDigests", new EvidenceDigest("x.json", SHA64)),
        Arguments.of(manifest(), "components", new ManifestComponent("c", List.of(), List.of())),
        Arguments.of(manifestState(), "keyboardScenarios", new KeyboardScenarioDecl("s", "t")),
        Arguments.of(comparisonResult(), "problems", new Problem("C", "/f", null, null, null, null)),
        Arguments.of(comparisonResult(), "coverage", gapEntry()),
        Arguments.of(comparisonResult(), "findings", unmappedFinding()),
        Arguments.of(existingFinding(), "baseEvidenceRefs", "x.json"),
        Arguments.of(existingFinding(), "headEvidenceRefs", "x.json"),
        Arguments.of(gapEntry(), "affectedChecks", affectedCheck()));
  }

  @ParameterizedTest(name = "{0}.{1}")
  @MethodSource("listComponents")
  @SuppressWarnings({"unchecked", "rawtypes"})
  void listComponentIsDefensiveCopyAndUnmodifiable(Record record, String component, Object extra) {
    List source = new ArrayList((List) RecordReflection.get(record, component));
    Record built = RecordReflection.with(record, component, source);
    List exposed = (List) RecordReflection.get(built, component);
    List snapshot = List.copyOf(exposed);

    source.add(extra);
    assertEquals(snapshot, RecordReflection.get(built, component));

    assertThrows(UnsupportedOperationException.class, () -> exposed.add(extra));
    if (!exposed.isEmpty()) {
      assertThrows(UnsupportedOperationException.class, () -> exposed.remove(0));
    }

    List withNull = new ArrayList(snapshot);
    withNull.add(null);
    assertThrows(NullPointerException.class, () -> RecordReflection.with(record, component, withNull));
  }

  @Test
  void nestedListsAreDefensiveCopies() {
    List<String> files = new ArrayList<>(List.of("a.json"));
    WithheldDiagnosis diagnosis = new WithheldDiagnosis(files);
    files.add("b.json");
    assertEquals(List.of("a.json"), diagnosis.evidenceRefs());
    assertThrows(UnsupportedOperationException.class, () -> diagnosis.evidenceRefs().add("c"));

    List<String> problems = new ArrayList<>(List.of("p"));
    ProvenanceScanner scanner = new ProvenanceScanner("n", "v", SHA40, false, problems);
    problems.clear();
    assertEquals(List.of("p"), scanner.trustedTreeProblems());

    List<String> targets = new ArrayList<>(List.of("t"));
    List<ManifestState> states = new ArrayList<>(List.of(manifestState()));
    ManifestComponent component = new ManifestComponent("c", targets, states);
    targets.add("u");
    states.clear();
    assertEquals(List.of("t"), component.stableTargets());
    assertEquals(1, component.states().size());
    assertThrows(UnsupportedOperationException.class, () -> component.states().clear());
  }

  // ---------------------------------------------------------------- ComparisonResult

  @Test
  void countsAreSortedCopiedAndUnmodifiable() {
    java.util.HashMap<Classification, Integer> source = new java.util.HashMap<>();
    source.put(Classification.UNVERIFIED, 3);
    source.put(Classification.NEW, 1);
    source.put(Classification.AMBIGUOUS, 2);
    ComparisonResult result =
        RecordReflection.with(comparisonResult(), "counts", new java.util.TreeMap<>(source));
    SortedMap<Classification, Integer> counts = result.counts();
    assertEquals(
        List.of(Classification.NEW, Classification.AMBIGUOUS, Classification.UNVERIFIED),
        List.copyOf(counts.keySet()));
    assertThrows(UnsupportedOperationException.class, () -> counts.put(Classification.NEW, 9));
    assertThrows(UnsupportedOperationException.class, () -> counts.remove(Classification.NEW));
    assertThrows(UnsupportedOperationException.class, counts::clear);

    java.util.TreeMap<Classification, Integer> mutable = new java.util.TreeMap<>(source);
    ComparisonResult copied = RecordReflection.with(comparisonResult(), "counts", mutable);
    mutable.put(Classification.RESOLVED, 5);
    assertFalse(copied.counts().containsKey(Classification.RESOLVED));

    java.util.TreeMap<Classification, Integer> nullValue = new java.util.TreeMap<>();
    nullValue.put(Classification.NEW, null);
    assertThrows(NullPointerException.class,
        () -> RecordReflection.with(comparisonResult(), "counts", nullValue));
  }

  @Test
  void comparisonResultVersionsAndNoPolicyComponent() {
    assertEquals("0.1.0", ComparisonResult.COMPARATOR_VERSION);
    assertEquals("fp1", ComparisonResult.FINGERPRINT_VERSION);
    List<String> forbidden = List.of("pass", "fail", "block", "policy", "verdict", "gate", "approve");
    for (RecordComponent rc : ComparisonResult.class.getRecordComponents()) {
      String name = rc.getName().toLowerCase(Locale.ROOT);
      for (String word : forbidden) {
        assertFalse(name.contains(word), "ComparisonResult component " + rc.getName());
      }
      assertFalse(rc.getType() == Boolean.class, "no boxed decision flags");
    }
    assertEquals(
        List.of("comparatorVersion", "fingerprintVersion", "status", "expected", "problems",
            "coverage", "findings", "counts", "decisionInputsComplete"),
        Arrays.stream(ComparisonResult.class.getRecordComponents()).map(RecordComponent::getName).toList());
  }

  // ---------------------------------------------------------------- AffectedCheck, ValidatedSideEvidence

  @ParameterizedTest
  @ValueSource(strings = {"ERROR", "NOT_RUN", "MISSING"})
  void affectedCheckAcceptsGapStatuses(String status) {
    assertEquals(status, RecordReflection.with(affectedCheck(), "status", status).status());
  }

  @ParameterizedTest
  @ValueSource(strings = {"PASSED", "FAILED", "error", "missing", "", "TARGET_MISSING"})
  void affectedCheckRejectsOtherStatuses(String status) {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class,
            () -> RecordReflection.with(affectedCheck(), "status", status));
    assertTrue(e.getMessage().startsWith("status:"));
  }

  @Test
  void validatedSideEvidenceConstructorIsNotPublic() throws Exception {
    assertEquals(0, ValidatedSideEvidence.class.getConstructors().length);
    var ctor = ValidatedSideEvidence.class.getDeclaredConstructor(ScanResult.class, Provenance.class);
    int modifiers = ctor.getModifiers();
    assertFalse(Modifier.isPublic(modifiers));
    assertFalse(Modifier.isProtected(modifiers));
    assertFalse(Modifier.isPrivate(modifiers));
    assertTrue(Modifier.isFinal(ValidatedSideEvidence.class.getModifiers()));

    ValidatedSideEvidence evidence = new ValidatedSideEvidence(scanResult(), provenance());
    assertEquals(scanResult(), evidence.result());
    assertEquals(provenance(), evidence.provenance());
    assertThrows(NullPointerException.class, () -> new ValidatedSideEvidence(null, provenance()));
    assertThrows(NullPointerException.class, () -> new ValidatedSideEvidence(scanResult(), null));
  }
}
