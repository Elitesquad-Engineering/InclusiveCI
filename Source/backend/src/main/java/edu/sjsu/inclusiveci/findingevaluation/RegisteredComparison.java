package edu.sjsu.inclusiveci.findingevaluation;

/**
 * The trusted identity of one registered comparison run, as stored by run registration. It is the
 * only source of the {@code ExpectedComparison} used for evaluation; uploaded documents never define
 * it (durable-integration Req 4.6). Values are validated when {@link FindingEvaluation#evaluate} builds
 * the expected comparison, not here.
 *
 * @param repositoryId immutable GitHub repository ID
 * @param pullRequestNumber pull request number
 * @param runId logical comparison run UUID
 * @param attempt retry attempt
 * @param baseSelection {@code TARGET_BRANCH_TIP}, {@code MERGE_BASE} or {@code ACCEPTED_BASELINE}
 * @param baseSha commit SHA of BASE
 * @param headSha commit SHA of HEAD
 * @param manifestSha256 sha256 of the trusted manifest bytes
 * @param configurationHash sha256 of the effective configuration
 * @param scannerRevision commit SHA of the trusted scanner
 */
public record RegisteredComparison(
    long repositoryId,
    int pullRequestNumber,
    String runId,
    int attempt,
    String baseSelection,
    String baseSha,
    String headSha,
    String manifestSha256,
    String configurationHash,
    String scannerRevision) {}
