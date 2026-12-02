package edu.sjsu.inclusiveci.findingevaluation.policy;

import edu.sjsu.inclusiveci.findingevaluation.comparison.AffectedCheck;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Pure policy evaluation of one {@link ComparisonResult} under one {@link PolicySnapshot} (design,
 * "Evaluation algorithm"). The evaluator reads only fields the comparator already produced; it
 * never re-runs validation, compatibility, coverage analysis or classification, and never modifies
 * the result (Req 1.1, 1.2).
 *
 * <p>Fail closed: an unsupported version or an internally inconsistent result yields {@code
 * INCONCLUSIVE} with a single reason, and any {@code INCONCLUSIVE} reason makes the outcome {@code
 * INCONCLUSIVE} (Req 3, 6). For a non-null result and policy this method does not throw.
 */
public final class PolicyEvaluator {

  /** Reason order of Req 7.2: severity rank, then identity fields with absent values first. */
  static final Comparator<PolicyReason> REASON_ORDER =
      Comparator.comparing(PolicyReason::severity)
          .thenComparing(PolicyReason::code)
          .thenComparing(nullsFirst(PolicyReason::componentId))
          .thenComparing(nullsFirst(PolicyReason::stateId))
          .thenComparing(nullsFirst(PolicyReason::ruleId))
          .thenComparing(nullsFirst(PolicyReason::scenarioId))
          .thenComparing(nullsFirst(PolicyReason::stableTargetId))
          .thenComparing(nullsFirst(PolicyReason::fingerprint))
          .thenComparing(nullsFirst(PolicyReason::problemCode))
          .thenComparing(nullsFirst(PolicyReason::problemField))
          .thenComparing(nullsFirst(PolicyReason::side))
          // Tie-breakers beyond Req 7.2 so that distinct reasons never compare equal; they keep the
          // order total and therefore independent of input order (Req 7.3).
          .thenComparing(nullsFirst(PolicyReason::classification))
          .thenComparing(nullsFirst(PolicyReason::findingType))
          .thenComparing(nullsFirst(PolicyReason::impact))
          .thenComparing(nullsFirst(PolicyReason::impactChange))
          .thenComparing(nullsFirst(PolicyReason::baseStatus))
          .thenComparing(nullsFirst(PolicyReason::headStatus))
          .thenComparing(nullsFirst(PolicyReason::baseErrorCode))
          .thenComparing(nullsFirst(PolicyReason::headErrorCode));

  private PolicyEvaluator() {}

  /**
   * Evaluates {@code result} under {@code policy}.
   *
   * @throws NullPointerException if {@code result} or {@code policy} is null
   * @throws IllegalStateException if the PASS invariant is violated (programming error; unreachable)
   */
  public static PolicyDecision evaluate(ComparisonResult result, PolicySnapshot policy) {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(policy, "policy");

    // Step 1: version.
    if (!ComparisonResult.COMPARATOR_VERSION.equals(result.comparatorVersion())
        || !ComparisonResult.FINGERPRINT_VERSION.equals(result.fingerprintVersion())) {
      return decision(result, policy, List.of(bare(ReasonCode.RESULT_UNSUPPORTED_VERSION)));
    }

    // Step 2: result-level consistency.
    if (!isConsistent(result)) {
      return decision(result, policy, List.of(bare(ReasonCode.RESULT_INCONSISTENT)));
    }

    // Step 3: reasons.
    List<PolicyReason> reasons = new ArrayList<>();
    String problemReasonCode =
        switch (result.status()) {
          case INVALID_INPUT -> ReasonCode.COMPARISON_INVALID_INPUT;
          case INCOMPATIBLE -> ReasonCode.COMPARISON_INCOMPATIBLE;
          case COMPARABLE_COMPLETE, COMPARABLE_INCOMPLETE -> null;
        };
    if (problemReasonCode != null) {
      for (Problem problem : result.problems()) {
        reasons.add(problemReason(problemReasonCode, problem));
      }
    }
    for (CoverageEntry entry : result.coverage()) {
      if (!entry.comparable()) {
        reasons.add(coverageReason(entry));
      }
    }
    for (ClassifiedFinding finding : result.findings()) {
      addFindingReasons(finding, policy, reasons);
    }

    // Steps 4 and 5: sort, count, outcome (in decision()).
    PolicyDecision decision = decision(result, policy, reasons);
    if (decision.outcome() == PolicyOutcome.PASS
        && (result.status() != ComparisonStatus.COMPARABLE_COMPLETE
            || !result.decisionInputsComplete())) {
      throw new IllegalStateException("PASS for a result that is not complete and comparable");
    }
    return decision;
  }

