package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Explainable, deterministic outcome of comparing one BASE/HEAD pair. It contains no pass, fail,
 * block, or policy decision; policy is evaluated later over this result.
 *
 * <p>Trust: provenance is self-reported. The comparator checks that it is canonical and internally
 * consistent, which does not prove the scan executed authentically and does not authenticate the
 * uploader. Evidence bytes are never received, so evidence digests are not recomputed (open decision
 * 10.2).
 *
 * <p>{@link #invalidInput(ExpectedComparison, List)} builds the {@code INVALID_INPUT} result the JSON
 * adapter returns without invoking the engine (Req 3.9, 14.4).
 */
public record ComparisonResult(
    String comparatorVersion,
    String fingerprintVersion,
    ComparisonStatus status,
    ExpectedComparison expected,
    List<Problem> problems,
    List<CoverageEntry> coverage,
    List<ClassifiedFinding> findings,
    SortedMap<Classification, Integer> counts,
    boolean decisionInputsComplete) {

  /** Comparator version (project version). */
  public static final String COMPARATOR_VERSION = "0.1.0";

  /** Fingerprint algorithm version. */
  public static final String FINGERPRINT_VERSION = "fp1";

  public ComparisonResult {
    Objects.requireNonNull(comparatorVersion, "comparatorVersion");
    Objects.requireNonNull(fingerprintVersion, "fingerprintVersion");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(expected, "expected");
    problems = List.copyOf(Objects.requireNonNull(problems, "problems"));
    coverage = List.copyOf(Objects.requireNonNull(coverage, "coverage"));
    findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
    Objects.requireNonNull(counts, "counts");
    TreeMap<Classification, Integer> copy = new TreeMap<>();
    counts.forEach(
        (classification, count) ->
            copy.put(
                Objects.requireNonNull(classification, "counts key"),
                Objects.requireNonNull(count, "counts value")));
    counts = Collections.unmodifiableSortedMap(copy);
  }

  /**
   * The {@code INVALID_INPUT} result (Req 3.5, 3.7, 3.9, 4.23, 14.4): the echoed expected identity,
   * every problem sorted by the problem order (code, field, side, values), no coverage, no
   * classified findings, all six counts 0, and {@code decisionInputsComplete} false.
   *
   * @throws IllegalArgumentException if {@code problems} is empty
   */
  public static ComparisonResult invalidInput(ExpectedComparison expected, List<Problem> problems) {
    Objects.requireNonNull(expected, "expected");
    List<Problem> sorted = new ArrayList<>(Objects.requireNonNull(problems, "problems"));
    if (sorted.isEmpty()) {
      throw new IllegalArgumentException("problems must not be empty");
    }
    sorted.forEach(p -> Objects.requireNonNull(p, "problem"));
    sorted.sort(EvidenceValidator.PROBLEM_ORDER);
    return new ComparisonResult(
        COMPARATOR_VERSION,
        FINGERPRINT_VERSION,
        ComparisonStatus.INVALID_INPUT,
        expected,
        sorted,
        List.of(),
        List.of(),
        ComparisonEngine.counts(List.of()),
        false);
  }
}
