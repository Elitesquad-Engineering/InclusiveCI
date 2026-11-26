package edu.sjsu.inclusiveci.findingevaluation.comparison;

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
 * <p>The factory {@code invalidInput(ExpectedComparison, List<Problem>)} is added with the adapter
 * facade (task 9.2).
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
}
