package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Coverage per manifest state (Req 8.1 to 8.3). Pure.
 *
 * <p>One {@link CoverageEntry} per Trusted_Manifest state, sorted by componentId then stateId. A
 * state is comparable only if, on both sides, its target is {@code COMPLETED} and every
 * Required_Check (one {@code AXE} check when {@code axe} is true, one {@code KEYBOARD_SCENARIO}
 * check per declared scenario) is present with status {@code PASSED} or {@code FAILED}. The
 * evidence validator already guarantees this for {@code COMPLETED} targets; the analyzer re-checks
 * it defensively so that a malformed {@code COMPLETED} target can never be treated as comparable.
 * Findings are never consulted.
 *
 * <p>For a non-comparable state, {@code affectedChecks} lists, per side, each Required_Check whose
 * status is {@code ERROR} or {@code NOT_RUN} (with the check's error code) and each Required_Check
 * absent from the target ({@code MISSING}), sorted by side, checkType, scenarioId (absent first).
 * Comparable states have no affected checks.
 *
 * <p>Each side must have exactly one target record per manifest state (validator invariants
 * COVERAGE_MISSING_TARGET and COVERAGE_DUPLICATE_TARGET); otherwise the analyzer throws {@link
 * IllegalArgumentException}, because a coverage entry cannot represent an absent target status.
 */
final class CoverageAnalyzer {

  static final Comparator<CoverageEntry> ENTRY_ORDER =
      Comparator.comparing(CoverageEntry::componentId).thenComparing(CoverageEntry::stateId);

  static final Comparator<AffectedCheck> AFFECTED_ORDER =
      Comparator.comparing(AffectedCheck::side)
          .thenComparing(AffectedCheck::checkType)
          .thenComparing(
              AffectedCheck::scenarioId, Comparator.nullsFirst(Comparator.naturalOrder()));

  private CoverageAnalyzer() {}

  static List<CoverageEntry> analyze(
      TrustedManifest manifest, ValidatedSideEvidence base, ValidatedSideEvidence head) {
    Objects.requireNonNull(manifest, "manifest");
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(head, "head");
    List<CoverageEntry> entries = new ArrayList<>();
    for (ManifestComponent component : manifest.components()) {
      for (ManifestState state : component.states()) {
        entries.add(entry(component.componentId(), state, base.result(), head.result()));
      }
    }
    entries.sort(ENTRY_ORDER);
    return List.copyOf(entries);
  }

  private static CoverageEntry entry(
      String componentId, ManifestState state, ScanResult base, ScanResult head) {
    TargetExecution b = targetOf(base, Side.BASE, componentId, state.stateId());
    TargetExecution h = targetOf(head, Side.HEAD, componentId, state.stateId());
    List<RequiredCheck> required = requiredChecks(state);
    List<AffectedCheck> affected = new ArrayList<>();
    boolean baseOk = sideComplete(b, required, Side.BASE, affected);
    boolean headOk = sideComplete(h, required, Side.HEAD, affected);
    boolean comparable = baseOk && headOk;
    affected.sort(AFFECTED_ORDER);
    return new CoverageEntry(
        componentId,
        state.stateId(),
        comparable,
        b.status(),
        h.status(),
        errorCode(b.error()),
        errorCode(h.error()),
        comparable ? List.of() : affected);
  }

  /**
   * True iff the target is {@code COMPLETED} and every required check is present and terminal.
   * Adds an {@link AffectedCheck} for every required check that is {@code ERROR}, {@code NOT_RUN},
   * or missing.
   */
  private static boolean sideComplete(
      TargetExecution target, List<RequiredCheck> required, Side side, List<AffectedCheck> out) {
    boolean ok = target.status() == TargetStatus.COMPLETED;
    for (RequiredCheck rc : required) {
      Check check = findCheck(target, rc);
      if (check == null) {
        out.add(new AffectedCheck(side, rc.type(), rc.scenarioId(), AffectedCheck.MISSING, null));
        ok = false;
      } else if (check.status() == CheckStatus.ERROR || check.status() == CheckStatus.NOT_RUN) {
        out.add(
            new AffectedCheck(
                side, rc.type(), rc.scenarioId(), check.status().name(), errorCode(check.error())));
        ok = false;
      }
    }
    return ok;
  }

  private record RequiredCheck(CheckType type, String scenarioId) {}

  private static List<RequiredCheck> requiredChecks(ManifestState state) {
    List<RequiredCheck> out = new ArrayList<>();
    if (state.axe()) {
      out.add(new RequiredCheck(CheckType.AXE, null));
    }
    for (KeyboardScenarioDecl s : state.keyboardScenarios()) {
      out.add(new RequiredCheck(CheckType.KEYBOARD_SCENARIO, s.scenarioId()));
    }
    return out;
  }

  /** First check with the required key; duplicates are rejected earlier by CHECK_DUPLICATE. */
  private static Check findCheck(TargetExecution target, RequiredCheck rc) {
    for (Check c : target.checks()) {
      if (c.checkType() == rc.type()
          && (rc.type() == CheckType.AXE || Objects.equals(c.scenarioId(), rc.scenarioId()))) {
        return c;
      }
    }
    return null;
  }

  private static TargetExecution targetOf(
      ScanResult result, Side side, String componentId, String stateId) {
    TargetExecution found = null;
    for (TargetExecution t : result.targets()) {
      if (t.componentId().equals(componentId) && t.stateId().equals(stateId)) {
        if (found != null) {
          throw new IllegalArgumentException(
              side + ": duplicate target " + componentId + "/" + stateId);
        }
        found = t;
      }
    }
    if (found == null) {
      throw new IllegalArgumentException(side + ": no target " + componentId + "/" + stateId);
    }
    return found;
  }

  private static String errorCode(ExecutionError error) {
    return error == null ? null : error.code();
  }
}
