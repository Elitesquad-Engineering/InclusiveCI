package edu.sjsu.inclusiveci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * D1: V1 migration on an empty real PostgreSQL test database; schema, constraints and least
 * privilege for the runtime role (Req 2.1, 2.2, 2.3, 7.1). Fails, never skips, without a database.
 */
class MigrationSchemaTest {
  private static final String S = DatabaseTestSupport.SCHEMA;
  private static final String INSUFFICIENT_PRIVILEGE = "42501";
  private static final String UNIQUE_VIOLATION = "23505";
  private static final String CHECK_VIOLATION = "23514";
  private static final String FK_VIOLATION = "23503";
  private static final List<String> TABLES =
      List.of("comparison_run", "side_upload", "evaluation", "check_publication", "check_publication_audit");

  @BeforeAll
  static void migrateFromScratch() {
    DatabaseTestSupport.cleanAndMigrate();
  }

  @Test
  void connectsToTheTestDatabaseWithBothRoles() throws SQLException {
    try (Connection app = DatabaseTestSupport.appConnection();
        Connection mig = DatabaseTestSupport.migratorConnection()) {
      assertEquals(
          List.of(DatabaseTestSupport.testDatabaseName(), DatabaseTestSupport.appUser()),
          row(app, "SELECT current_database(), current_user"));
      assertEquals(
          List.of(DatabaseTestSupport.testDatabaseName(), DatabaseTestSupport.migratorUser()),
          row(mig, "SELECT current_database(), current_user"));
    }
  }

  @Test
  void flywayAppliedV1AsMigrator() throws SQLException {
    try (Connection mig = DatabaseTestSupport.migratorConnection()) {
      assertEquals(
          List.of("1", "core schema", "true", DatabaseTestSupport.migratorUser()),
          row(mig, "SELECT version, description, success::text, installed_by FROM " + S
              + ".flyway_schema_history WHERE version = '1'"));
      assertEquals(
          List.of(DatabaseTestSupport.migratorUser()),
          row(mig, "SELECT nspowner::regrole::text FROM pg_namespace WHERE nspname = '" + S + "'"));
    }
  }

