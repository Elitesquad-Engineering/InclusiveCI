package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Test helper that reads {@code Source/contracts} files in place. The directory comes from the
 * {@code inclusiveci.contractsDir} system property, which Surefire sets to {@code
 * ${project.basedir}/../contracts}. Nothing is copied; callers mutate only the returned trees.
 */
public final class ContractFiles {
  public static final String PROPERTY = "inclusiveci.contractsDir";

  /** The four valid contract examples, file names under {@code examples/}. */
  public static final List<String> VALID_EXAMPLES =
      List.of(
          "valid-clean-base.json",
          "valid-button-regression.json",
          "valid-incomplete-missing-target.json",
          "valid-keyboard-failure.json");

  private static ContractSchemas schemas;

  private ContractFiles() {}

  /** The contracts directory; fails if the system property is missing or not a directory. */
  public static Path dir() {
    String value = System.getProperty(PROPERTY);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(PROPERTY + " must be set");
    }
    Path dir = Path.of(value);
    if (!Files.isDirectory(dir)) {
      throw new IllegalStateException(PROPERTY + " is not a directory: " + dir);
    }
    return dir;
  }

  /** Exact bytes of a file relative to the contracts directory. */
  public static byte[] read(String relative) {
    try {
      return Files.readAllBytes(dir().resolve(relative));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Strictly parsed tree of a file relative to the contracts directory. */
  public static JsonNode tree(String relative) {
    return StrictJson.parse(read(relative));
  }

  /** Fresh mutable tree of {@code examples/<name>}; use {@code invalid/<name>} for invalid ones. */
  public static ObjectNode example(String name) {
    return (ObjectNode) tree("examples/" + name);
  }

  /** {@code examples/invalid/expectations.json}. */
  public static ObjectNode invalidExpectations() {
    return (ObjectNode) tree("examples/invalid/expectations.json");
  }

  /** Exact bytes of {@code target-manifest.json}. */
  public static byte[] manifestBytes() {
    return read("target-manifest.json");
  }

  /** Both contract schemas, compiled once per test JVM. */
  public static synchronized ContractSchemas schemas() {
    if (schemas == null) {
      schemas =
          ContractSchemas.load(read("scan-result.schema.json"), read("target-manifest.schema.json"));
    }
    return schemas;
  }
}
