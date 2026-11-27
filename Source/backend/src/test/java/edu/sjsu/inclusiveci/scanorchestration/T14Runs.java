package edu.sjsu.inclusiveci.scanorchestration;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R0;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R1;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.R2;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_A;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_B;
import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.SCANNER_REVISION;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The real T14 evidence and the registrations its documents were produced for (repository 1, pull
 * request 1, attempt 1, MERGE_BASE, scanner revision R0). Run A compares R0 to R1, run B R1 to R2.
 * Row counts read the real test database.
 */
final class T14Runs {

  static final long REPOSITORY_ID = 1L;
  static final int PULL_REQUEST = 1;
  static final int ATTEMPT = 1;
  static final String FULL_NAME = "octo-org/web-app";
  static final long INSTALLATION_ID = 4242L;
  static final String MANIFEST_SHA256 = "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";
  static final String CONFIGURATION_HASH = "a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd";

  private T14Runs() {}

  /** Registration body for a T14 run. */
  static Map<String, Object> registration(String runId, String baseSha, String headSha) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("repositoryId", REPOSITORY_ID);
    m.put("repositoryFullName", FULL_NAME);
    m.put("installationId", INSTALLATION_ID);
    m.put("pullRequestNumber", PULL_REQUEST);
    m.put("runId", runId);
    m.put("attempt", ATTEMPT);
    m.put("baseSelection", "MERGE_BASE");
    m.put("baseSha", baseSha);
    m.put("headSha", headSha);
    m.put("manifestSha256", MANIFEST_SHA256);
    m.put("configurationHash", CONFIGURATION_HASH);
    m.put("scannerRevision", SCANNER_REVISION);
    return m;
  }

  static Map<String, Object> runA() {
    return registration(RUN_A, R0, R1);
  }

  static Map<String, Object> runB() {
    return registration(RUN_B, R1, R2);
  }

  /** {@code A-base}, {@code A-head}, {@code B-base} or {@code B-head}. */
  static SideDocuments side(String dir) {
    return JsonComparisonRealEvidenceT14Test.side(dir);
  }

  static long sideCount(JdbcClient jdbc, String runId, int attempt) {
    return jdbc.sql(
            "SELECT count(*) FROM side_upload s JOIN comparison_run r ON r.id = s.run_pk "
                + "WHERE r.run_id = CAST(:id AS uuid) AND r.attempt = :a")
        .param("id", runId).param("a", attempt).query(Long.class).single();
  }

  static long evaluationCount(JdbcClient jdbc, String runId, int attempt) {
    return jdbc.sql(
            "SELECT count(*) FROM evaluation e JOIN comparison_run r ON r.id = e.run_pk "
                + "WHERE r.run_id = CAST(:id AS uuid) AND r.attempt = :a")
        .param("id", runId).param("a", attempt).query(Long.class).single();
  }

  static long outboxCount(JdbcClient jdbc, String runId, int attempt) {
    return jdbc.sql("SELECT count(*) FROM check_publication WHERE external_id = :e")
        .param("e", "inclusiveci:" + runId + ":" + attempt).query(Long.class).single();
  }

  static long totalRows(JdbcClient jdbc, String table) {
    return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
  }

  static Map<String, Object> evaluationRow(JdbcClient jdbc, String runId, int attempt) {
    return jdbc.sql(
            "SELECT e.* FROM evaluation e JOIN comparison_run r ON r.id = e.run_pk "
                + "WHERE r.run_id = CAST(:id AS uuid) AND r.attempt = :a")
        .param("id", runId).param("a", attempt).query().singleRow();
  }

  static Map<String, Object> sideRow(JdbcClient jdbc, String runId, int attempt, String side) {
    return jdbc.sql(
            "SELECT s.* FROM side_upload s JOIN comparison_run r ON r.id = s.run_pk "
                + "WHERE r.run_id = CAST(:id AS uuid) AND r.attempt = :a AND s.side = :s")
        .param("id", runId).param("a", attempt).param("s", side).query().singleRow();
  }

  static Map<String, Object> outboxRow(JdbcClient jdbc, String runId, int attempt) {
    return jdbc.sql("SELECT * FROM check_publication WHERE external_id = :e")
        .param("e", "inclusiveci:" + runId + ":" + attempt).query().singleRow();
  }
}
