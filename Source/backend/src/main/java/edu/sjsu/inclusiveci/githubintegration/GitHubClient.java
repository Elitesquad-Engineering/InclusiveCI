package edu.sjsu.inclusiveci.githubintegration;

/**
 * Creates, updates and finds GitHub check runs (durable-integration design, "GitHub Integration").
 * Implementations report every result as a {@link GitHubOutcome} and never throw for HTTP or I/O
 * failures; they must not put tokens or response bodies into outcomes, exceptions or logs.
 *
 * <p>GitHub does not enforce uniqueness of {@code external_id}: two creates make two check runs.
 * Callers must therefore reconcile with {@link #findByExternalId} before repeating a create whose
 * effect is unknown.
 */
interface GitHubClient {

  /** Creates a check run; {@link GitHubOutcome.Ok} carries the new check run ID. */
  GitHubOutcome create(CheckRunPayload payload);

  /** Updates check run {@code checkRunId} with the payload's status, conclusion and output. */
  GitHubOutcome update(long checkRunId, CheckRunPayload payload);

  /**
   * Lists check runs of the payload's head SHA and check name and returns {@link
   * GitHubOutcome.Ok} with the ID of the one whose {@code external_id} equals the payload's, or
   * {@link GitHubOutcome.NotFound}.
   */
  GitHubOutcome findByExternalId(CheckRunPayload payload);
}
