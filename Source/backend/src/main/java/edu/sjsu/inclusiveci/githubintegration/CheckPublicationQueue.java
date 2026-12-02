package edu.sjsu.inclusiveci.githubintegration;

import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Module API of GitHub Integration: the {@code check_publication} outbox as seen by other modules.
 * Both operations join the caller's transaction ({@link Propagation#MANDATORY}), so the outbox row
 * commits or rolls back together with the caller's run, upload or evaluation rows. Publication
 * itself (the publisher) is not part of this API.
 */
@Service
public class CheckPublicationQueue {

  /** Outbox states that a newer run of the same pull request makes obsolete. */
  static final String SUPERSEDABLE_STATES = "('PENDING','UNCERTAIN','RETRY')";
  /** Outbox states that are not final; an IN_PROGRESS row is flagged but left to its publisher. */
  static final String UNFINISHED_STATES = "('PENDING','UNCERTAIN','RETRY','IN_PROGRESS')";

  private final JdbcClient jdbc;

  public CheckPublicationQueue(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Inserts one PENDING {@code check_publication} row. A row with the same {@code external_id}
   * is left unchanged.
   *
   * @return {@code true} if a row was inserted, {@code false} if one already existed
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean enqueue(PublishCheckCommand command) {
    Objects.requireNonNull(command, "command");
    int inserted =
        jdbc.sql(
                """
                INSERT INTO check_publication (external_id, repository_id, repository_full_name,
                  installation_id, pull_request_number, head_sha, check_name, check_status, conclusion,
                  title, summary, state)
                VALUES (:externalId, :repositoryId, :repositoryFullName, :installationId,
                  :pullRequestNumber, :headSha, :checkName, :checkStatus, :conclusion, :title, :summary,
                  'PENDING')
                ON CONFLICT (external_id) DO NOTHING
                """)
            .param("externalId", command.externalId())
            .param("repositoryId", command.repositoryId())
            .param("repositoryFullName", command.repositoryFullName())
            .param("installationId", command.installationId())
            .param("pullRequestNumber", command.pullRequestNumber())
            .param("headSha", command.headSha())
            .param("checkName", command.checkName())
            .param("checkStatus", command.checkStatus())
            .param("conclusion", command.conclusion())
            .param("title", command.title())
            .param("summary", command.summary())
            .update();
    return inserted == 1;
  }

  /**
   * Marks every PENDING, UNCERTAIN or RETRY row of the pull request, except {@code
   * keepExternalId}, as SUPERSEDED. Rows already PUBLISHED or DEAD are not touched. A row a
   * publisher holds IN_PROGRESS keeps its state but gets {@code superseded_at}; the publisher
   * re-checks that flag under the row lock and marks the row SUPERSEDED instead of publishing.
   * Nothing is deleted.
   *
   * @return the number of rows marked SUPERSEDED
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public int supersede(long repositoryId, int pullRequestNumber, String keepExternalId) {
    Objects.requireNonNull(keepExternalId, "keepExternalId");
    jdbc.sql(
            "UPDATE check_publication SET superseded_at = now(), updated_at = now() "
                + "WHERE repository_id = :repositoryId AND pull_request_number = :pullRequestNumber "
                + "AND external_id <> :keep AND superseded_at IS NULL AND state IN "
                + UNFINISHED_STATES)
        .param("repositoryId", repositoryId)
        .param("pullRequestNumber", pullRequestNumber)
        .param("keep", keepExternalId)
        .update();
    return jdbc.sql(
            "UPDATE check_publication SET state = 'SUPERSEDED', lease_until = NULL, updated_at = now() "
                + "WHERE repository_id = :repositoryId AND pull_request_number = :pullRequestNumber "
                + "AND external_id <> :keep AND state IN "
                + SUPERSEDABLE_STATES)
        .param("repositoryId", repositoryId)
        .param("pullRequestNumber", pullRequestNumber)
        .param("keep", keepExternalId)
        .update();
  }
}
