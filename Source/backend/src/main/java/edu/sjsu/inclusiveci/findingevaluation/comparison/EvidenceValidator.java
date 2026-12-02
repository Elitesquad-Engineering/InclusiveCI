package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Enforces the input invariants that comparison relies on (Req 4) on one side's schema-conformant
 * scan result and provenance, against the trusted manifest. It is the only producer of {@link
 * ValidatedSideEvidence}.
 *
 * <p>Rules and codes follow {@code Source/contracts/src/validate.ts} ({@code validateScanResult}
 * coverage, finding, and per-check sections) and reuse its codes; {@code
 * PROVENANCE_EVIDENCE_INVALID} is comparator-specific. Every problem is collected (no fail-fast).
 * Problem {@code field} values are JSON Pointers into the scan result (for example {@code
 * /targets/0/checks/1/status}, {@code /findings/2}) or, prefixed with {@code /provenance}, into the
 * provenance sidecar. The returned problems are sorted by code, field, side, and values.
 *
 * <p>Out of scope here: schema shape (adapter), timestamp order and environment validity (contract
 * validator), and run identity, revisions, manifest, configuration, scanner, toolchain, environment,
 * and canonical provenance compatibility ({@code CompatibilityChecker}). Evidence metadata is
 * checked for internal consistency only; evidence bytes are never read and digests are never
 * recomputed (Req 4.22).
 */
public final class EvidenceValidator {

  public static final String COVERAGE_MISSING_TARGET = "COVERAGE_MISSING_TARGET";
  public static final String COVERAGE_DUPLICATE_TARGET = "COVERAGE_DUPLICATE_TARGET";
  public static final String COVERAGE_UNDECLARED_TARGET = "COVERAGE_UNDECLARED_TARGET";
  public static final String CHECK_UNDECLARED = "CHECK_UNDECLARED";
  public static final String CHECK_DUPLICATE = "CHECK_DUPLICATE";
  public static final String CHECK_MISSING = "CHECK_MISSING";
  public static final String CHECK_NOT_TERMINAL = "CHECK_NOT_TERMINAL";
  public static final String FINDING_UNDECLARED_TARGET = "FINDING_UNDECLARED_TARGET";
  public static final String FINDING_ON_NON_COMPLETED_TARGET = "FINDING_ON_NON_COMPLETED_TARGET";
  public static final String FINDING_AXE_DISABLED = "FINDING_AXE_DISABLED";
  public static final String FINDING_UNDECLARED_STABLE_TARGET = "FINDING_UNDECLARED_STABLE_TARGET";
  public static final String FINDING_UNDECLARED_SCENARIO = "FINDING_UNDECLARED_SCENARIO";
  public static final String FINDING_SCENARIO_TARGET_MISMATCH = "FINDING_SCENARIO_TARGET_MISMATCH";
  public static final String DUPLICATE_FINDING_OCCURRENCE = "DUPLICATE_FINDING_OCCURRENCE";
  public static final String CHECK_FINDING_MISMATCH = "CHECK_FINDING_MISMATCH";
  public static final String PROVENANCE_EVIDENCE_INVALID = "PROVENANCE_EVIDENCE_INVALID";

  private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
  private static final String AXE_KEY = "AXE";

  private static final Comparator<String> NULLS_FIRST =
      Comparator.nullsFirst(Comparator.<String>naturalOrder());
  /** Problem order shared with {@code CompatibilityChecker}: code, field, side, values. */
  static final Comparator<Problem> PROBLEM_ORDER =
      Comparator.comparing(Problem::code)
          .thenComparing(Problem::field)
          .thenComparing(Problem::side, Comparator.nullsFirst(Comparator.<Side>naturalOrder()))
          .thenComparing(Problem::baseValue, NULLS_FIRST)
          .thenComparing(Problem::headValue, NULLS_FIRST)
          .thenComparing(Problem::expectedValue, NULLS_FIRST);

  private EvidenceValidator() {}

  /** Validates a side, labelling problems with the side the result declares. */
  public static ValidationOutcome validate(
      ScanResult result, Provenance provenance, TrustedManifest manifest) {
    Objects.requireNonNull(result, "result");
    return validate(result.side(), result, provenance, manifest);
  }