  @Test
  void allTablesExistAndAreOwnedByTheMigrator() throws SQLException {
    try (Connection mig = DatabaseTestSupport.migratorConnection()) {
      Set<String> found = new HashSet<>();
      try (PreparedStatement ps =
          mig.prepareStatement("SELECT tablename, tableowner FROM pg_tables WHERE schemaname = ?")) {
        ps.setString(1, S);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            found.add(rs.getString(1));
            assertEquals(DatabaseTestSupport.migratorUser(), rs.getString(2), rs.getString(1));
          }
        }
      }
      Set<String> expected = new HashSet<>(TABLES);
      expected.add("flyway_schema_history");
      assertEquals(expected, found);
    }
  }

  @Test
  void uniqueAndForeignKeyConstraintsExist() throws SQLException {
    try (Connection mig = DatabaseTestSupport.migratorConnection()) {
      assertEquals(
          Set.of(List.of("run_id", "attempt"), List.of("repository_id", "pull_request_number", "run_id", "attempt")),
          uniqueColumnSets(mig, "comparison_run"));
      assertEquals(Set.of(List.of("run_pk", "side")), uniqueColumnSets(mig, "side_upload"));
      assertEquals(Set.of(List.of("run_pk")), uniqueColumnSets(mig, "evaluation"));
      assertEquals(Set.of(List.of("external_id")), uniqueColumnSets(mig, "check_publication"));
      assertEquals(List.of("comparison_run"), foreignKeyTargets(mig, "side_upload"));
      assertEquals(List.of("comparison_run"), foreignKeyTargets(mig, "evaluation"));
      assertEquals(List.of("check_publication"), foreignKeyTargets(mig, "check_publication_audit"));
    }
  }

  @Test
  void constraintsRejectDuplicatesAndInvalidValuesForTheAppRole() throws SQLException {
    try (Connection app = DatabaseTestSupport.appConnection()) {
      app.setAutoCommit(false);
      try {
        UUID runId = UUID.randomUUID();
        long runPk = insertRun(app, runId, 1, 1);
        assertSqlState(app, UNIQUE_VIOLATION, runInsertSql(runId, 1, 1));
        assertSqlState(app, UNIQUE_VIOLATION, runInsertSql(runId, 1, 2)); // (run_id, attempt) reused on another PR
        assertSqlState(app, CHECK_VIOLATION, runInsertSql(UUID.randomUUID(), 101, 1));
        assertSqlState(app, CHECK_VIOLATION, runInsertSql(UUID.randomUUID(), 1, 0));

        exec(app, sideInsertSql(runPk, "BASE"));
        assertSqlState(app, UNIQUE_VIOLATION, sideInsertSql(runPk, "BASE"));
        assertSqlState(app, CHECK_VIOLATION, sideInsertSql(runPk, "LEFT"));
        assertSqlState(app, FK_VIOLATION, sideInsertSql(runPk + 1_000_000, "HEAD"));

        exec(app, evaluationInsertSql(runPk));
        assertSqlState(app, UNIQUE_VIOLATION, evaluationInsertSql(runPk));

        String external = "inclusiveci:" + runId + ":1";
        exec(app, publicationInsertSql(external, "completed", "failure", "PENDING"));
        assertSqlState(app, UNIQUE_VIOLATION, publicationInsertSql(external, "completed", "failure", "PENDING"));
        assertSqlState(app, CHECK_VIOLATION, publicationInsertSql("x1", "completed", "neutral", "PENDING"));
        assertSqlState(app, CHECK_VIOLATION, publicationInsertSql("x2", "queued", "success", "PENDING"));
        assertSqlState(app, CHECK_VIOLATION, publicationInsertSql("x3", "completed", "success", "DONE"));
      } finally {
        app.rollback();
      }
    }
  }

  @Test
  void appRoleCannotCreateInTheSchema() throws SQLException {
    try (Connection app = DatabaseTestSupport.appConnection()) {
      app.setAutoCommit(false);
      try {
        assertEquals(List.of("true", "false"), row(app, "SELECT has_schema_privilege('" + S + "', 'USAGE')::text, "
            + "has_schema_privilege('" + S + "', 'CREATE')::text"));
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "CREATE TABLE " + S + ".d1_probe (id int)");
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "CREATE SEQUENCE " + S + ".d1_probe_seq");
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "CREATE VIEW " + S + ".d1_probe_view AS SELECT 1");
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "ALTER TABLE " + S + ".comparison_run ADD COLUMN x int");
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "DROP TABLE " + S + ".evaluation");
      } finally {
        app.rollback();
      }
    }
  }

  @Test
  void appRoleCannotUpdateOrDeleteEvidenceOrAudit() throws SQLException {
    try (Connection app = DatabaseTestSupport.appConnection()) {
      app.setAutoCommit(false);
      try {
        long runPk = insertRun(app, UUID.randomUUID(), 1, 7);
        exec(app, sideInsertSql(runPk, "HEAD"));
        exec(app, evaluationInsertSql(runPk));
        exec(app, publicationInsertSql("inclusiveci:audit-probe:1", "completed", "success", "PENDING"));
        exec(app, "INSERT INTO " + S + ".check_publication_audit (publication_id, action, outcome_code) "
            + "SELECT id, 'CREATE', 'OK' FROM " + S + ".check_publication WHERE external_id = 'inclusiveci:audit-probe:1'");
        for (String table : List.of("side_upload", "evaluation", "check_publication_audit")) {
          assertSqlState(app, INSUFFICIENT_PRIVILEGE, "UPDATE " + S + "." + table + " SET id = id");
          assertSqlState(app, INSUFFICIENT_PRIVILEGE, "DELETE FROM " + S + "." + table);
          assertSqlState(app, INSUFFICIENT_PRIVILEGE, "TRUNCATE " + S + "." + table);
          assertEquals(List.of("1"), row(app, "SELECT count(*)::text FROM " + S + "." + table));
        }
        // the mutable tables the runtime needs stay writable (supersession, token rotation, publisher state)
        assertEquals(1, exec(app, "UPDATE " + S + ".comparison_run SET superseded_at = now() WHERE id = " + runPk));
        assertEquals(1, exec(app, "UPDATE " + S + ".check_publication SET state = 'PUBLISHED' "
            + "WHERE external_id = 'inclusiveci:audit-probe:1'"));
      } finally {
        app.rollback();
      }
    }
  }

  @Test
  void appRoleCannotReadOrWriteFlywaySchemaHistory() throws SQLException {
    try (Connection app = DatabaseTestSupport.appConnection()) {
      app.setAutoCommit(false);
      try {
        String h = S + ".flyway_schema_history";
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "SELECT * FROM " + h);
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "UPDATE " + h + " SET success = false");
        assertSqlState(app, INSUFFICIENT_PRIVILEGE, "DELETE FROM " + h);
      } finally {
        app.rollback();
      }
    }
    try (Connection mig = DatabaseTestSupport.migratorConnection()) {
      String u = DatabaseTestSupport.appUser();
      for (String priv : List.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE")) {
        assertEquals(List.of("false"), row(mig, "SELECT has_table_privilege('" + u + "', '" + S
            + ".flyway_schema_history', '" + priv + "')::text"), priv);
      }
    }
  }

  @Test
  void testDatabaseIsNotTheDevDatabase() {
    // DatabaseTestSupport also refuses to start when the two names are equal.
    assertFalse(DatabaseTestSupport.testDatabaseName().equals(DatabaseTestSupport.settings().require(DbSettings.NAME)));
  }

  // ---- helpers ----

  private static String runInsertSql(UUID runId, int attempt, int pr) {
    return "INSERT INTO " + S + ".comparison_run (repository_id, repository_full_name, installation_id, "
        + "pull_request_number, run_id, attempt, base_selection, base_sha, head_sha, manifest_sha256, "
        + "configuration_hash, scanner_revision, upload_token_sha256) VALUES (1, 'owner/repo', 1, " + pr
        + ", '" + runId + "', " + attempt + ", 'MERGE_BASE', repeat('a', 40), repeat('b', 40), repeat('c', 64), "
        + "repeat('d', 64), repeat('e', 40), repeat('f', 64))";
  }

  private static long insertRun(Connection c, UUID runId, int attempt, int pr) throws SQLException {
    try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(runInsertSql(runId, attempt, pr) + " RETURNING id")) {
      assertTrue(rs.next());
      return rs.getLong(1);
    }
  }

  private static String sideInsertSql(long runPk, String side) {
    return "INSERT INTO " + S + ".side_upload (run_pk, side, scan_result, scan_result_sha256, provenance, "
        + "provenance_sha256) VALUES (" + runPk + ", '" + side + "', '\\x7b7d'::bytea, repeat('1', 64), "
        + "'\\x7b7d'::bytea, repeat('2', 64))";
  }

  private static String evaluationInsertSql(long runPk) {
    return "INSERT INTO " + S + ".evaluation (run_pk, comparison_status, outcome, comparison_json, decision_json) "
        + "VALUES (" + runPk + ", 'COMPARED', 'BLOCK', '\\x7b7d'::bytea, '\\x7b7d'::bytea)";
  }

  private static String publicationInsertSql(String externalId, String status, String conclusion, String state) {
    return "INSERT INTO " + S + ".check_publication (external_id, repository_id, repository_full_name, "
        + "installation_id, pull_request_number, head_sha, check_name, check_status, conclusion, title, summary, "
        + "state) VALUES ('" + externalId + "', 1, 'owner/repo', 1, 1, repeat('b', 40), 'InclusiveCI accessibility', '"
        + status + "', '" + conclusion + "', 't', 's', '" + state + "')";
  }

  private static int exec(Connection c, String sql) throws SQLException {
    try (Statement st = c.createStatement()) {
      return st.executeUpdate(sql);
    }
  }

  /** Runs {@code sql} inside a savepoint and asserts it fails with {@code sqlState}. */
  private static void assertSqlState(Connection c, String sqlState, String sql) throws SQLException {
    Savepoint sp = c.setSavepoint();
    SQLException e =
        assertThrows(SQLException.class, () -> {
          try (Statement st = c.createStatement()) {
            st.execute(sql);
          }
        }, sql);
    c.rollback(sp);
    assertEquals(sqlState, e.getSQLState(), sql + " -> " + e.getMessage());
  }

  private static List<String> row(Connection c, String sql) throws SQLException {
    try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
      assertTrue(rs.next(), sql);
      List<String> out = new ArrayList<>();
      for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) out.add(rs.getString(i));
      assertFalse(rs.next(), sql);
      return out;
    }
  }

  private static Set<List<String>> uniqueColumnSets(Connection c, String table) throws SQLException {
    String sql =
        "SELECT array_agg(a.attname::text ORDER BY k.ord) FROM pg_constraint con "
            + "JOIN pg_class t ON t.oid = con.conrelid JOIN pg_namespace n ON n.oid = t.relnamespace "
            + "CROSS JOIN LATERAL unnest(con.conkey) WITH ORDINALITY AS k(attnum, ord) "
            + "JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.attnum "
            + "WHERE n.nspname = ? AND t.relname = ? AND con.contype = 'u' GROUP BY con.oid";
    Set<List<String>> out = new HashSet<>();
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, S);
      ps.setString(2, table);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) out.add(List.of((String[]) rs.getArray(1).getArray()));
      }
    }
    return out;
  }

  private static List<String> foreignKeyTargets(Connection c, String table) throws SQLException {
    String sql =
        "SELECT ref.relname FROM pg_constraint con JOIN pg_class t ON t.oid = con.conrelid "
            + "JOIN pg_namespace n ON n.oid = t.relnamespace JOIN pg_class ref ON ref.oid = con.confrelid "
            + "WHERE n.nspname = ? AND t.relname = ? AND con.contype = 'f' ORDER BY ref.relname";
    List<String> out = new ArrayList<>();
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, S);
      ps.setString(2, table);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) out.add(rs.getString(1));
      }
    }
    return out;
  }
}
