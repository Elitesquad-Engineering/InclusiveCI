package edu.sjsu.inclusiveci.scanorchestration;

import edu.sjsu.inclusiveci.findingevaluation.RegisteredComparison;

/**
 * The trusted values an operator registers for one comparison run (Req 3.2). Registration is the
 * only source of a run's expected comparison; uploaded documents never change these values.
 */
record RunRegistration(
    long repositoryId,
    String repositoryFullName,
    long installationId,
    int pullRequestNumber,
    String runId,
    int attempt,
    String baseSelection,
    String baseSha,
    String headSha,
    String manifestSha256,
    String configurationHash,
    String scannerRevision) {

  RegisteredComparison toRegisteredComparison() {
    return new RegisteredComparison(
        repositoryId,
        pullRequestNumber,
        runId,
        attempt,
        baseSelection,
        baseSha,
        headSha,
        manifestSha256,
        configurationHash,
        scannerRevision);
  }
}
