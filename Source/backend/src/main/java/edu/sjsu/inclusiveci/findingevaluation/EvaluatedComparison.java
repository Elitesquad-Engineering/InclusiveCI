package edu.sjsu.inclusiveci.findingevaluation;

import java.util.Arrays;
import java.util.Objects;

/**
 * The stored outcome of one evaluation: the comparator's result JSON, the policy decision JSON and
 * the Check presentation. Byte arrays are copied on construction and on access.
 *
 * @param comparisonStatus {@code ComparisonStatus} name
 * @param outcome {@code PolicyOutcome} name
 * @param comparisonJson bytes written by the comparator's {@code ResultJsonWriter}
 * @param decisionJson bytes written by {@code PolicyDecisionJsonWriter}
 * @param checkStatus Check status, always {@code completed}
 * @param checkConclusion {@code success} or {@code failure}
 * @param checkTitle Check output title
 * @param checkSummary Check output summary (Markdown)
 */
public record EvaluatedComparison(
    String comparisonStatus,
    String outcome,
    byte[] comparisonJson,
    byte[] decisionJson,
    String checkStatus,
    String checkConclusion,
    String checkTitle,
    String checkSummary) {

  public EvaluatedComparison {
    Objects.requireNonNull(comparisonStatus, "comparisonStatus");
    Objects.requireNonNull(outcome, "outcome");
    comparisonJson = Objects.requireNonNull(comparisonJson, "comparisonJson").clone();
    decisionJson = Objects.requireNonNull(decisionJson, "decisionJson").clone();
    Objects.requireNonNull(checkStatus, "checkStatus");
    Objects.requireNonNull(checkConclusion, "checkConclusion");
    Objects.requireNonNull(checkTitle, "checkTitle");
    Objects.requireNonNull(checkSummary, "checkSummary");
  }

  @Override
  public byte[] comparisonJson() {
    return comparisonJson.clone();
  }

  @Override
  public byte[] decisionJson() {
    return decisionJson.clone();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof EvaluatedComparison other
        && comparisonStatus.equals(other.comparisonStatus)
        && outcome.equals(other.outcome)
        && Arrays.equals(comparisonJson, other.comparisonJson)
        && Arrays.equals(decisionJson, other.decisionJson)
        && checkStatus.equals(other.checkStatus)
        && checkConclusion.equals(other.checkConclusion)
        && checkTitle.equals(other.checkTitle)
        && checkSummary.equals(other.checkSummary);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
            comparisonStatus, outcome, checkStatus, checkConclusion, checkTitle, checkSummary)
        * 31
        + 31 * Arrays.hashCode(comparisonJson)
        + Arrays.hashCode(decisionJson);
  }

  /** Statuses and sizes only; never the JSON or the summary text. */
  @Override
  public String toString() {
    return "EvaluatedComparison[comparisonStatus="
        + comparisonStatus
        + ", outcome="
        + outcome
        + ", comparisonJson="
        + comparisonJson.length
        + " bytes, decisionJson="
        + decisionJson.length
        + " bytes, checkStatus="
        + checkStatus
        + ", checkConclusion="
        + checkConclusion
        + "]";
  }
}
