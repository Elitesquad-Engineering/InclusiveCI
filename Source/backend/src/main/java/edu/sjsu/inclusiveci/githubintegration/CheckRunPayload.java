package edu.sjsu.inclusiveci.githubintegration;

import java.util.Objects;

/**
 * What the publisher sends for one outbox row (Req 5.9): target repository and installation, the
 * registered HEAD SHA, Check name, stable external ID, {@code status: completed}, conclusion
 * ({@code success} or {@code failure}), title and summary. Values come from the {@code
 * check_publication} row, whose constraints already restrict status and conclusion; they are
 * checked again here. {@link #toString()} omits title and summary.
 */
record CheckRunPayload(
    long installationId,
    String repositoryFullName,
    String headSha,
    String checkName,
    String externalId,
    String status,
    String conclusion,
    String title,
    String summary) {

  CheckRunPayload {
    Objects.requireNonNull(repositoryFullName, "repositoryFullName");
    Objects.requireNonNull(headSha, "headSha");
    Objects.requireNonNull(checkName, "checkName");
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(title, "title");
    Objects.requireNonNull(summary, "summary");
    if (!"completed".equals(status)) throw new IllegalArgumentException("status: must be completed");
    if (!"success".equals(conclusion) && !"failure".equals(conclusion)) {
      throw new IllegalArgumentException("conclusion: must be success or failure");
    }
  }

  @Override
  public String toString() {
    return "CheckRunPayload[repository=" + repositoryFullName + ", headSha=" + headSha
        + ", externalId=" + externalId + ", conclusion=" + conclusion + "]";
  }
}
