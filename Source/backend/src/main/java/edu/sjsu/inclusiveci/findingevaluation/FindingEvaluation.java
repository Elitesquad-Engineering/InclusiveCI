package edu.sjsu.inclusiveci.findingevaluation;

import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonAdapter;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ResultJsonWriter;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import edu.sjsu.inclusiveci.findingevaluation.policy.CheckPresentation;
import edu.sjsu.inclusiveci.findingevaluation.policy.CheckPresenter;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyDecision;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyEvaluator;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicySnapshot;
import edu.sjsu.inclusiveci.findingevaluation.policy.json.PolicyDecisionJsonWriter;
import java.util.Objects;

/**
 * Module API of Finding Evaluation: compares one BASE/HEAD pair with the unchanged {@link
 * JsonComparisonAdapter}, evaluates the result with {@link PolicySnapshot#DEFAULT} and renders the
 * Check presentation. Plain Java, stateless apart from the trusted contracts, and thread-safe.
 */
public final class FindingEvaluation {
  private final TrustedContracts contracts;

  public FindingEvaluation(TrustedContracts contracts) {
    this.contracts = Objects.requireNonNull(contracts, "contracts");
  }

  /**
   * Evaluates uploaded evidence against the registered run. The expected comparison is built only
   * from {@code run}. Invalid or mismatching documents produce an INVALID_INPUT or INCOMPATIBLE
   * result (INCONCLUSIVE decision), not an exception.
   *
   * @throws IllegalArgumentException if {@code run} cannot form a valid expected comparison
   * @throws NullPointerException if {@code run} is null
   */
  public EvaluatedComparison evaluate(
      RegisteredComparison run,
      byte[] baseScan,
      byte[] baseProvenance,
      byte[] headScan,
      byte[] headProvenance) {
    ExpectedComparison expected = expected(Objects.requireNonNull(run, "run"));
    ComparisonResult result =
        new JsonComparisonAdapter()
            .compare(
                expected,
                new SideDocuments(baseScan, baseProvenance),
                new SideDocuments(headScan, headProvenance),
                contracts.manifestBytes(),
                contracts.schemas());
    PolicyDecision decision = PolicyEvaluator.evaluate(result, PolicySnapshot.DEFAULT);
    CheckPresentation check = CheckPresenter.present(decision);
    return new EvaluatedComparison(
        result.status().name(),
        decision.outcome().name(),
        ResultJsonWriter.write(result),
        PolicyDecisionJsonWriter.write(decision),
        check.status(),
        check.conclusion(),
        check.title(),
        check.summary());
  }

  /**
   * Checks that {@code run} forms a valid expected comparison, using exactly the rules {@link
   * #evaluate} applies. Run registration calls this before storing a run.
   *
   * @throws IllegalArgumentException naming the first invalid field (never its value for formatted
   *     fields)
   * @throws NullPointerException if {@code run} is null
   */
  public static void validate(RegisteredComparison run) {
    expected(Objects.requireNonNull(run, "run"));
  }

  private static ExpectedComparison expected(RegisteredComparison run) {
    try {
      return new ExpectedComparison(
          run.repositoryId(),
          run.pullRequestNumber(),
          run.runId(),
          run.attempt(),
          baseSelection(Objects.requireNonNull(run.baseSelection(), "baseSelection")),
          run.baseSha(),
          run.headSha(),
          run.manifestSha256(),
          run.configurationHash(),
          run.scannerRevision());
    } catch (NullPointerException e) {
      throw new IllegalArgumentException("registered comparison is incomplete: " + e.getMessage(), e);
    }
  }

  private static BaseSelection baseSelection(String name) {
    for (BaseSelection s : BaseSelection.values()) {
      if (s.name().equals(name)) return s;
    }
    throw new IllegalArgumentException(
        "baseSelection: must be one of TARGET_BRANCH_TIP, MERGE_BASE, ACCEPTED_BASELINE");
  }
}
