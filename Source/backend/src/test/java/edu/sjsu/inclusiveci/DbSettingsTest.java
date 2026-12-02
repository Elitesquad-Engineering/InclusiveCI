package edu.sjsu.inclusiveci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** Env-file loader for INCLUSIVECI_DB_* settings (Req 2.4). Dummy values only. */
class DbSettingsTest {
  @TempDir Path tmp;

  private static final String FILE =
      String.join(
          "\n",
          "# local database settings",
          "",
          "INCLUSIVECI_DB_HOST=dummy-host",
          "export INCLUSIVECI_DB_PORT=6543",
          "INCLUSIVECI_DB_NAME=\"dummy_dev\"",
          "INCLUSIVECI_DB_TEST_NAME='dummy_test'",
          "  INCLUSIVECI_DB_MIGRATOR_USER = dummy_migrator  ",
          "INCLUSIVECI_DB_MIGRATOR_PASSWORD=pw-mig=with=equals",
          "INCLUSIVECI_DB_APP_USER=dummy_app",
          "INCLUSIVECI_DB_APP_PASSWORD=pw-app-secret",
          "OTHER_SECRET=not-accepted",
          "INCLUSIVECI_DB_ENV_FILE=/ignored",
          "INCLUSIVECI_DB_EMPTY=");

  private Path write(String content) throws IOException {
    Path f = tmp.resolve("backend-db.env");
    Files.writeString(f, content, StandardCharsets.UTF_8);
    return f;
  }

  private DbSettings loadFile(Path f, Map<String, String> extraEnv) {
    Map<String, String> env = new java.util.HashMap<>(extraEnv);
    env.put(DbSettings.ENV_FILE_VARIABLE, f.toString());
    return DbSettings.load(env, tmp.resolve("no-home"));
  }

  @Test
  void parsesKeyValueLinesQuotesExportAndComments() throws IOException {
    DbSettings s = loadFile(write(FILE), Map.of()).requireAll();
    assertEquals("dummy-host", s.require(DbSettings.HOST));
    assertEquals("6543", s.require(DbSettings.PORT));
    assertEquals("dummy_dev", s.require(DbSettings.NAME));
    assertEquals("dummy_test", s.require(DbSettings.TEST_NAME));
    assertEquals("dummy_migrator", s.require(DbSettings.MIGRATOR_USER));
    assertEquals("pw-mig=with=equals", s.require(DbSettings.MIGRATOR_PASSWORD));
    assertEquals("jdbc:postgresql://dummy-host:6543/dummy_test", s.jdbcUrl(s.require(DbSettings.TEST_NAME)));
    assertEquals(DbSettings.REQUIRED_KEYS.stream().sorted().toList(), List.copyOf(s.asMap().keySet()));
  }

  @Test
  void realEnvironmentOverridesFileValuesAndOnlyDbKeysAreAccepted() throws IOException {
    DbSettings s =
        loadFile(write(FILE), Map.of("INCLUSIVECI_DB_HOST", "env-host", "INCLUSIVECI_DB_PORT", " ", "PATH", "/bin"));
    assertEquals("env-host", s.require(DbSettings.HOST));
    assertEquals("6543", s.require(DbSettings.PORT), "blank env value does not override");
    assertFalse(s.get("OTHER_SECRET").isPresent());
    assertFalse(s.get("PATH").isPresent());
    assertFalse(s.get(DbSettings.ENV_FILE_VARIABLE).isPresent());
    assertFalse(s.get("INCLUSIVECI_DB_EMPTY").isPresent());
  }

  @Test
  void environmentAloneIsEnoughWhenTheDefaultFileIsAbsent() {
    DbSettings s = DbSettings.load(Map.of("INCLUSIVECI_DB_HOST", "h"), tmp.resolve("empty-home"));
    assertEquals("h", s.require(DbSettings.HOST));
  }

  @Test
  void defaultFileIsReadFromHome() throws IOException {
    Path home = tmp.resolve("home");
    Path dir = Files.createDirectories(home.resolve(".config/inclusiveci"));
    Files.writeString(dir.resolve("backend-db.env"), "INCLUSIVECI_DB_HOST=from-default\n");
    assertEquals("from-default", DbSettings.load(Map.of(), home).require(DbSettings.HOST));
  }

