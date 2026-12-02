package edu.sjsu.inclusiveci;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Database settings ({@code INCLUSIVECI_DB_*}) merged from a local env file and the real
 * environment (Req 2.4). Plain Java so that tests and the application share one loader.
 *
 * <p>The file is {@code $INCLUSIVECI_DB_ENV_FILE}, or {@code ~/.config/inclusiveci/backend-db.env}
 * when that variable is unset. Lines are {@code KEY=VALUE}; blank lines and {@code #} comments are
 * ignored, an optional leading {@code export } and matching surrounding quotes are stripped, and
 * only {@code INCLUSIVECI_DB_*} keys are accepted. Non-blank environment variables override file
 * values. Values never appear in exceptions or {@link #toString()}; problems name keys, line
 * numbers or the file path only.
 */
public final class DbSettings {
  public static final String PREFIX = "INCLUSIVECI_DB_";
  public static final String ENV_FILE_VARIABLE = "INCLUSIVECI_DB_ENV_FILE";
  public static final String HOST = "INCLUSIVECI_DB_HOST";
  public static final String PORT = "INCLUSIVECI_DB_PORT";
  public static final String NAME = "INCLUSIVECI_DB_NAME";
  public static final String TEST_NAME = "INCLUSIVECI_DB_TEST_NAME";
  public static final String MIGRATOR_USER = "INCLUSIVECI_DB_MIGRATOR_USER";
  public static final String MIGRATOR_PASSWORD = "INCLUSIVECI_DB_MIGRATOR_PASSWORD";
  public static final String APP_USER = "INCLUSIVECI_DB_APP_USER";
  public static final String APP_PASSWORD = "INCLUSIVECI_DB_APP_PASSWORD";
  public static final List<String> REQUIRED_KEYS =
      List.of(HOST, PORT, NAME, TEST_NAME, MIGRATOR_USER, MIGRATOR_PASSWORD, APP_USER, APP_PASSWORD);

  private final Map<String, String> values;

  private DbSettings(Map<String, String> values) {
    this.values = Collections.unmodifiableMap(new TreeMap<>(values));
  }

  /** Loads from the process environment and the user's home directory. */
  public static DbSettings load() {
    return load(System.getenv(), Path.of(System.getProperty("user.home")));
  }

  /**
   * Loads from {@code env} and the env file. A file named by {@code INCLUSIVECI_DB_ENV_FILE} must
   * exist; the default file is optional.
   */
  public static DbSettings load(Map<String, String> env, Path home) {
    String explicit = env.get(ENV_FILE_VARIABLE);
    Path file;
    boolean required;
    if (explicit != null && !explicit.isBlank()) {
      file = Path.of(explicit.strip());
      required = true;
    } else {
      file = home.resolve(".config/inclusiveci/backend-db.env");
      required = false;
    }
    Map<String, String> merged = new LinkedHashMap<>();
    if (Files.isRegularFile(file)) {
      merged.putAll(parse(readLines(file), file));
    } else if (required) {
      throw new IllegalStateException(ENV_FILE_VARIABLE + " names a file that does not exist: " + file);
    }
    env.forEach(
        (k, v) -> {
          if (k.startsWith(PREFIX) && !k.equals(ENV_FILE_VARIABLE) && v != null && !v.isBlank()) {
            merged.put(k, v);
          }
        });
    return new DbSettings(merged);
  }

  private static List<String> readLines(Path file) {
    try {
      return Files.readAllLines(file, StandardCharsets.UTF_8);
    } catch (IOException e) {
      // The JDK message carries the path only, never file contents.
      throw new UncheckedIOException("cannot read database settings file " + file, e);
    }
  }

  /** Parses env-file lines; {@code source} is used only in error messages. */
  static Map<String, String> parse(List<String> lines, Object source) {
    Map<String, String> out = new LinkedHashMap<>();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i).strip();
      if (line.isEmpty() || line.startsWith("#")) continue;
      if (line.startsWith("export ")) line = line.substring("export ".length()).strip();
      int eq = line.indexOf('=');
      if (eq <= 0) {
        throw new IllegalArgumentException(
            "malformed line " + (i + 1) + " in " + source + " (expected KEY=VALUE)");
      }
      String key = line.substring(0, eq).strip();
      if (!key.startsWith(PREFIX) || key.equals(ENV_FILE_VARIABLE)) continue;
      String value = unquote(line.substring(eq + 1).strip());
      if (!value.isEmpty()) out.put(key, value);
    }
    return out;
  }

  private static String unquote(String v) {
    if (v.length() >= 2) {
      char first = v.charAt(0);
      if ((first == '"' || first == '\'') && v.charAt(v.length() - 1) == first) {
        return v.substring(1, v.length() - 1);
      }
    }
    return v;
  }

  public Optional<String> get(String key) {
    return Optional.ofNullable(values.get(key));
  }

  /** Returns the value or throws naming only the missing key. */
  public String require(String key) {
    String v = values.get(key);
    if (v == null) throw new IllegalStateException("missing database setting: " + key);
    return v;
  }

  /** Required keys that have no value, in {@link #REQUIRED_KEYS} order. */
  public List<String> missingKeys() {
    List<String> missing = new ArrayList<>();
    for (String k : REQUIRED_KEYS) if (!values.containsKey(k)) missing.add(k);
    return missing;
  }

  /** Returns {@code this} if every required key is present, else throws naming the missing keys. */
  public DbSettings requireAll() {
    List<String> missing = missingKeys();
    if (!missing.isEmpty()) {
      throw new IllegalStateException(
          "missing database settings "
              + missing
              + " (set them in the environment or in the file named by "
              + ENV_FILE_VARIABLE
              + ", default ~/.config/inclusiveci/backend-db.env)");
    }
    return this;
  }

  /** JDBC URL for database {@code databaseName} on the configured host and port. */
  public String jdbcUrl(String databaseName) {
    return "jdbc:postgresql://" + require(HOST) + ":" + require(PORT) + "/" + databaseName;
  }

  /** All loaded values (for building a property source); never log this map. */
  public Map<String, String> asMap() {
    return values;
  }

  @Override
  public String toString() {
    return "DbSettings[keys=" + values.keySet() + "]";
  }
}
