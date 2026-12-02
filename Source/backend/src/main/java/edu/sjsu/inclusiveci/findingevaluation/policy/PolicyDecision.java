package edu.sjsu.inclusiveci.findingevaluation.policy;

import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Result of one policy evaluation (Req 7.1). All components are required; construction rejects
 * {@code null} with a {@link NullPointerException} naming the component.
 *
 * <p>{@code reasons} is copied with {@link List#copyOf} (null elements rejected) and keeps the order
 * given by the evaluator (Req 7.2). {@code severityCounts} is copied into an unmodifiable sorted map
 * (null keys or values rejected); the evaluator always supplies all four severities.
 */
public record PolicyDecision(
    PolicyOutcome outcome,
    String policyId,
    String policyVersion,
    String comparatorVersion,
    String fingerprintVersion,
    ComparisonStatus comparisonStatus,
    ExpectedComparison expected,
    List<PolicyReason> reasons,
    SortedMap<ReasonSeverity, Integer> severityCounts) {

  public PolicyDecision {
    Objects.requireNonNull(outcome, "outcome");
    Objects.requireNonNull(policyId, "policyId");
    Objects.requireNonNull(policyVersion, "policyVersion");
    Objects.requireNonNull(comparatorVersion, "comparatorVersion");
    Objects.requireNonNull(fingerprintVersion, "fingerprintVersion");
    Objects.requireNonNull(comparisonStatus, "comparisonStatus");
    Objects.requireNonNull(expected, "expected");
    Objects.requireNonNull(reasons, "reasons");
    Objects.requireNonNull(severityCounts, "severityCounts");
    reasons = List.copyOf(reasons);
    TreeMap<ReasonSeverity, Integer> counts = new TreeMap<>();
    severityCounts.forEach(
        (k, v) ->
            counts.put(
                Objects.requireNonNull(k, "severityCounts key"),
                Objects.requireNonNull(v, "severityCounts value")));
    severityCounts = Collections.unmodifiableSortedMap(counts);
  }
}
