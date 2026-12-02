package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Run identity supplied by trusted orchestration (run registration), never read from uploaded results.
 *
 * <p>Construction rejects {@code null} components with a {@link NullPointerException} naming the
 * component, and malformed values with an {@link IllegalArgumentException} naming the field (Req 2.3).
 *
 * <p><b>runId rule.</b> Trusted run registration uses the 36-character hyphenated 8-4-4-4-12 UUID
 * form with case-insensitive hexadecimal digits. This is narrower than the contract's Ajv
 * {@code format: uuid}, which also accepts a {@code urn:uuid:} prefix; such values are rejected here.
 * Values are not normalized: no case folding and no prefix stripping, so {@code runId} is compared
 * exactly as supplied.
 *
 * @param repositoryId immutable GitHub repository ID, at least 1
 * @param pullRequestNumber pull request number, at least 1
 * @param runId logical comparison run, a 36-character 8-4-4-4-12 hyphenated UUID (see above)
 * @param attempt retry attempt, 1 to 100
 * @param baseSelection how the base revision was chosen
 * @param baseSha 40-character lowercase hexadecimal commit SHA of BASE
 * @param headSha 40-character lowercase hexadecimal commit SHA of HEAD
 * @param manifestSha256 64-character lowercase hexadecimal sha256 of the trusted manifest bytes
 * @param configurationHash 64-character lowercase hexadecimal sha256 of the effective configuration
 * @param scannerRevision 40-character lowercase hexadecimal commit SHA of the trusted scanner
 */
public record ExpectedComparison(
    long repositoryId,
    int pullRequestNumber,
    String runId,
    int attempt,
    BaseSelection baseSelection,
    String baseSha,
    String headSha,
    String manifestSha256,
    String configurationHash,
    String scannerRevision) {

  private static final Pattern SHA40 = Pattern.compile("^[0-9a-f]{40}$");
  private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
  /** Same shape as the contract's {@code format: uuid} (hex digits in either case, no URN prefix). */
  private static final Pattern UUID =
      Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

  public ExpectedComparison {
    Objects.requireNonNull(runId, "runId");
    Objects.requireNonNull(baseSelection, "baseSelection");
    Objects.requireNonNull(baseSha, "baseSha");
    Objects.requireNonNull(headSha, "headSha");
    Objects.requireNonNull(manifestSha256, "manifestSha256");
    Objects.requireNonNull(configurationHash, "configurationHash");
    Objects.requireNonNull(scannerRevision, "scannerRevision");

    if (repositoryId < 1) {
      throw new IllegalArgumentException("repositoryId: must be at least 1, was " + repositoryId);
    }
    if (pullRequestNumber < 1) {
      throw new IllegalArgumentException(
          "pullRequestNumber: must be at least 1, was " + pullRequestNumber);
    }
    requireMatch("runId", runId, UUID, "a UUID");
    if (attempt < 1 || attempt > 100) {
      throw new IllegalArgumentException("attempt: must be between 1 and 100, was " + attempt);
    }
    requireMatch("baseSha", baseSha, SHA40, "a 40-character lowercase hex SHA");
    requireMatch("headSha", headSha, SHA40, "a 40-character lowercase hex SHA");
    requireMatch("manifestSha256", manifestSha256, SHA256, "a 64-character lowercase hex sha256");
    requireMatch(
        "configurationHash", configurationHash, SHA256, "a 64-character lowercase hex sha256");
    requireMatch("scannerRevision", scannerRevision, SHA40, "a 40-character lowercase hex SHA");
  }

  private static void requireMatch(String field, String value, Pattern pattern, String what) {
    if (!pattern.matcher(value).matches()) {
      throw new IllegalArgumentException(field + ": must be " + what);
    }
  }
}
