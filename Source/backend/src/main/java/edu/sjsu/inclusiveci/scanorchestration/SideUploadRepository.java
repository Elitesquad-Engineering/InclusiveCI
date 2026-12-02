package edu.sjsu.inclusiveci.scanorchestration;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code side_upload} access. Insert and read only: the runtime role has no UPDATE or DELETE on this
 * table, so stored evidence is immutable (Req 4.9). Every method runs in the caller's transaction.
 */
@Repository
class SideUploadRepository {

  /** The digests of a stored side; used to tell an identical repeat from a conflicting one. */
  record Digests(String scanResultSha256, String provenanceSha256) {}

  /** The stored bytes of one side. */
  record Documents(byte[] scanResult, byte[] provenance) {}

  private final JdbcClient jdbc;

  SideUploadRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  Optional<Digests> findDigests(long runPk, Side side) {
    return jdbc.sql(
            "SELECT scan_result_sha256, provenance_sha256 FROM side_upload WHERE run_pk = :runPk AND side = :side")
        .param("runPk", runPk)
        .param("side", side.name())
        .query((rs, n) -> new Digests(rs.getString("scan_result_sha256"), rs.getString("provenance_sha256")))
        .optional();
  }

  Optional<Documents> findDocuments(long runPk, Side side) {
    return jdbc.sql("SELECT scan_result, provenance FROM side_upload WHERE run_pk = :runPk AND side = :side")
        .param("runPk", runPk)
        .param("side", side.name())
        .query((rs, n) -> new Documents(rs.getBytes("scan_result"), rs.getBytes("provenance")))
        .optional();
  }

  void insert(long runPk, Side side, byte[] scanResult, String scanResultSha256, byte[] provenance,
      String provenanceSha256) {
    jdbc.sql(
            """
            INSERT INTO side_upload (run_pk, side, scan_result, scan_result_sha256, provenance, provenance_sha256)
            VALUES (:runPk, :side, :scanResult, :scanResultSha256, :provenance, :provenanceSha256)
            """)
        .param("runPk", runPk)
        .param("side", side.name())
        .param("scanResult", scanResult)
        .param("scanResultSha256", scanResultSha256)
        .param("provenance", provenance)
        .param("provenanceSha256", provenanceSha256)
        .update();
  }
}
