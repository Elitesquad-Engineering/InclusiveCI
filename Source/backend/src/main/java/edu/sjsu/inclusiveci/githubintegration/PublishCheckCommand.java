package edu.sjsu.inclusiveci.githubintegration;

import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Module API of GitHub Integration: one {@code PUBLISH_CHECK} command for one evaluated run
 * (durable-integration Req 5.1). The values mirror the {@code check_publication} constraints, so an
 * invalid command fails here rather than as a database error.
 *
 * @param externalId stable {@code inclusiveci:<runId>:<attempt>}, see {@link #externalIdFor}
 * @param repositoryId immutable GitHub repository ID
 * @param repositoryFullName {@code owner/name}
 * @param installationId GitHub App installation ID
 * @param pullRequestNumber pull request number
 * @param headSha registered HEAD SHA the Check is attached to
 * @param checkName Check name
 * @param checkStatus always {@code completed}
 * @param conclusion {@code success} or {@code failure}
 * @param title at most 255 characters
 * @param summary at most 65535 characters
 */
public record PublishCheckCommand(
    String externalId,
    long repositoryId,
    String repositoryFullName,
    long installationId,
    int pullRequestNumber,
    String headSha,
    String checkName,
    String checkStatus,
    String conclusion,
    String title,
    String summary) {

  /** Check name used for every InclusiveCI Check (open decision I3). */
  public static final String CHECK_NAME = "InclusiveCI accessibility";

  private static final Pattern SHA40 = Pattern.compile("^[0-9a-f]{40}$");
  private static final Set<String> CONCLUSIONS = Set.of("success", "failure");

  public PublishCheckCommand {
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(repositoryFullName, "repositoryFullName");
    Objects.requireNonNull(headSha, "headSha");
    Objects.requireNonNull(checkName, "checkName");
    Objects.requireNonNull(checkStatus, "checkStatus");
    Objects.requireNonNull(conclusion, "conclusion");
    Objects.requireNonNull(title, "title");
    Objects.requireNonNull(summary, "summary");
    if (repositoryId < 1) throw new IllegalArgumentException("repositoryId: must be at least 1");
    if (installationId < 1) throw new IllegalArgumentException("installationId: must be at least 1");
    if (pullRequestNumber < 1) throw new IllegalArgumentException("pullRequestNumber: must be at least 1");
    if (!SHA40.matcher(headSha).matches()) {
      throw new IllegalArgumentException("headSha: must be a 40-character lowercase hex SHA");
    }
    if (!"completed".equals(checkStatus)) throw new IllegalArgumentException("checkStatus: must be completed");
    if (!CONCLUSIONS.contains(conclusion)) {
      throw new IllegalArgumentException("conclusion: must be success or failure");
    }
    if (title.length() > 255) throw new IllegalArgumentException("title: at most 255 characters");
    if (summary.length() > 65535) throw new IllegalArgumentException("summary: at most 65535 characters");
  }

  /** The stable external ID of a run's Check: {@code inclusiveci:<runId>:<attempt>}. */
  public static String externalIdFor(String runId, int attempt) {
    return "inclusiveci:" + Objects.requireNonNull(runId, "runId") + ":" + attempt;
  }
}