  /**
   * Validates a side, labelling problems with {@code slot}, the side the caller supplied the
   * documents for. Whether {@code result.side()} equals the slot is a compatibility question
   * ({@code SIDE_MISMATCH}), not checked here.
   */
  public static ValidationOutcome validate(
      Side slot, ScanResult result, Provenance provenance, TrustedManifest manifest) {
    Objects.requireNonNull(slot, "slot");
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(provenance, "provenance");
    Objects.requireNonNull(manifest, "manifest");
    List<Problem> problems = new ArrayList<>();
    new Run(slot, result, manifest, problems).checkScanResult();
    checkEvidenceMetadata(slot, result, provenance, problems);
    if (problems.isEmpty()) {
      return new ValidationOutcome.Valid(new ValidatedSideEvidence(result, provenance));
    }
    problems.sort(PROBLEM_ORDER);
    return new ValidationOutcome.Invalid(problems);
  }

  private record StateKey(String componentId, String stateId) {
    String label() {
      return componentId + "/" + stateId;
    }
  }

  /** Check key as in validate.ts: "AXE" or "KEYBOARD_SCENARIO|scenarioId". */
  private static String checkKey(Check check) {
    return check.checkType() == CheckType.AXE ? AXE_KEY : scenarioKey(check.scenarioId());
  }

  private static String checkKey(Finding finding) {
    return finding.findingType() == FindingType.AXE_RULE
        ? AXE_KEY
        : scenarioKey(finding.scenarioId());
  }

  private static String scenarioKey(String scenarioId) {
    return "KEYBOARD_SCENARIO|" + scenarioId;
  }

  /** Coverage, check-shape, finding-relationship, and check-finding rules for one scan result. */
  private static final class Run {
    private final Side side;
    private final ScanResult scan;
    private final List<Problem> problems;
    private final Map<String, ManifestComponent> components = new HashMap<>();
    private final Map<StateKey, ManifestState> declaredStates = new LinkedHashMap<>();
    private final Map<StateKey, TargetExecution> records = new HashMap<>();
    private final Map<StateKey, Integer> recordIndex = new HashMap<>();
    private final Map<StateKey, Map<String, CheckStatus>> checkStatus = new HashMap<>();

    Run(Side side, ScanResult scan, TrustedManifest manifest, List<Problem> problems) {
      this.side = side;
      this.scan = scan;
      this.problems = problems;
      for (ManifestComponent c : manifest.components()) {
        components.put(c.componentId(), c);
        for (ManifestState s : c.states()) {
          declaredStates.put(new StateKey(c.componentId(), s.stateId()), s);
        }
      }
    }

    void checkScanResult() {
      checkCoverage();
      checkFindings();
      checkChecks();
      checkFindingsHaveFailedCheck();
    }

    private void add(String code, String field) {
      problems.add(new Problem(code, field, side, null, null, null));
    }

    private void add(String code, String field, String expectedValue) {
      problems.add(new Problem(code, field, side, null, null, expectedValue));
    }

    private boolean completed(StateKey key) {
      TargetExecution target = records.get(key);
      return target != null && target.status() == TargetStatus.COMPLETED;
    }

    // Req 4.1 to 4.3: exactly one execution record per manifest state.
    private void checkCoverage() {
      List<TargetExecution> targets = scan.targets();
      for (int i = 0; i < targets.size(); i++) {
        TargetExecution t = targets.get(i);
        StateKey key = new StateKey(t.componentId(), t.stateId());
        if (!declaredStates.containsKey(key)) {
          add(COVERAGE_UNDECLARED_TARGET, "/targets/" + i);
        } else if (records.containsKey(key)) {
          add(COVERAGE_DUPLICATE_TARGET, "/targets/" + i);
        } else {
          records.put(key, t);
          recordIndex.put(key, i);
        }
      }
      for (StateKey key : declaredStates.keySet()) {
        if (!records.containsKey(key)) {
          add(COVERAGE_MISSING_TARGET, "/targets", key.label());
        }
      }
    }

