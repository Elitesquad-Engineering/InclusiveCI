package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Check;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceDigest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Finding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.RunStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetExecution;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Task 5.2 (Req 17.2): every derivation from {@link ExampleDerivations}, paired with {@link
 * ProvenanceFixtures#canonicalFor}, is schema-conformant and {@link EvidenceValidator} {@code
 * Valid}; plus the specific content each derivation promises.
 */
class ExampleDerivationsTest {

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();

  static Stream<Arguments> derivations() {
    Map<String, Supplier<ScanResult>> d = new LinkedHashMap<>();
    d.put("T1 base (clean-base)", () -> ExampleDerivations.t1Pair().base());
    d.put("T1 head (button-regression)", () -> ExampleDerivations.t1Pair().head());
    d.put(
        "button-regression re-sided as BASE",
        () -> ExampleDerivations.asSide(ExampleDerivations.t1Pair().head(), Side.BASE));
    d.put(
        "clean-base re-sided as HEAD",
        () -> ExampleDerivations.asSide(ExampleDerivations.t1Pair().base(), Side.HEAD));
    d.put("T11 keyboard HEAD", ExampleDerivations::t11KeyboardHead);
    d.put(
        "button-name dropped from HEAD",
        () ->
            ExampleDerivations.withoutFindings(
                ExampleDerivations.t1Pair().head(), f -> "button-name".equals(f.ruleId())));
    d.put(
        "all findings dropped from BASE",
        () -> ExampleDerivations.withoutFindings(ExampleDerivations.t1Pair().base(), f -> true));
    d.put(
        "second button-name occurrence added to HEAD",
        () ->
            ExampleDerivations.withFinding(
                ExampleDerivations.t1Pair().head(), occurrence(ExampleDerivations.buttonNameFinding(), 2)));
    d.put(
        "HEAD payment-button/default TARGET_MISSING",
        () ->
            ExampleDerivations.withTargetStatus(
                ExampleDerivations.t1Pair().head(), "payment-button", "default",
                TargetStatus.TARGET_MISSING));
    d.put(
        "BASE help-tooltip/tooltip-open EXECUTION_ERROR with ERROR checks",
        () ->
            ExampleDerivations.withTargetStatus(
                ExampleDerivations.t1Pair().base(), "help-tooltip", "tooltip-open",
                TargetStatus.EXECUTION_ERROR, CheckStatus.ERROR));
    d.put(
        "HEAD confirmation-modal/modal-open NOT_RUN",
        () ->
            ExampleDerivations.withTargetStatus(
                ExampleDerivations.t1Pair().head(), "confirmation-modal", "modal-open",
                TargetStatus.NOT_RUN));
    return d.entrySet().stream().map(e -> Arguments.of(e.getKey(), e.getValue()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("derivations")
  void derivationIsSchemaConformantAndValid(String name, Supplier<ScanResult> derivation) {
    ScanResult r = derivation.get();

    assertEquals(
        List.of(),
        SchemaConformance.violations(
            ScanResultJsonMapper.toTree(r), ContractFiles.schemas().scanResult()),
        name);
    assertInstanceOf(
        ValidationOutcome.Valid.class,
        EvidenceValidator.validate(r, ProvenanceFixtures.canonicalFor(r), MANIFEST),
        name);
  }

  @Test
  void t1PairExpectedComparisonIsTheSharedIdentity() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();

    assertEquals(Side.BASE, pair.base().side());
    assertEquals(Side.HEAD, pair.head().side());
    assertEquals(ExampleDerivations.expectedFor(pair.head()), pair.expected());
    assertEquals(pair.base().runId(), pair.expected().runId());
    assertEquals(pair.base().commitSha(), pair.expected().baseSha());
    assertEquals(pair.head().commitSha(), pair.expected().headSha());
  }

  @Test
  void asSideAdjustsCommitShaOnly() {
    ScanResult base = ExampleDerivations.t1Pair().base();

    ScanResult head = ExampleDerivations.asSide(base, Side.HEAD);

    assertEquals(Side.HEAD, head.side());
    assertEquals(base.comparison().headSha(), head.commitSha());
    assertEquals(base.findings(), head.findings());
    assertEquals(base.targets(), head.targets());
    assertEquals(base.runId(), head.runId());
  }

  @Test
  void t11HeadKeepsCleanBaseIdentityAndFailsTheKeyboardCheck() {
    ScanResult cleanBase = ExampleDerivations.t1Pair().base();

    ScanResult head = ExampleDerivations.t11KeyboardHead();

    assertEquals(Side.HEAD, head.side());
    assertEquals(cleanBase.comparison().headSha(), head.commitSha());
    assertEquals(cleanBase.runId(), head.runId());
    assertEquals(ExampleDerivations.expectedFor(cleanBase), ExampleDerivations.expectedFor(head));
    Finding k =
        head.findings().stream().filter(f -> "tooltip-keyboard-open".equals(f.scenarioId()))
            .findFirst().orElseThrow();
    assertEquals("tooltip-trigger", k.stableTargetId());
    assertEquals(ExampleDerivations.keyboardFinding().expected(), k.expected());
    assertEquals(ExampleDerivations.keyboardFinding().observed(), k.observed());
    assertEquals(CheckStatus.FAILED, check(head, "help-tooltip", "tooltip-open", 1).status());
    assertEquals(CheckStatus.PASSED, check(head, "help-tooltip", "tooltip-open", 0).status());
  }

  @Test
  void droppingTheLastFindingOfACheckMakesItPassed() {
    ScanResult head = ExampleDerivations.t1Pair().head();

    ScanResult out =
        ExampleDerivations.withoutFindings(head, f -> "button-name".equals(f.ruleId()));

    assertEquals(CheckStatus.PASSED, check(out, "payment-button", "default", 0).status());
    assertEquals(head.findings().size() - 1, out.findings().size());
    assertThrows(
        IllegalArgumentException.class,
        () -> ExampleDerivations.withoutFindings(out, f -> "button-name".equals(f.ruleId())));
  }

  @Test
  void nonCompletedTargetHasErrorChecksAndNoFindings() {
    ScanResult out =
        ExampleDerivations.withTargetStatus(
            ExampleDerivations.t1Pair().head(), "payment-button", "default",
            TargetStatus.NOT_RUN);

    TargetExecution t = target(out, "payment-button", "default");
    assertEquals(TargetStatus.NOT_RUN, t.status());
    assertEquals("NOT_RUN", t.error().code());
    assertNull(t.startedAt());
    assertNull(t.completedAt());
    assertTrue(t.checks().stream().allMatch(c -> c.status() == CheckStatus.NOT_RUN && c.error() != null));
    assertTrue(out.findings().stream().noneMatch(f -> f.componentId().equals("payment-button")));
    assertEquals(RunStatus.INCOMPLETE, out.runStatus());
  }

  @Test
  void canonicalProvenanceFollowsTheDocumentedConvention() {
    ScanResult r = ExampleDerivations.t11KeyboardHead();
    r = ExampleDerivations.withFinding(r, ExampleDerivations.buttonNameFinding());

    Provenance p = ProvenanceFixtures.canonicalFor(r);

    assertEquals("1.1.0", p.provenanceVersion());
    assertEquals("canonical", p.mode());
    assertEquals(List.of(), p.relaxedCanonicalPreconditions());
    assertTrue(p.scanner().trustedTreeClean());
    assertEquals(r.scanner().revision(), p.scanner().revision());
    assertEquals("scanner-build", p.build().kind());
    assertEquals(r.commitSha(), p.build().commitSha());
    assertEquals(p.build().distTreeHashBefore(), p.build().distTreeHashAfter());
    assertEquals(r.configurationHash(), p.configurationHash());
    assertEquals(r.toolchain().lockfileSha256(), p.dependenciesLockfileSha256());
    assertEquals(List.of(), p.withheldDiagnoses());
    List<String> files =
        List.of(
            "artifacts/head/help-tooltip/tooltip-open/trace.zip",
            "artifacts/head/payment-button/default/axe.json");
    assertEquals(files, p.evidenceFiles());
    assertEquals(files, p.evidenceDigests().stream().map(EvidenceDigest::path).toList());
    for (EvidenceDigest d : p.evidenceDigests()) {
      assertTrue(d.sha256().matches("^[0-9a-f]{64}$"));
      assertEquals(ProvenanceFixtures.syntheticSha256(d.path()), d.sha256());
    }
  }

  @Test
  void syntheticSha256IsSha256OfUtf8Bytes() {
    assertEquals(
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        ProvenanceFixtures.syntheticSha256(""));
  }

  private static Finding occurrence(Finding f, int occurrence) {
    return new Finding(
        f.findingType(), f.componentId(), f.stateId(), f.ruleId(), f.scenarioId(),
        f.targetMapping(), f.stableTargetId(), occurrence, f.impact(), f.message(), f.helpUrl(),
        f.selector(), f.expected(), f.observed(), f.evidenceRefs());
  }

  private static TargetExecution target(ScanResult r, String componentId, String stateId) {
    return r.targets().stream()
        .filter(t -> t.componentId().equals(componentId) && t.stateId().equals(stateId))
        .findFirst()
        .orElseThrow();
  }

  private static Check check(ScanResult r, String componentId, String stateId, int index) {
    return target(r, componentId, stateId).checks().get(index);
  }
}
