package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Pure base-head comparison (Req 1, 5.4, 8.5, 14, 15.1). Stateless: the result depends only on the
 * {@link ComparisonRequest}; no I/O, JSON, clock, or randomness.
 *
 * <p>Status precedence: {@code INVALID_INPUT} &gt; {@code INCOMPATIBLE} &gt; {@code
 * COMPARABLE_INCOMPLETE} &gt; {@code COMPARABLE_COMPLETE}. The engine never produces {@code
 * INVALID_INPUT}: it only receives {@link ValidatedSideEvidence}, and invalid input is reported by
 * the JSON adapter without invoking the engine.
 *
 * <ol>
 *   <li>{@link CompatibilityChecker}: any problem gives {@code INCOMPATIBLE} with every problem,
 *       empty coverage, zero classified findings, every count 0, and {@code decisionInputsComplete}
 *       false.
 *   <li>Otherwise {@link CoverageAnalyzer} then {@link Classifier}. Any non-comparable state gives
 *       {@code COMPARABLE_INCOMPLETE}, else {@code COMPARABLE_COMPLETE}.
 *   <li>Counts cover all six classifications, zeros included. {@code decisionInputsComplete} is
 *       true only for {@code COMPARABLE_COMPLETE} with zero {@code AMBIGUOUS}, {@code UNMAPPED},
 *       and {@code UNVERIFIED}.
 * </ol>
 *
 * <p>The class is not final and has a public constructor so the adapter facade can accept an
 * engine instance (task 9.2).
 */
public class ComparisonEngine {

  public ComparisonEngine() {}

  public ComparisonResult compare(ComparisonRequest request) {
    Objects.requireNonNull(request, "request");
    ExpectedComparison expected = request.expected();

    List<Problem> problems =
        CompatibilityChecker.check(expected, request.base(), request.head(), request.manifest());
    if (!problems.isEmpty()) {
      List<Problem> sorted = new ArrayList<>(problems);
      sorted.sort(EvidenceValidator.PROBLEM_ORDER);
      return new ComparisonResult(
          ComparisonResult.COMPARATOR_VERSION,
          ComparisonResult.FINGERPRINT_VERSION,
          ComparisonStatus.INCOMPATIBLE,
          expected,
          sorted,
          List.of(),
          List.of(),
          counts(List.of()),
          false);
    }

    List<CoverageEntry> coverage =
        CoverageAnalyzer.analyze(request.manifest(), request.base(), request.head());
    List<ClassifiedFinding> findings = Classifier.classify(coverage, request.base(), request.head());

    boolean anyGap = coverage.stream().anyMatch(e -> !e.comparable());
    ComparisonStatus status =
        anyGap ? ComparisonStatus.COMPARABLE_INCOMPLETE : ComparisonStatus.COMPARABLE_COMPLETE;
    SortedMap<Classification, Integer> counts = counts(findings);
    boolean decisionInputsComplete =
        status == ComparisonStatus.COMPARABLE_COMPLETE
            && counts.get(Classification.AMBIGUOUS) == 0
            && counts.get(Classification.UNMAPPED) == 0
            && counts.get(Classification.UNVERIFIED) == 0;

    List<CoverageEntry> sortedCoverage = new ArrayList<>(coverage);
    sortedCoverage.sort(CoverageAnalyzer.ENTRY_ORDER);
    List<ClassifiedFinding> sortedFindings = new ArrayList<>(findings);
    sortedFindings.sort(Classifier.ORDER);

    return new ComparisonResult(
        ComparisonResult.COMPARATOR_VERSION,
        ComparisonResult.FINGERPRINT_VERSION,
        status,
        expected,
        List.of(),
        sortedCoverage,
        sortedFindings,
        counts,
        decisionInputsComplete);
  }

  /** Count per classification, every classification present (zeros included). */
  static SortedMap<Classification, Integer> counts(List<ClassifiedFinding> findings) {
    EnumMap<Classification, Integer> map = new EnumMap<>(Classification.class);
    for (Classification c : Classification.values()) {
      map.put(c, 0);
    }
    for (ClassifiedFinding f : findings) {
      map.merge(f.classification(), 1, Integer::sum);
    }
    return new TreeMap<>(map);
  }
}