    // Req 4.8 to 4.14: finding relationships and identity uniqueness.
    private void checkFindings() {
      Set<List<Object>> identities = new HashSet<>();
      List<Finding> findings = scan.findings();
      for (int i = 0; i < findings.size(); i++) {
        Finding f = findings.get(i);
        String path = "/findings/" + i;
        StateKey key = new StateKey(f.componentId(), f.stateId());
        ManifestState state = declaredStates.get(key);
        if (state == null) {
          add(FINDING_UNDECLARED_TARGET, path);
        } else {
          if (!completed(key)) {
            add(FINDING_ON_NON_COMPLETED_TARGET, path);
          }
          if (f.findingType() == FindingType.AXE_RULE && !state.axe()) {
            add(FINDING_AXE_DISABLED, path);
          }
          ManifestComponent component = components.get(f.componentId());
          if (f.targetMapping() == TargetMapping.DECLARED
              && !component.stableTargets().contains(f.stableTargetId())) {
            add(FINDING_UNDECLARED_STABLE_TARGET, path + "/stableTargetId");
          }
          if (f.findingType() == FindingType.KEYBOARD_SCENARIO) {
            KeyboardScenarioDecl scenario = scenarioOf(state, f.scenarioId());
            if (scenario == null) {
              add(FINDING_UNDECLARED_SCENARIO, path + "/scenarioId");
            } else if (!scenario.stableTargetId().equals(f.stableTargetId())) {
              add(FINDING_SCENARIO_TARGET_MISMATCH, path + "/stableTargetId");
            }
          }
        }
        // Identity excludes selector and message, as in validate.ts.
        List<Object> identity =
            List.of(
                f.findingType(),
                f.componentId(),
                f.stateId(),
                Objects.requireNonNullElse(
                    f.ruleId() != null ? f.ruleId() : f.scenarioId(), ""),
                f.targetMapping(),
                Objects.requireNonNullElse(f.stableTargetId(), ""),
                f.occurrence());
        if (!identities.add(identity)) {
          add(DUPLICATE_FINDING_OCCURRENCE, path);
        }
      }
    }

    // Req 4.4 to 4.7, 4.15, 4.16: per-check rules on each recorded declared state.
    private void checkChecks() {
      Map<StateKey, Set<String>> findingKeys = new HashMap<>();
      for (Finding f : scan.findings()) {
        findingKeys
            .computeIfAbsent(new StateKey(f.componentId(), f.stateId()), k -> new HashSet<>())
            .add(checkKey(f));
      }
      for (Map.Entry<StateKey, ManifestState> entry : declaredStates.entrySet()) {
        StateKey key = entry.getKey();
        TargetExecution target = records.get(key);
        if (target == null) {
          continue;
        }
        ManifestState state = entry.getValue();
        String tPath = "/targets/" + recordIndex.get(key);
        boolean isCompleted = target.status() == TargetStatus.COMPLETED;
        Set<String> required = new TreeSet<>();
        if (state.axe()) {
          required.add(AXE_KEY);
        }
        for (KeyboardScenarioDecl s : state.keyboardScenarios()) {
          required.add(scenarioKey(s.scenarioId()));
        }
        Map<String, CheckStatus> seen = new HashMap<>();
        checkStatus.put(key, seen);
        Set<String> stateFindingKeys = findingKeys.getOrDefault(key, Set.of());
        List<Check> checks = target.checks();
        for (int ci = 0; ci < checks.size(); ci++) {
          Check c = checks.get(ci);
          String cPath = tPath + "/checks/" + ci;
          String ck = checkKey(c);
          if (!required.contains(ck)) {
            add(CHECK_UNDECLARED, cPath);
            continue;
          }
          if (seen.containsKey(ck)) {
            add(CHECK_DUPLICATE, cPath);
            continue;
          }
          seen.put(ck, c.status());
          if (!isCompleted) {
            continue;
          }
          if (c.status() == CheckStatus.ERROR || c.status() == CheckStatus.NOT_RUN) {
            add(CHECK_NOT_TERMINAL, cPath + "/status");
          }
          boolean hasFinding = stateFindingKeys.contains(ck);
          if (c.status() == CheckStatus.FAILED && !hasFinding) {
            add(CHECK_FINDING_MISMATCH, cPath + "/status");
          } else if (c.status() == CheckStatus.PASSED && hasFinding) {
            add(CHECK_FINDING_MISMATCH, cPath + "/status");
          }
        }
        if (isCompleted) {
          for (String ck : required) {
            if (!seen.containsKey(ck)) {
              add(CHECK_MISSING, tPath + "/checks", ck);
            }
          }
        }
      }
    }

