package edu.sjsu.inclusiveci.findingevaluation;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R0;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R1;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R2;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_A;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_B;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.SCANNER_REVISION;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ContractFiles;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ResultJsonWriter;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import edu.sjsu.inclusiveci.findingevaluation.policy.CheckPresentation;
import edu.sjsu.inclusiveci.findingevaluation.policy.CheckPresenter;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyDecision;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyEvaluator;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicySnapshot;
import edu.sjsu.inclusiveci.findingevaluation.policy.json.PolicyDecisionJsonWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The Finding Evaluation facade on the real T14 evidence (durable-integration Req 1.2, 1.3, 4.6). */
class FindingEvaluationTest {
  private static final String MANIFEST_SHA256 =
      "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";
  private static final String CONFIGURATION_HASH =
      "a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd";

  private static final TrustedContracts CONTRACTS = TrustedContracts.load(ContractFiles.dir());
  private static final FindingEvaluation FACADE = new FindingEvaluation(CONTRACTS);

  private static RegisteredComparison run(String runId, String baseSha, String headSha) {
    return new RegisteredComparison(
        1L, 1, runId, 1, "MERGE_BASE", baseSha, headSha, MANIFEST_SHA256, CONFIGURATION_HASH,
        SCANNER_REVISION);
  }

  private static EvaluatedComparison evaluate(RegisteredComparison run, String baseDir, String headDir) {
    SideDocuments base = JsonComparisonRealEvidenceT14Test.side(baseDir);
    SideDocuments head = JsonComparisonRealEvidenceT14Test.side(headDir);
    return FACADE.evaluate(run, base.result(), base.provenance(), head.result(), head.provenance());
  }

  /** The facade's output equals the comparator and policy writers' output for the same result. */
  private static void assertMatchesWriters(EvaluatedComparison actual, ComparisonResult result) {
    PolicyDecision decision = PolicyEvaluator.evaluate(result, PolicySnapshot.DEFAULT);
    CheckPresentation check = CheckPresenter.present(decision);
    assertEquals(result.status().name(), actual.comparisonStatus());
    assertEquals(decision.outcome().name(), actual.outcome());
    assertArrayEquals(ResultJsonWriter.write(result), actual.comparisonJson());
    assertArrayEquals(PolicyDecisionJsonWriter.write(decision), actual.decisionJson());
    assertEquals(check.status(), actual.checkStatus());
    assertEquals(check.conclusion(), actual.checkConclusion());
    assertEquals(check.title(), actual.checkTitle());
    assertEquals(check.summary(), actual.checkSummary());
  }

  @Test
  void manifestSha256MatchesThePinnedContract() {
    assertEquals(MANIFEST_SHA256, CONTRACTS.manifestSha256());
  }

  @Test
  void runA_blocksWithFailureAndHeadShaFromTheRegisteredRun() {
    EvaluatedComparison e = evaluate(run(RUN_A, R0, R1), "A-base", "A-head");

    assertEquals("COMPARABLE_COMPLETE", e.comparisonStatus());
    assertEquals("BLOCK", e.outcome());
    assertEquals(CheckPresenter.STATUS_COMPLETED, e.checkStatus());
    assertEquals(CheckPresenter.CONCLUSION_FAILURE, e.checkConclusion());
    String decision = new String(e.decisionJson(), StandardCharsets.UTF_8);
    assertTrue(decision.contains("\"headSha\":\"" + R1 + "\""), decision);
    assertTrue(decision.contains("\"baseSha\":\"" + R0 + "\""), decision);
    assertMatchesWriters(e, JsonComparisonRealEvidenceT14Test.runA());
  }

  @Test
  void runA_isDeterministic() {
    assertEquals(
        evaluate(run(RUN_A, R0, R1), "A-base", "A-head"),
        evaluate(run(RUN_A, R0, R1), "A-base", "A-head"));
  }

