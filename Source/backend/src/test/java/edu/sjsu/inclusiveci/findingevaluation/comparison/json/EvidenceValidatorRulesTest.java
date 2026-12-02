package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Check;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExecutionError;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Finding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.RunStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetExecution;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Task 5.5, T19: one derived side per {@link EvidenceValidator} scan-result rule (design "Validator
 * problem codes"), plus a double-breakage test and a validator-level false-RESOLVED guard. The 11
 * contract examples are covered by {@link EvidenceValidatorContractExamplesTest}; evidence metadata
 * (T18) by {@link EvidenceValidatorEvidenceMetadataTest}.
 *
 * <p>Every derived document is first asserted schema-conformant, so each rejection comes from the
 * validator rule under test and not from shape. Each test asserts the complete problem list (code,
 * JSON Pointer, side, values), so no unrelated code can appear unnoticed.
 *
 * <p>Target indices of {@code valid-clean-base} / {@code valid-button-regression}: 0
 * payment-button/default (AXE, payment-button-keyboard-activation), 1 email-field/default (AXE), 2
 * help-tooltip/default (AXE), 3 help-tooltip/tooltip-open (AXE, tooltip-keyboard-open), 4
 * confirmation-modal/default, 5 confirmation-modal/modal-open, 6 legacy-debt/default (AXE FAILED,
 * finding 0 {@code label}). {@code valid-button-regression} adds finding 1 {@code button-name} on
 * target 0 with AXE FAILED.
 */
class EvidenceValidatorRulesTest {

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();

  private static final int PAYMENT = 0;
  private static final int EMAIL = 1;
  private static final int TOOLTIP_OPEN = 3;

  // ---- Coverage (Req 4.1 to 4.3) ----

  @Test
  void undeclaredTargetIsCoverageUndeclaredTarget() {
    ScanResult r =
        addTarget(
            cleanHead(),
            completed("payment-button", "ghost-state", List.of(check(CheckType.AXE, null, CheckStatus.PASSED))));

    assertProblems(r, problem(EvidenceValidator.COVERAGE_UNDECLARED_TARGET, "/targets/7"));
  }

  @Test
  void secondRecordForAStateIsCoverageDuplicateTarget() {
    ScanResult r = cleanHead();
    r = addTarget(r, r.targets().get(EMAIL));

    assertProblems(r, problem(EvidenceValidator.COVERAGE_DUPLICATE_TARGET, "/targets/7"));
  }

  @Test
  void stateWithoutRecordIsCoverageMissingTarget() {
    ScanResult r = removeTarget(cleanHead(), EMAIL);

    assertProblems(
        r,
        problem(EvidenceValidator.COVERAGE_MISSING_TARGET, "/targets", "email-field/default"));
  }

  // ---- Check shape (Req 4.4 to 4.7) ----

  @Test
  void checkNotRequiredOnCompletedTargetIsCheckUndeclared() {
    ScanResult r =
        mapChecks(
            cleanHead(),
            EMAIL,
            checks -> append(checks, check(CheckType.KEYBOARD_SCENARIO, "ghost-scenario", CheckStatus.PASSED)));

    assertProblems(r, problem(EvidenceValidator.CHECK_UNDECLARED, "/targets/1/checks/1"));
  }

  @Test
  void checkNotRequiredOnNonCompletedTargetIsCheckUndeclared() {
    ScanResult r = notRun(cleanHead(), "email-field", "default");
    r =
        mapChecks(
            r,
            EMAIL,
            checks -> append(checks, check(CheckType.KEYBOARD_SCENARIO, "ghost-scenario", CheckStatus.NOT_RUN)));

    assertProblems(r, problem(EvidenceValidator.CHECK_UNDECLARED, "/targets/1/checks/1"));
  }

  @Test
  void sameCheckKeyTwiceOnCompletedTargetIsCheckDuplicate() {
    ScanResult r = mapChecks(cleanHead(), EMAIL, checks -> append(checks, checks.get(0)));

    assertProblems(r, problem(EvidenceValidator.CHECK_DUPLICATE, "/targets/1/checks/1"));
  }

  @Test
  void sameCheckKeyTwiceOnNonCompletedTargetIsCheckDuplicate() {
    ScanResult r = notRun(cleanHead(), "email-field", "default");
    r = mapChecks(r, EMAIL, checks -> append(checks, checks.get(0)));

    assertProblems(r, problem(EvidenceValidator.CHECK_DUPLICATE, "/targets/1/checks/1"));
  }

  @Test
  void completedTargetLackingRequiredCheckIsCheckMissing() {
    ScanResult r = mapChecks(cleanHead(), PAYMENT, checks -> List.of(checks.get(0)));

    assertProblems(
        r,
        problem(
            EvidenceValidator.CHECK_MISSING,
            "/targets/0/checks",
            "KEYBOARD_SCENARIO|payment-button-keyboard-activation"));
  }

  @Test
  void errorCheckOnCompletedTargetIsCheckNotTerminal() {
    ScanResult r =
        mapChecks(cleanHead(), EMAIL, checks -> List.of(check(CheckType.AXE, null, CheckStatus.ERROR)));

    assertProblems(r, problem(EvidenceValidator.CHECK_NOT_TERMINAL, "/targets/1/checks/0/status"));
  }

  @Test
  void notRunCheckOnCompletedTargetIsCheckNotTerminal() {
    ScanResult r =
        mapChecks(
            cleanHead(),
            TOOLTIP_OPEN,
            checks ->
                List.of(
                    checks.get(0),
                    check(CheckType.KEYBOARD_SCENARIO, "tooltip-keyboard-open", CheckStatus.NOT_RUN)));

    assertProblems(r, problem(EvidenceValidator.CHECK_NOT_TERMINAL, "/targets/3/checks/1/status"));
  }

  // ---- Finding relationships and identity (Req 4.8 to 4.14) ----

  @Test
  void findingOnUndeclaredStateIsFindingUndeclaredTarget() {
    ScanResult r =
        addFindingRaw(cleanHead(), axeFinding("payment-button", "ghost-state", "button-name", "payment-button"));

    assertProblems(r, problem(EvidenceValidator.FINDING_UNDECLARED_TARGET, "/findings/1"));
  }

  @Test
  void findingOnNonCompletedTargetIsFindingOnNonCompletedTarget() {
    ScanResult r =
        ExampleDerivations.withTargetStatus(
            cleanHead(), "email-field", "default", TargetStatus.TARGET_MISSING);
    r = addFindingRaw(r, axeFinding("email-field", "default", "label", "email-input"));

    assertProblems(r, problem(EvidenceValidator.FINDING_ON_NON_COMPLETED_TARGET, "/findings/1"));
  }

  @Test
  void axeFindingOnAxeDisabledStateIsFindingAxeDisabled() {
    // payment-button/default keeps its keyboard scenario, so axe=false stays schema-valid.
    TrustedManifest axeOff = manifestWithPaymentDefaultAxeDisabled();
    ScanResult keyboardOnly =
        mapChecks(cleanHead(), PAYMENT, checks -> List.of(checks.get(1)));
    assertInstanceOf(ValidationOutcome.Valid.class, validate(keyboardOnly, axeOff));

    ScanResult r =
        addFindingRaw(
            keyboardOnly, axeFinding("payment-button", "default", "button-name", "payment-button"));

    assertProblems(r, axeOff, problem(EvidenceValidator.FINDING_AXE_DISABLED, "/findings/1"));
  }

  @Test
  void declaredStableTargetOutsideComponentIsFindingUndeclaredStableTarget() {
    ScanResult r =
        ExampleDerivations.withFinding(
            cleanHead(), axeFinding("email-field", "default", "label", "ghost-target"));

    assertProblems(
        r, problem(EvidenceValidator.FINDING_UNDECLARED_STABLE_TARGET, "/findings/1/stableTargetId"));
  }

  @Test
  void keyboardFindingWithUndeclaredScenarioIsFindingUndeclaredScenario() {
    Finding f = keyboardFinding("help-tooltip", "tooltip-open", "ghost-scenario", "tooltip-trigger");
    ScanResult r = addFindingRaw(cleanHead(), f);

    assertProblems(r, problem(EvidenceValidator.FINDING_UNDECLARED_SCENARIO, "/findings/1/scenarioId"));
  }

  @Test
  void keyboardFindingOnOtherStableTargetIsFindingScenarioTargetMismatch() {
    // payment-status is a declared stable target of payment-button, but not the scenario's.
    Finding f =
        keyboardFinding(
            "payment-button", "default", "payment-button-keyboard-activation", "payment-status");
    ScanResult r = ExampleDerivations.withFinding(cleanHead(), f);

    assertProblems(
        r, problem(EvidenceValidator.FINDING_SCENARIO_TARGET_MISMATCH, "/findings/1/stableTargetId"));
  }

  @Test
  void sameIdentityAndOccurrenceTwiceIsDuplicateFindingOccurrence() {
    ScanResult r = cleanHead();
    Finding legacy = r.findings().get(0);
    // Selector and message are not part of the identity.
    Finding copy =
        new Finding(
            legacy.findingType(), legacy.componentId(), legacy.stateId(), legacy.ruleId(),
            legacy.scenarioId(), legacy.targetMapping(), legacy.stableTargetId(),
            legacy.occurrence(), legacy.impact(), "Another message", legacy.helpUrl(),
            "#other", legacy.expected(), legacy.observed(), legacy.evidenceRefs());
    r = addFindingRaw(r, copy);

    assertProblems(r, problem(EvidenceValidator.DUPLICATE_FINDING_OCCURRENCE, "/findings/1"));
  }

  // ---- Check-finding consistency (Req 4.15 to 4.17) ----

  @Test
  void failedAxeCheckWithoutFindingIsCheckFindingMismatchAtCheck() {
    ScanResult r = setCheckStatus(cleanHead(), EMAIL, 0, CheckStatus.FAILED);

    assertProblems(r, problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/1/checks/0/status"));
  }

  @Test
  void failedKeyboardCheckWithoutFindingIsCheckFindingMismatchAtCheck() {
    ScanResult r = setCheckStatus(cleanHead(), TOOLTIP_OPEN, 1, CheckStatus.FAILED);

    assertProblems(r, problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/3/checks/1/status"));
  }

  @Test
  void passedAxeCheckWithFindingIsReportedOnceAtCheck() {
    ScanResult r = setCheckStatus(buttonRegressionHead(), PAYMENT, 0, CheckStatus.PASSED);

    assertProblems(r, problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/0/checks/0/status"));
  }

  @Test
  void passedKeyboardCheckWithFindingIsReportedOnceAtCheck() {
    ScanResult r =
        setCheckStatus(ExampleDerivations.t11KeyboardHead(), TOOLTIP_OPEN, 1, CheckStatus.PASSED);

    assertProblems(r, problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/3/checks/1/status"));
  }

  @Test
  void findingWithoutCheckOfItsKeyIsCheckFindingMismatchAtFinding() {
    // Removing the check also makes it missing: CHECK_MISSING is the documented co-occurring code.
    ScanResult r =
        mapChecks(ExampleDerivations.t11KeyboardHead(), TOOLTIP_OPEN, checks -> List.of(checks.get(0)));

    assertProblems(
        r,
        problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/findings/1"),
        problem(EvidenceValidator.CHECK_MISSING, "/targets/3/checks", "KEYBOARD_SCENARIO|tooltip-keyboard-open"));
  }

  @Test
  void findingWhoseCheckIsNotTerminalIsCheckFindingMismatchAtFinding() {
    // An ERROR check is neither FAILED nor PASSED; CHECK_NOT_TERMINAL is the co-occurring code.
    ScanResult r =
        mapChecks(
            ExampleDerivations.t11KeyboardHead(),
            TOOLTIP_OPEN,
            checks ->
                List.of(
                    checks.get(0),
                    check(CheckType.KEYBOARD_SCENARIO, "tooltip-keyboard-open", CheckStatus.ERROR)));

    assertProblems(
        r,
        problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/findings/1"),
        problem(EvidenceValidator.CHECK_NOT_TERMINAL, "/targets/3/checks/1/status"));
  }

  // ---- Collection and ordering (Req 4.23) ----

  @Test
  void independentViolationsAreAllReportedInDeterministicOrder() {
    ScanResult base = ExampleDerivations.asSide(cleanHead(), Side.BASE);
    // Breakage 1: email-field/default has no record. Targets shift: tooltip-open becomes index 2.
    ScanResult r = removeTarget(base, EMAIL);
    // Breakage 2: FAILED keyboard check without a finding.
    r = setCheckStatus(r, TOOLTIP_OPEN - 1, 1, CheckStatus.FAILED);
    // Breakage 3: provenance lists a digest for an unlisted file.
    Provenance p = ProvenanceFixtures.canonicalFor(r);
    p =
        ProvenanceFixtures.withEvidenceDigests(
            p, ProvenanceFixtures.digestsFor(List.of("artifacts/base/unlisted.json")));
    assertSchemaConformant(r);

    List<Problem> expected =
        List.of(
            new Problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/2/checks/1/status", Side.BASE, null, null, null),
            new Problem(EvidenceValidator.COVERAGE_MISSING_TARGET, "/targets", Side.BASE, null, null, "email-field/default"),
            new Problem(EvidenceValidator.PROVENANCE_EVIDENCE_INVALID, "/provenance/evidenceDigests", Side.BASE, null, null, null));
    assertEquals(expected, invalid(EvidenceValidator.validate(r, p, MANIFEST)));
    // Same input again: same problems, same order (sorted by code, field, side, values).
    assertEquals(expected, invalid(EvidenceValidator.validate(r, p, MANIFEST)));
  }

  // ---- False-RESOLVED guard (validator level; T15 itself is task 9.9) ----

  @Test
  void headFailedAxeCheckWithDroppedFindingIsRejected() {
    ScanResult head = buttonRegressionHead();
    ScanResult base = ExampleDerivations.asSide(head, Side.BASE);
    assertInstanceOf(ValidationOutcome.Valid.class, validate(base, MANIFEST));

    ScanResult broken = removeFindingsRaw(head, f -> "button-name".equals(f.ruleId()));
    assertEquals(CheckStatus.FAILED, broken.targets().get(PAYMENT).checks().get(0).status());

    assertProblems(
        broken, problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/0/checks/0/status"));
  }

  @Test
  void headFailedKeyboardCheckWithDroppedFindingIsRejected() {
    ScanResult head = ExampleDerivations.t11KeyboardHead();
    ScanResult base = ExampleDerivations.asSide(head, Side.BASE);
    assertInstanceOf(ValidationOutcome.Valid.class, validate(base, MANIFEST));

    ScanResult broken =
        removeFindingsRaw(head, f -> "tooltip-keyboard-open".equals(f.scenarioId()));
    assertEquals(CheckStatus.FAILED, broken.targets().get(TOOLTIP_OPEN).checks().get(1).status());

    assertProblems(
        broken, problem(EvidenceValidator.CHECK_FINDING_MISMATCH, "/targets/3/checks/1/status"));
  }

  // ---- Helpers ----

  private static ScanResult cleanHead() {
    ScanResult r = ExampleDerivations.asSide(ExampleDerivations.example(ExampleDerivations.CLEAN_BASE), Side.HEAD);
    assertInstanceOf(ValidationOutcome.Valid.class, validate(r, MANIFEST));
    return r;
  }

  private static ScanResult buttonRegressionHead() {
    ScanResult r = ExampleDerivations.example(ExampleDerivations.BUTTON_REGRESSION);
    assertEquals(Side.HEAD, r.side());
    return r;
  }

  private static Problem problem(String code, String field) {
    return new Problem(code, field, Side.HEAD, null, null, null);
  }

  private static Problem problem(String code, String field, String expectedValue) {
    return new Problem(code, field, Side.HEAD, null, null, expectedValue);
  }

  private static void assertProblems(ScanResult r, Problem... expected) {
    assertProblems(r, MANIFEST, expected);
  }

  private static void assertProblems(ScanResult r, TrustedManifest manifest, Problem... expected) {
    assertSchemaConformant(r);
    assertEquals(List.of(expected), invalid(validate(r, manifest)));
  }

  static void assertSchemaConformant(ScanResult r) {
    assertEquals(
        List.of(),
        SchemaConformance.violations(
            ScanResultJsonMapper.toTree(r), ContractFiles.schemas().scanResult()));
  }

  private static ValidationOutcome validate(ScanResult r, TrustedManifest manifest) {
    return EvidenceValidator.validate(r, ProvenanceFixtures.canonicalFor(r), manifest);
  }

  static List<Problem> invalid(ValidationOutcome outcome) {
    return assertInstanceOf(ValidationOutcome.Invalid.class, outcome).problems();
  }

  private static TrustedManifest manifestWithPaymentDefaultAxeDisabled() {
    ObjectNode tree = (ObjectNode) ContractFiles.tree("target-manifest.json");
    ObjectNode state = (ObjectNode) tree.path("components").get(0).path("states").get(0);
    assertEquals("payment-button", tree.path("components").get(0).path("componentId").asText());
    assertEquals("default", state.path("stateId").asText());
    state.put("axe", false);
    try {
      return ManifestJsonMapper.fromBytes(
          new ObjectMapper().writeValueAsBytes(tree), ContractFiles.schemas());
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Check check(CheckType type, String scenarioId, CheckStatus status) {
    ExecutionError error =
        status == CheckStatus.ERROR || status == CheckStatus.NOT_RUN
            ? new ExecutionError("CHECK_" + status.name(), "Check " + status.name() + " in a test fixture.")
            : null;
    return new Check(type, scenarioId, status, error);
  }

  private static TargetExecution completed(String componentId, String stateId, List<Check> checks) {
    return new TargetExecution(
        componentId, stateId, TargetStatus.COMPLETED, null,
        "2026-01-01T00:00:00Z", "2026-01-01T00:00:01Z", checks);
  }

  private static Finding axeFinding(
      String componentId, String stateId, String ruleId, String stableTargetId) {
    return new Finding(
        FindingType.AXE_RULE, componentId, stateId, ruleId, null, TargetMapping.DECLARED,
        stableTargetId, 1, Impact.SERIOUS, "Derived test finding", null, null, null, null,
        List.of());
  }

  private static Finding keyboardFinding(
      String componentId, String stateId, String scenarioId, String stableTargetId) {
    Finding k = ExampleDerivations.keyboardFinding();
    return new Finding(
        FindingType.KEYBOARD_SCENARIO, componentId, stateId, null, scenarioId,
        TargetMapping.DECLARED, stableTargetId, 1, k.impact(), k.message(), null, k.selector(),
        k.expected(), k.observed(), k.evidenceRefs());
  }

  private static <T> List<T> append(List<T> list, T item) {
    List<T> out = new ArrayList<>(list);
    out.add(item);
    return out;
  }

  /** {@code withTargetStatus} NOT_RUN with NOT_RUN checks. */
  private static ScanResult notRun(ScanResult r, String componentId, String stateId) {
    return ExampleDerivations.withTargetStatus(r, componentId, stateId, TargetStatus.NOT_RUN);
  }

  private static ScanResult addTarget(ScanResult r, TargetExecution t) {
    return with(r, append(r.targets(), t), r.findings());
  }

  private static ScanResult removeTarget(ScanResult r, int index) {
    List<TargetExecution> targets = new ArrayList<>(r.targets());
    targets.remove(index);
    return with(r, targets, r.findings());
  }

  private static ScanResult mapChecks(ScanResult r, int index, UnaryOperator<List<Check>> f) {
    List<TargetExecution> targets = new ArrayList<>(r.targets());
    TargetExecution t = targets.get(index);
    targets.set(
        index,
        new TargetExecution(
            t.componentId(), t.stateId(), t.status(), t.error(), t.startedAt(), t.completedAt(),
            f.apply(t.checks())));
    return with(r, targets, r.findings());
  }

  private static ScanResult setCheckStatus(ScanResult r, int target, int checkIndex, CheckStatus s) {
    return mapChecks(
        r,
        target,
        checks -> {
          List<Check> out = new ArrayList<>(checks);
          Check c = out.get(checkIndex);
          out.set(checkIndex, check(c.checkType(), c.scenarioId(), s));
          return out;
        });
  }

  /** Adds a finding without touching any check status. */
  private static ScanResult addFindingRaw(ScanResult r, Finding f) {
    return with(r, r.targets(), append(r.findings(), f));
  }

  /** Removes findings without touching any check status. */
  private static ScanResult removeFindingsRaw(
      ScanResult r, java.util.function.Predicate<Finding> which) {
    List<Finding> kept = r.findings().stream().filter(which.negate()).toList();
    assertEquals(r.findings().size() - 1, kept.size());
    return with(r, r.targets(), kept);
  }

  /** Copy with targets and findings replaced; runStatus follows the targets. */
  private static ScanResult with(ScanResult r, List<TargetExecution> targets, List<Finding> findings) {
    boolean complete = targets.stream().allMatch(t -> t.status() == TargetStatus.COMPLETED);
    RunStatus runStatus = complete ? RunStatus.COMPLETE : RunStatus.INCOMPLETE;
    return new ScanResult(
        r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(),
        r.side(), r.commitSha(), r.comparison(), r.scanner(), r.manifest(), r.configurationHash(),
        r.toolchain(), r.environment(), r.startedAt(), r.completedAt(), runStatus, targets,
        findings);
  }
}