    // Req 4.17: a finding on a COMPLETED target needs a terminal check of its key. A PASSED check
    // with a finding was already reported at the check; findings already rejected as undeclared,
    // on a non-COMPLETED target, axe-disabled, or with an undeclared scenario are not re-reported.
    private void checkFindingsHaveFailedCheck() {
      List<Finding> findings = scan.findings();
      for (int i = 0; i < findings.size(); i++) {
        Finding f = findings.get(i);
        StateKey key = new StateKey(f.componentId(), f.stateId());
        ManifestState state = declaredStates.get(key);
        if (state == null || !completed(key)) {
          continue;
        }
        if (f.findingType() == FindingType.AXE_RULE && !state.axe()) {
          continue;
        }
        if (f.findingType() == FindingType.KEYBOARD_SCENARIO
            && scenarioOf(state, f.scenarioId()) == null) {
          continue;
        }
        CheckStatus status = checkStatus.getOrDefault(key, Map.of()).get(checkKey(f));
        if (status != CheckStatus.FAILED && status != CheckStatus.PASSED) {
          add(CHECK_FINDING_MISMATCH, "/findings/" + i);
        }
      }
    }

    private static KeyboardScenarioDecl scenarioOf(ManifestState state, String scenarioId) {
      for (KeyboardScenarioDecl s : state.keyboardScenarios()) {
        if (s.scenarioId().equals(scenarioId)) {
          return s;
        }
      }
      return null;
    }
  }

  // Req 4.18 to 4.21: evidence metadata consistency only.
  private static void checkEvidenceMetadata(
      Side side, ScanResult result, Provenance provenance, List<Problem> problems) {
    List<String> files = provenance.evidenceFiles();
    Set<String> fileSet = new HashSet<>();
    for (int i = 0; i < files.size(); i++) {
      if (!fileSet.add(files.get(i))) {
        problems.add(evidence(side, "/provenance/evidenceFiles/" + i));
      }
    }

    List<EvidenceDigest> digests = provenance.evidenceDigests();
    Set<String> digestPaths = new HashSet<>();
    for (int i = 0; i < digests.size(); i++) {
      EvidenceDigest d = digests.get(i);
      String dPath = "/provenance/evidenceDigests/" + i;
      if (!digestPaths.add(d.path())) {
        problems.add(evidence(side, dPath + "/path"));
      } else if (i > 0 && d.path().compareTo(digests.get(i - 1).path()) < 0) {
        problems.add(evidence(side, dPath + "/path"));
      }
      if (!SHA256.matcher(d.sha256()).matches()) {
        problems.add(evidence(side, dPath + "/sha256"));
      }
    }
    // With unique, ascending digest paths, equal path sets imply digest paths == sorted files.
    if (!digestPaths.equals(fileSet)) {
      problems.add(evidence(side, "/provenance/evidenceDigests"));
    }

    List<Finding> findings = result.findings();
    for (int k = 0; k < findings.size(); k++) {
      List<String> refs = findings.get(k).evidenceRefs();
      for (int j = 0; j < refs.size(); j++) {
        if (!fileSet.contains(refs.get(j))) {
          problems.add(evidence(side, "/findings/" + k + "/evidenceRefs/" + j));
        }
      }
    }
    List<WithheldDiagnosis> withheld = provenance.withheldDiagnoses();
    for (int w = 0; w < withheld.size(); w++) {
      List<String> refs = withheld.get(w).evidenceRefs();
      for (int j = 0; j < refs.size(); j++) {
        if (!fileSet.contains(refs.get(j))) {
          problems.add(
              evidence(side, "/provenance/withheldDiagnoses/" + w + "/evidenceRefs/" + j));
        }
      }
    }
  }

  private static Problem evidence(Side side, String field) {
    return new Problem(PROVENANCE_EVIDENCE_INVALID, field, side, null, null, null);
  }
}