  @Test
  void runB_missingTargetIsInconclusiveFailure() {
    EvaluatedComparison e = evaluate(run(RUN_B, R1, R2), "B-base", "B-head");

    assertEquals("COMPARABLE_INCOMPLETE", e.comparisonStatus());
    assertEquals("INCONCLUSIVE", e.outcome());
    assertEquals(CheckPresenter.CONCLUSION_FAILURE, e.checkConclusion());
    assertMatchesWriters(e, JsonComparisonRealEvidenceT14Test.runB());
  }

  @Test
  void mixedRunEvidenceIsIncompatibleAndInconclusive() {
    EvaluatedComparison e = evaluate(run(RUN_A, R0, R1), "A-base", "B-head");

    assertEquals("INCOMPATIBLE", e.comparisonStatus());
    assertEquals("INCONCLUSIVE", e.outcome());
    assertEquals(CheckPresenter.CONCLUSION_FAILURE, e.checkConclusion());
  }

  @Test
  void absentDocumentsAreInvalidInputNotAnException() {
    EvaluatedComparison e = FACADE.evaluate(run(RUN_A, R0, R1), null, null, null, null);

    assertEquals("INVALID_INPUT", e.comparisonStatus());
    assertEquals("INCONCLUSIVE", e.outcome());
    assertEquals(CheckPresenter.CONCLUSION_FAILURE, e.checkConclusion());
  }

  @Test
  void malformedRegisteredRunIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FACADE.evaluate(run("not-a-uuid", R0, R1), new byte[0], new byte[0], new byte[0], new byte[0]));
    RegisteredComparison badSelection =
        new RegisteredComparison(
            1L, 1, RUN_A, 1, "LATEST", R0, R1, MANIFEST_SHA256, CONFIGURATION_HASH,
            SCANNER_REVISION);
    assertThrows(
        IllegalArgumentException.class,
        () -> FACADE.evaluate(badSelection, new byte[0], new byte[0], new byte[0], new byte[0]));
    RegisteredComparison nullSha =
        new RegisteredComparison(
            1L, 1, RUN_A, 1, "MERGE_BASE", R0, null, MANIFEST_SHA256, CONFIGURATION_HASH,
            SCANNER_REVISION);
    assertThrows(
        IllegalArgumentException.class,
        () -> FACADE.evaluate(nullSha, new byte[0], new byte[0], new byte[0], new byte[0]));
  }

  @Test
  void validateAppliesTheExpectedComparisonRulesAndNamesTheField() {
    FindingEvaluation.validate(run(RUN_A, R0, R1));
    IllegalArgumentException sha =
        assertThrows(IllegalArgumentException.class, () -> FindingEvaluation.validate(run(RUN_A, R0, "ABC")));
    assertTrue(sha.getMessage().startsWith("headSha:"), sha.getMessage());
    assertTrue(!sha.getMessage().contains("ABC"), sha.getMessage());
    RegisteredComparison badSelection =
        new RegisteredComparison(
            1L, 1, RUN_A, 1, "LATEST", R0, R1, MANIFEST_SHA256, CONFIGURATION_HASH, SCANNER_REVISION);
    IllegalArgumentException sel =
        assertThrows(IllegalArgumentException.class, () -> FindingEvaluation.validate(badSelection));
    assertTrue(sel.getMessage().startsWith("baseSelection:"), sel.getMessage());
  }

  @Test
  void loadingFromADirectoryWithoutContractsFails() {
    Path missing = ContractFiles.dir().resolve("does-not-exist");
    assertThrows(UncheckedIOException.class, () -> TrustedContracts.load(missing));
  }

  @Test
  void evaluatedComparisonCopiesItsBytes() {
    byte[] json = {1, 2, 3};
    EvaluatedComparison e =
        new EvaluatedComparison("S", "O", json, json, "completed", "failure", "t", "s");
    json[0] = 9;
    assertEquals(1, e.comparisonJson()[0]);
    e.decisionJson()[0] = 9;
    assertEquals(1, e.decisionJson()[0]);
  }
}