  // ---------------------------------------------------------------- consistency (Req 3.2)

  private static boolean isConsistent(ComparisonResult result) {
    SortedMap<Classification, Integer> counts = result.counts();
    for (Classification classification : Classification.values()) {
      if (!counts.containsKey(classification)) {
        return false;
      }
    }
    Map<Classification, Integer> actual = new EnumMap<>(Classification.class);
    for (Classification classification : Classification.values()) {
      actual.put(classification, 0);
    }
    for (ClassifiedFinding finding : result.findings()) {
      actual.merge(finding.classification(), 1, Integer::sum);
    }
    for (Classification classification : Classification.values()) {
      if (!counts.get(classification).equals(actual.get(classification))) {
        return false;
      }
    }
    boolean expectedComplete =
        result.status() == ComparisonStatus.COMPARABLE_COMPLETE
            && actual.get(Classification.AMBIGUOUS)
                    + actual.get(Classification.UNMAPPED)
                    + actual.get(Classification.UNVERIFIED)
                == 0;
    if (result.decisionInputsComplete() != expectedComplete) {
      return false;
    }
    boolean anyNonComparable = result.coverage().stream().anyMatch(e -> !e.comparable());
    return switch (result.status()) {
      case INVALID_INPUT, INCOMPATIBLE ->
          result.findings().isEmpty() && result.coverage().isEmpty() && !result.problems().isEmpty();
      case COMPARABLE_COMPLETE -> result.problems().isEmpty() && !anyNonComparable;
      case COMPARABLE_INCOMPLETE -> result.problems().isEmpty() && anyNonComparable;
    };
  }

  // ---------------------------------------------------------------- reason builders

  private static PolicyReason bare(String code) {
    return new PolicyReason(
        code,
        ReasonSeverity.INCONCLUSIVE,
        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
        null, null);
  }

  /** Copies only the problem's code, field and side; problem values are dropped (Req 5.4). */
  private static PolicyReason problemReason(String code, Problem problem) {
    return new PolicyReason(
        code,
        ReasonSeverity.INCONCLUSIVE,
        null, null, null, null, null, null, null, null, null, null,
        problem.code(),
        problem.field(),
        problem.side(),
        null, null, null, null);
  }

  /** Coverage-gap cause per Req 5.3 (decision P8). */
  private static PolicyReason coverageReason(CoverageEntry entry) {
    TargetStatus base = entry.baseStatus();
    TargetStatus head = entry.headStatus();
    String code;
    if (base == TargetStatus.EXECUTION_ERROR
        || head == TargetStatus.EXECUTION_ERROR
        || entry.affectedChecks().stream().anyMatch(c -> AffectedCheck.ERROR.equals(c.status()))) {
      code = ReasonCode.COVERAGE_EXECUTION_ERROR;
    } else if (base == TargetStatus.TARGET_MISSING || head == TargetStatus.TARGET_MISSING) {
      code = ReasonCode.COVERAGE_TARGET_MISSING;
    } else if (base == TargetStatus.NOT_RUN || head == TargetStatus.NOT_RUN) {
      code = ReasonCode.COVERAGE_NOT_RUN;
    } else {
      code = ReasonCode.COVERAGE_GAP;
    }
    return new PolicyReason(
        code,
        ReasonSeverity.INCONCLUSIVE,
        null, null,
        entry.componentId(),
        entry.stateId(),
        null, null, null, null, null, null, null, null, null,
        base,
        head,
        entry.baseErrorCode(),
        entry.headErrorCode());
  }