  @Test
  void missingKeysAreReportedByNameWithoutValues() throws IOException {
    Path f = write("INCLUSIVECI_DB_HOST=dummy-host\nINCLUSIVECI_DB_APP_PASSWORD=pw-app-secret\n");
    DbSettings s = loadFile(f, Map.of());
    IllegalStateException e = assertThrows(IllegalStateException.class, s::requireAll);
    for (String k : List.of(DbSettings.PORT, DbSettings.NAME, DbSettings.TEST_NAME, DbSettings.MIGRATOR_USER,
        DbSettings.MIGRATOR_PASSWORD, DbSettings.APP_USER)) {
      assertTrue(e.getMessage().contains(k), k);
    }
    assertFalse(e.getMessage().contains("pw-app-secret"));
    assertFalse(e.getMessage().contains("dummy-host"));
    IllegalStateException one = assertThrows(IllegalStateException.class, () -> s.require(DbSettings.PORT));
    assertEquals("missing database setting: " + DbSettings.PORT, one.getMessage());
  }

  @Test
  void toStringAndErrorsNeverContainValues() throws IOException {
    DbSettings s = loadFile(write(FILE), Map.of());
    String text = s.toString();
    assertTrue(text.contains(DbSettings.APP_PASSWORD));
    for (String v : s.asMap().values()) assertFalse(text.contains(v), "value leaked into toString");

    IllegalArgumentException bad =
        assertThrows(IllegalArgumentException.class, () -> loadFile(write("INCLUSIVECI_DB_HOST=x\npw-secret-line\n"), Map.of()));
    assertTrue(bad.getMessage().contains("line 2"), bad.getMessage());
    assertFalse(bad.getMessage().contains("pw-secret-line"));
  }

  @Test
  void explicitlyNamedFileMustExist() {
    Map<String, String> env = Map.of(DbSettings.ENV_FILE_VARIABLE, tmp.resolve("absent.env").toString());
    IllegalStateException e = assertThrows(IllegalStateException.class, () -> DbSettings.load(env, tmp));
    assertTrue(e.getMessage().contains("absent.env"));
  }

  @Test
  void environmentPostProcessorResolvesApplicationPlaceholdersAfterSystemEnvironment() throws IOException {
    StandardEnvironment environment = new StandardEnvironment();
    // isolate from the developer's real environment so only the dummy file values are visible
    String sysEnv = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    environment.getPropertySources().replace(sysEnv, new MapPropertySource(sysEnv, Map.of()));
    DbSettingsEnvironmentPostProcessor.apply(environment, loadFile(write(FILE), Map.of()));
    List<String> order = environment.getPropertySources().stream().map(p -> p.getName()).toList();
    assertEquals(
        order.indexOf(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME) + 1,
        order.indexOf(DbSettingsEnvironmentPostProcessor.SOURCE_NAME));
    assertEquals(
        "jdbc:postgresql://dummy-host:6543/dummy_dev",
        environment.resolveRequiredPlaceholders(
            "jdbc:postgresql://${INCLUSIVECI_DB_HOST}:${INCLUSIVECI_DB_PORT}/${INCLUSIVECI_DB_NAME}"));
    assertEquals("dummy_app", environment.resolveRequiredPlaceholders("${INCLUSIVECI_DB_APP_USER}"));
    assertEquals("dummy_migrator", environment.resolveRequiredPlaceholders("${INCLUSIVECI_DB_MIGRATOR_USER}"));
  }

  @Test
  void environmentPostProcessorAddsNothingWithoutSettings() {
    StandardEnvironment environment = new StandardEnvironment();
    DbSettingsEnvironmentPostProcessor.apply(environment, DbSettings.load(Map.of(), tmp.resolve("none")));
    assertFalse(environment.getPropertySources().contains(DbSettingsEnvironmentPostProcessor.SOURCE_NAME));
  }
}
