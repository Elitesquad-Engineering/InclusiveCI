package edu.sjsu.inclusiveci.scanorchestration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code comparison_run} access with Spring {@link JdbcClient}. Rows are never deleted; the only
 * updates are token rotation and supersession. Every method must run inside the caller's
 * transaction.
 */
@Repository
class RunRepository {

  /** A stored run: its primary key and the registered values. */
  record StoredRun(long id, RunRegistration registration, String uploadTokenSha256, boolean superseded) {}

  private static final String COLUMNS =
      "id, repository_id, repository_full_name, installation_id, pull_request_number, run_id, attempt, "
          + "base_selection, base_sha, head_sha, manifest_sha256, configuration_hash, scanner_revision, "
          + "upload_token_sha256, superseded_at";

  private final JdbcClient jdbc;

  RunRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Serializes registrations of one repository and pull request until the transaction ends, so
   * that of two concurrent new runs the later one always supersedes the earlier one.
   */
  void lockPullRequest(long repositoryId, int pullRequestNumber) {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
        .param("key", "comparison_run:" + repositoryId + ":" + pullRequestNumber)
        .query()
        .listOfRows();
  }

  /** Inserts the run unless (run_id, attempt) already exists; returns the new primary key. */
  Optional<Long> insertIfAbsent(RunRegistration r, String uploadTokenSha256) {
    return jdbc.sql(
            """
            INSERT INTO comparison_run (repository_id, repository_full_name, installation_id,
              pull_request_number, run_id, attempt, base_selection, base_sha, head_sha, manifest_sha256,
              configuration_hash, scanner_revision, upload_token_sha256)
            VALUES (:repositoryId, :repositoryFullName, :installationId, :pullRequestNumber, :runId,
              :attempt, :baseSelection, :baseSha, :headSha, :manifestSha256, :configurationHash,
              :scannerRevision, :uploadTokenSha256)
            ON CONFLICT (run_id, attempt) DO NOTHING
            RETURNING id
            """)
        .param("repositoryId", r.repositoryId())
        .param("repositoryFullName", r.repositoryFullName())
        .param("installationId", r.installationId())
        .param("pullRequestNumber", r.pullRequestNumber())
        .param("runId", UUID.fromString(r.runId()))
        .param("attempt", r.attempt())
        .param("baseSelection", r.baseSelection())
        .param("baseSha", r.baseSha())
        .param("headSha", r.headSha())
        .param("manifestSha256", r.manifestSha256())
        .param("configurationHash", r.configurationHash())
        .param("scannerRevision", r.scannerRevision())
        .param("uploadTokenSha256", uploadTokenSha256)
        .query(Long.class)
        .optional();
  }

  /** The run with this (run_id, attempt), row-locked until the transaction ends. */
  Optional<StoredRun> findForUpdate(String runId, int attempt) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM comparison_run WHERE run_id = :runId AND attempt = :attempt FOR UPDATE")
        .param("runId", UUID.fromString(runId))
        .param("attempt", attempt)
        .query(RunRepository::map)
        .optional();
  }

  /** The stored upload-token hash of the run, read without a lock (pre-authentication of an upload). */
  Optional<String> findUploadTokenSha256(String runId, int attempt) {
    return jdbc.sql("SELECT upload_token_sha256 FROM comparison_run WHERE run_id = :runId AND attempt = :attempt")
        .param("runId", UUID.fromString(runId))
        .param("attempt", attempt)
        .query(String.class)
        .optional();
  }

  /** The newest not superseded run of the pull request, if any. */
  Optional<StoredRun> findCurrentRun(long repositoryId, int pullRequestNumber) {
    return jdbc.sql(
            "SELECT " + COLUMNS + " FROM comparison_run WHERE repository_id = :repositoryId "
                + "AND pull_request_number = :pullRequestNumber AND superseded_at IS NULL ORDER BY id DESC LIMIT 1")
        .param("repositoryId", repositoryId)
        .param("pullRequestNumber", pullRequestNumber)
        .query(RunRepository::map)
        .optional();
  }

  void rotateUploadToken(long id, String uploadTokenSha256) {
    jdbc.sql("UPDATE comparison_run SET upload_token_sha256 = :hash WHERE id = :id")
        .param("hash", uploadTokenSha256)
        .param("id", id)
        .update();
  }

  /** Sets {@code superseded_at} on every not yet superseded run of the pull request registered before {@code newerId}. */
  int supersedeOlderRuns(long repositoryId, int pullRequestNumber, long newerId) {
    return jdbc.sql(
            "UPDATE comparison_run SET superseded_at = now() WHERE repository_id = :repositoryId "
                + "AND pull_request_number = :pullRequestNumber AND id < :newerId AND superseded_at IS NULL")
        .param("repositoryId", repositoryId)
        .param("pullRequestNumber", pullRequestNumber)
        .param("newerId", newerId)
        .update();
  }

  private static StoredRun map(ResultSet rs, int rowNum) throws SQLException {
    RunRegistration r =
        new RunRegistration(
            rs.getLong("repository_id"),
            rs.getString("repository_full_name"),
            rs.getLong("installation_id"),
            rs.getInt("pull_request_number"),
            rs.getObject("run_id", UUID.class).toString(),
            rs.getInt("attempt"),
            rs.getString("base_selection"),
            rs.getString("base_sha"),
            rs.getString("head_sha"),
            rs.getString("manifest_sha256"),
            rs.getString("configuration_hash"),
            rs.getString("scanner_revision"));
    return new StoredRun(
        rs.getLong("id"), r, rs.getString("upload_token_sha256"), rs.getObject("superseded_at") != null);
  }
}