  /** Decision table of the design for one finding. */
  private static void addFindingReasons(
      ClassifiedFinding finding, PolicySnapshot policy, List<PolicyReason> out) {
    switch (finding.classification()) {
      case NEW -> {
        Impact head = finding.headImpact();
        if (finding.findingType() == FindingType.KEYBOARD_SCENARIO) {
          out.add(findingReason(ReasonCode.NEW_KEYBOARD_FAILURE, ReasonSeverity.BLOCKING, finding, head));
        } else if (isBlockingAxeImpact(head, policy)) {
          out.add(
              findingReason(ReasonCode.NEW_AXE_BLOCKING_IMPACT, ReasonSeverity.BLOCKING, finding, head));
        } else {
          out.add(
              findingReason(
                  ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, ReasonSeverity.WARNING, finding, head));
        }
      }
      case EXISTING -> {
        Impact head = finding.headImpact();
        out.add(findingReason(ReasonCode.EXISTING_FINDING, ReasonSeverity.INFO, finding, head));
        if (finding.impactChange() == ImpactChange.WORSENED) {
          out.add(
              findingReason(ReasonCode.EXISTING_IMPACT_WORSENED, ReasonSeverity.WARNING, finding, head));
        }
      }
      case RESOLVED ->
          out.add(
              findingReason(
                  ReasonCode.RESOLVED_FINDING, ReasonSeverity.INFO, finding, finding.baseImpact()));
      case AMBIGUOUS ->
          out.add(
              findingReason(ReasonCode.FINDING_AMBIGUOUS, ReasonSeverity.INCONCLUSIVE, finding, null));
      case UNMAPPED ->
          out.add(
              findingReason(ReasonCode.FINDING_UNMAPPED, ReasonSeverity.INCONCLUSIVE, finding, null));
      case UNVERIFIED ->
          out.add(
              findingReason(ReasonCode.FINDING_UNVERIFIED, ReasonSeverity.INCONCLUSIVE, finding, null));
    }
  }

  /**
   * A NEW axe head impact blocks when it is in the policy set. An absent head impact is treated as
   * {@link Impact#UNKNOWN} for this test (fail closed); the reason still records the absent value.
   */
  private static boolean isBlockingAxeImpact(Impact head, PolicySnapshot policy) {
    return policy.blockingAxeImpacts().contains(head == null ? Impact.UNKNOWN : head);
  }

  /**
   * Copies only enum values, manifest IDs and the fingerprint; never selector, occurrence, counts
   * or evidence references (Req 7.5).
   */
  private static PolicyReason findingReason(
      String code, ReasonSeverity severity, ClassifiedFinding finding, Impact impact) {
    return new PolicyReason(
        code,
        severity,
        finding.classification(),
        finding.findingType(),
        finding.componentId(),
        finding.stateId(),
        finding.ruleId(),
        finding.scenarioId(),
        finding.stableTargetId(),
        finding.fingerprint(),
        impact,
        finding.impactChange(),
        null,
        null,
        finding.side(),
        null, null, null, null);
  }

  // ---------------------------------------------------------------- order, count, outcome

  private static PolicyDecision decision(
      ComparisonResult result, PolicySnapshot policy, List<PolicyReason> reasons) {
    List<PolicyReason> sorted = new ArrayList<>(reasons);
    sorted.sort(REASON_ORDER);
    SortedMap<ReasonSeverity, Integer> counts = new TreeMap<>();
    for (ReasonSeverity severity : ReasonSeverity.values()) {
      counts.put(severity, 0);
    }
    for (PolicyReason reason : sorted) {
      counts.merge(reason.severity(), 1, Integer::sum);
    }
    PolicyOutcome outcome;
    if (counts.get(ReasonSeverity.INCONCLUSIVE) > 0) {
      outcome = PolicyOutcome.INCONCLUSIVE;
    } else if (counts.get(ReasonSeverity.BLOCKING) > 0) {
      outcome = PolicyOutcome.BLOCK;
    } else {
      outcome = PolicyOutcome.PASS;
    }
    return new PolicyDecision(
        outcome,
        policy.policyId(),
        policy.policyVersion(),
        result.comparatorVersion(),
        result.fingerprintVersion(),
        result.status(),
        result.expected(),
        sorted,
        counts);
  }

  private static <T, U extends Comparable<? super U>> Comparator<T> nullsFirst(
      Function<T, U> key) {
    return Comparator.comparing(key, Comparator.nullsFirst(Comparator.naturalOrder()));
  }
}
