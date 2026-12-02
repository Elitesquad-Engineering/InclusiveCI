package edu.sjsu.inclusiveci;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Real PostgreSQL test database access (Req 7.1). Reads {@code INCLUSIVECI_DB_*} through {@link
 * DbSettings} and fails (never skips) when any setting is missing or the database is unreachable.
 * Always targets {@code INCLUSIVECI_DB_TEST_NAME}, never the development database. Flyway clean is
 * enabled only here; the main {@code application.yaml} keeps {@code clean-disabled: true}.
 */
public final class DatabaseTestSupport {
  public static final String SCHEMA = "inclusiveci";

  private static DbSettings settings;

  private DatabaseTestSupport() {}

  public static synchronized DbSettings settings() {
    if (settings == null) {
      DbSettings s = DbSettings.load().requireAll();
      if (s.require(DbSettings.TEST_NAME).equals(s.require(DbSettings.NAME))) {
        throw new IllegalStateException(
            DbSettings.TEST_NAME + " must differ from " + DbSettings.NAME + "; tests never use the dev database");
      }
      settings = s;
    }
    return settings;
  }

  public static String testDatabaseName() {
    return settings().require(DbSettings.TEST_NAME);
  }

  public static String testJdbcUrl() {
    return settings().jdbcUrl(testDatabaseName());
  }

  public static String appUser() {
    return settings().require(DbSettings.APP_USER);
  }

  public static String migratorUser() {
    return settings().require(DbSettings.MIGRATOR_USER);
  }

  /** Connection to the test database as the runtime (app) role. */
  public static Connection appConnection() throws SQLException {
    return DriverManager.getConnection(
        testJdbcUrl(), appUser(), settings().require(DbSettings.APP_PASSWORD));
  }

  /** Connection to the test database as the migrator role. */
  public static Connection migratorConnection() throws SQLException {
    return DriverManager.getConnection(
        testJdbcUrl(), migratorUser(), settings().require(DbSettings.MIGRATOR_PASSWORD));
  }

  /**
   * A new, unpooled data source for the test database as the runtime (app) role, with the {@code
   * inclusiveci} schema; each use opens and closes its own connection. Used to stand in for a
   * separate process (for example a restarted publisher).
   */
  public static DriverManagerDataSource newAppDataSource() {
    DriverManagerDataSource ds =
        new DriverManagerDataSource(testJdbcUrl(), appUser(), settings().require(DbSettings.APP_PASSWORD));
    ds.setSchema(SCHEMA);
    return ds;
  }

  /** Flyway for the test database, as the migrator, with clean enabled (tests only). */
  public static Flyway testFlyway() {
    return Flyway.configure()
        .dataSource(testJdbcUrl(), migratorUser(), settings().require(DbSettings.MIGRATOR_PASSWORD))
        .schemas(SCHEMA)
        .locations("classpath:db/migration")
        .cleanDisabled(false)
        .load();
  }

  /** Drops every object in the test schema and applies all migrations from scratch. */
  public static void cleanAndMigrate() {
    Flyway flyway = testFlyway();
    flyway.clean();
    flyway.migrate();
  }
}
