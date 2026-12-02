package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Check;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExecutionError;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Finding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.RunStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetExecution;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Test helper that derives scan results from the contract examples in memory (design Testing
 * Strategy, Req 17.2). Examples are read in place through {@link ContractFiles} and never written.
 *
 * <p>Every derivation keeps the result consistent with Req 4 and the schema: a check of a {@code
 * COMPLETED} target is {@code FAILED} exactly when the state has at least one Corresponding_Finding
 * of its check key, else {@code PASSED}; findings exist only on {@code COMPLETED} targets; {@code
 * runStatus} is {@code COMPLETE} iff every target is {@code COMPLETED}, else {@code INCOMPLETE};
 * non-{@code COMPLETED} targets carry an error, and timestamps unless {@code NOT_RUN}. Pair these
 * results with {@link edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures#canonicalFor}.
 */
public final class ExampleDerivations {

  public static final String CLEAN_BASE = "valid-clean-base.json";
  public static final String BUTTON_REGRESSION = "valid-button-regression.json";
  public static final String KEYBOARD_FAILURE = "valid-keyboard-failure.json";

  /** BASE, HEAD, and the ExpectedComparison taken from their shared identity. */
  public record Pair(ScanResult base, ScanResult head, ExpectedComparison expected) {
    public Pair {
      Objects.requireNonNull(base, "base");
      Objects.requireNonNull(head, "head");
      Objects.requireNonNull(expected, "expected");
    }
  }

  private ExampleDerivations() {}

  /** Mapped contract example {@code examples/<name>}. */
  public static ScanResult example(String name) {
    return ScanResultJsonMapper.fromTree(ContractFiles.example(name));
  }

  /** Schema violations of {@code r} against {@code scan-result.schema.json}; empty when conformant. */
  public static List<SchemaConformance.SchemaViolation> schemaViolations(ScanResult r) {
    return SchemaConformance.violations(
        ScanResultJsonMapper.toTree(r), ContractFiles.schemas().scanResult());
  }

  /** The trusted manifest {@code target-manifest.json}. */
  public static TrustedManifest manifest() {
    return ManifestJsonMapper.fromBytes(ContractFiles.manifestBytes(), ContractFiles.schemas());
  }

  /** T1: {@code valid-clean-base} as BASE, {@code valid-button-regression} as HEAD. */
  public static Pair t1Pair() {
    ScanResult base = example(CLEAN_BASE);
    ScanResult head = example(BUTTON_REGRESSION);
    return new Pair(base, head, expectedFor(base));
  }

  /**
   * ExpectedComparison from a result's run identity: repository id, pull request, runId,
   * attempt, comparison, manifest sha256, configurationHash, scanner revision.
   */
  public static ExpectedComparison expectedFor(ScanResult r) {
    return new ExpectedComparison(
        r.repository().id(),
        r.pullRequestNumber(),
        r.runId(),
        r.attempt(),
        r.comparison().baseSelection(),
        r.comparison().baseSha(),
        r.comparison().headSha(),
        r.manifest().sha256(),
        r.configurationHash(),
        r.scanner().revision());
  }

  /**
   * Copy of {@code r} declared as {@code side}, with {@code commitSha} set to the matching SHA of
   * {@code r.comparison()}. All other content, including findings and timestamps, is unchanged.
   */
  public static ScanResult asSide(ScanResult r, Side side) {
    String commit = side == Side.BASE ? r.comparison().baseSha() : r.comparison().headSha();
    return new ScanResult(
        r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(), side,
        commit, r.comparison(), r.scanner(), r.manifest(), r.configurationHash(), r.toolchain(),
        r.environment(), r.startedAt(), r.completedAt(), r.runStatus(), r.targets(), r.findings());
  }

  /**
   * T11 HEAD: {@code valid-clean-base} re-sided as HEAD (same run identity) plus the {@code
   * tooltip-keyboard-open} finding on {@code help-tooltip/tooltip-open}, whose check becomes
   * {@code FAILED}. The finding is copied from {@code valid-keyboard-failure}; only that finding's
   * content is used, never that example's run identity.
   */
  public static ScanResult t11KeyboardHead() {
    return withFinding(asSide(example(CLEAN_BASE), Side.HEAD), keyboardFinding());
  }

  /** The {@code tooltip-keyboard-open} finding of {@code valid-keyboard-failure}. */
  public static Finding keyboardFinding() {
    return example(KEYBOARD_FAILURE).findings().stream()
        .filter(f -> f.findingType() == FindingType.KEYBOARD_SCENARIO)
        .filter(f -> "tooltip-keyboard-open".equals(f.scenarioId()))
        .findFirst()
        .orElseThrow();
  }

  /** The {@code button-name} finding of {@code valid-button-regression}. */
  public static Finding buttonNameFinding() {
    return example(BUTTON_REGRESSION).findings().stream()
        .filter(f -> "button-name".equals(f.ruleId()))
        .findFirst()
        .orElseThrow();
  }

  /**
   * Adds {@code f} and sets the Corresponding check of its state to {@code FAILED}. The state's
   * target must be {@code COMPLETED} and have a check of the finding's key.
   */
  public static ScanResult withFinding(ScanResult r, Finding f) {
    List<Finding> findings = new ArrayList<>(r.findings());
    findings.add(f);
    return recomputeCheckStatuses(withTargetsAndFindings(r, r.targets(), findings), f);
  }

  /**
   * Removes every finding matching {@code which}; a check left without a Corresponding_Finding
   * becomes {@code PASSED}. Fails if nothing matches.
   */
  public static ScanResult withoutFindings(ScanResult r, Predicate<Finding> which) {
    List<Finding> removed = r.findings().stream().filter(which).toList();
    if (removed.isEmpty()) {
      throw new IllegalArgumentException("no finding matched");
    }
    List<Finding> kept = r.findings().stream().filter(which.negate()).toList();
    ScanResult out = withTargetsAndFindings(r, r.targets(), kept);
    for (Finding f : removed) {
      out = recomputeCheckStatuses(out, f);
    }
    return out;
  }

  /** {@link #withTargetStatus(ScanResult, String, String, TargetStatus, CheckStatus)} with NOT_RUN checks. */
  public static ScanResult withTargetStatus(
      ScanResult r, String componentId, String stateId, TargetStatus status) {
    return withTargetStatus(r, componentId, stateId, status, CheckStatus.NOT_RUN);
  }

  /**
   * Sets one target to a non-{@code COMPLETED} {@code status}. The target gets error {@code
   * {code: <status>, message}}; timestamps are kept (or taken from the run) except for {@code
   * NOT_RUN}, which has none; each existing check gets {@code checkStatus} ({@code ERROR} or
   * {@code NOT_RUN}) with error code {@code CHECK_<checkStatus>}. Findings on that state are
   * removed (findings are only allowed on {@code COMPLETED} targets) and {@code runStatus} becomes
   * {@code INCOMPLETE}.
   */
  public static ScanResult withTargetStatus(
      ScanResult r,
      String componentId,
      String stateId,
      TargetStatus status,
      CheckStatus checkStatus) {
    if (status == TargetStatus.COMPLETED) {
      throw new IllegalArgumentException("status must not be COMPLETED");
    }
    if (checkStatus != CheckStatus.ERROR && checkStatus != CheckStatus.NOT_RUN) {
      throw new IllegalArgumentException("checkStatus must be ERROR or NOT_RUN");
    }
    boolean found = false;
    List<TargetExecution> targets = new ArrayList<>();
    for (TargetExecution t : r.targets()) {
      if (t.componentId().equals(componentId) && t.stateId().equals(stateId)) {
        found = true;
        List<Check> checks =
            t.checks().stream()
                .map(
                    c ->
                        new Check(
                            c.checkType(),
                            c.scenarioId(),
                            checkStatus,
                            new ExecutionError(
                                "CHECK_" + checkStatus.name(),
                                "Check " + checkStatus.name() + " in a derived test fixture.")))
                .toList();
        boolean timed = status != TargetStatus.NOT_RUN;
        targets.add(
            new TargetExecution(
                componentId,
                stateId,
                status,
                new ExecutionError(status.name(), "Target " + status.name() + " in a derived test fixture."),
                timed ? Objects.requireNonNullElse(t.startedAt(), r.startedAt()) : null,
                timed ? Objects.requireNonNullElse(t.completedAt(), r.completedAt()) : null,
                checks));
      } else {
        targets.add(t);
      }
    }
    if (!found) {
      throw new IllegalArgumentException("no target " + componentId + "/" + stateId);
    }
    List<Finding> findings =
        r.findings().stream()
            .filter(f -> !(f.componentId().equals(componentId) && f.stateId().equals(stateId)))
            .toList();
    return withTargetsAndFindings(r, targets, findings);
  }

  /** Copy with targets and findings replaced and {@code runStatus} derived from the targets. */
  private static ScanResult withTargetsAndFindings(
      ScanResult r, List<TargetExecution> targets, List<Finding> findings) {
    boolean complete = targets.stream().allMatch(t -> t.status() == TargetStatus.COMPLETED);
    RunStatus runStatus =
        complete
            ? RunStatus.COMPLETE
            : (r.runStatus() == RunStatus.COMPLETE ? RunStatus.INCOMPLETE : r.runStatus());
    return new ScanResult(
        r.schemaVersion(), r.runId(), r.attempt(), r.repository(), r.pullRequestNumber(),
        r.side(), r.commitSha(), r.comparison(), r.scanner(), r.manifest(), r.configurationHash(),
        r.toolchain(), r.environment(), r.startedAt(), r.completedAt(), runStatus, targets,
        findings);
  }

  /**
   * Sets the check of {@code f}'s key on {@code f}'s {@code COMPLETED} target to {@code FAILED}
   * if the state has a Corresponding_Finding, else {@code PASSED}.
   */
  private static ScanResult recomputeCheckStatuses(ScanResult r, Finding f) {
    boolean matched = false;
    List<TargetExecution> targets = new ArrayList<>();
    for (TargetExecution t : r.targets()) {
      if (!t.componentId().equals(f.componentId()) || !t.stateId().equals(f.stateId())) {
        targets.add(t);
        continue;
      }
      if (t.status() != TargetStatus.COMPLETED) {
        throw new IllegalArgumentException(
            "target " + t.componentId() + "/" + t.stateId() + " is not COMPLETED");
      }
      boolean failed = r.findings().stream().anyMatch(o -> sameStateAndKey(o, f));
      List<Check> checks = new ArrayList<>();
      for (Check c : t.checks()) {
        if (corresponds(c, f)) {
          matched = true;
          checks.add(
              new Check(
                  c.checkType(),
                  c.scenarioId(),
                  failed ? CheckStatus.FAILED : CheckStatus.PASSED,
                  null));
        } else {
          checks.add(c);
        }
      }
      targets.add(
          new TargetExecution(
              t.componentId(), t.stateId(), t.status(), t.error(), t.startedAt(),
              t.completedAt(), checks));
    }
    if (!matched) {
      throw new IllegalArgumentException(
          "no check of the finding's key on " + f.componentId() + "/" + f.stateId());
    }
    return withTargetsAndFindings(r, targets, r.findings());
  }

  private static boolean corresponds(Check c, Finding f) {
    return f.findingType() == FindingType.AXE_RULE
        ? c.checkType() == CheckType.AXE
        : c.checkType() == CheckType.KEYBOARD_SCENARIO && f.scenarioId().equals(c.scenarioId());
  }

  private static boolean sameStateAndKey(Finding a, Finding b) {
    return a.componentId().equals(b.componentId())
        && a.stateId().equals(b.stateId())
        && a.findingType() == b.findingType()
        && (a.findingType() == FindingType.AXE_RULE
            || Objects.equals(a.scenarioId(), b.scenarioId()));
  }
}
