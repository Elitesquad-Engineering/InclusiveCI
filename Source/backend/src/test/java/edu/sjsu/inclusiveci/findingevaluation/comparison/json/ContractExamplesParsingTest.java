package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Error;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SchemaConformance.SchemaViolation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Task 4.4: the contract examples through strict parsing, schema conformance, and mapping, driven by
 * {@code examples/invalid/expectations.json}. Semantic-layer invalid examples are schema-conformant
 * and mappable here; their rejection by the evidence validator is task 5.
 */
class ContractExamplesParsingTest {

  /**
   * Ajv keyword in {@code expectations.json} to the keyword networknt reports for the same failure.
   * Only spelling differs; every other keyword is expected verbatim.
   */
  private static final Map<String, String> AJV_TO_NETWORKNT_KEYWORD = Map.of("false schema", "false");

  private static final List<String> SCHEMA_LAYER =
      List.of(
          "invalid-unsupported-schema-version.json",
          "invalid-malformed-sha.json",
          "invalid-missing-side.json",
          "invalid-error-on-completed-target.json",
          "invalid-unknown-property.json");

  private static final List<String> SEMANTIC_LAYER =
      List.of(
          "invalid-missing-coverage.json",
          "invalid-finding-on-non-completed-target.json",
          "invalid-duplicate-occurrence.json",
          "invalid-missing-keyboard-check.json",
          "invalid-check-error-on-completed-target.json",
          "invalid-failed-check-without-finding.json");

  static Stream<String> validExamples() {
    return ContractFiles.VALID_EXAMPLES.stream();
  }

  static Stream<String> schemaLayer() {
    return SCHEMA_LAYER.stream();
  }

  static Stream<String> semanticLayer() {
    return SEMANTIC_LAYER.stream();
  }

  private static List<Problem> problems(JsonNode doc, Side side) {
    return SchemaConformance.check(doc, ContractFiles.schemas().scanResult(), side);
  }

  @Test
  void expectationsListExactlyTheFiveSchemaAndSixSemanticExamples() {
    ObjectNode expectations = ContractFiles.invalidExpectations();
    List<String> schema = new ArrayList<>();
    List<String> semantic = new ArrayList<>();
    expectations
        .properties()
        .forEach(
            e -> {
              String layer = e.getValue().get("layer").textValue();
              (layer.equals("schema") ? schema : semantic).add(e.getKey());
              assertTrue(layer.equals("schema") || layer.equals("semantic"), e.getKey());
            });
    assertEquals(SCHEMA_LAYER.stream().sorted().toList(), schema.stream().sorted().toList());
    assertEquals(SEMANTIC_LAYER.stream().sorted().toList(), semantic.stream().sorted().toList());
    String[] files = ContractFiles.dir().resolve("examples/invalid").toFile().list();
    assertEquals(
        Stream.concat(Stream.of("expectations.json"), Stream.concat(schema.stream(), semantic.stream()))
            .sorted()
            .toList(),
        Arrays.stream(files).sorted().toList(),
        "every invalid example has an expectation");
  }

  @ParameterizedTest
  @MethodSource("validExamples")
  void validExampleParsesConformsMapsAndRoundTrips(String name) {
    ObjectNode tree = ContractFiles.example(name);
    Side side = Side.valueOf(tree.get("side").textValue());
    assertEquals(List.of(), problems(tree, side));
    ScanResult mapped = ScanResultJsonMapper.fromTree(tree);
    assertEquals(side, mapped.side());
    assertEquals(tree.get("runId").textValue(), mapped.runId());
    assertEquals(tree.get("targets").size(), mapped.targets().size());
    assertEquals(tree.get("findings").size(), mapped.findings().size());
    assertEquals(tree, ScanResultJsonMapper.toTree(mapped), "round-trip to an equal tree");
  }

  @ParameterizedTest
  @MethodSource("schemaLayer")
  void schemaLayerInvalidExampleFailsAtExpectedPointerAndKeyword(String name) {
    JsonNode expectation = ContractFiles.invalidExpectations().get(name);
    String pointer = expectation.get("instancePath").textValue();
    String ajvKeyword = expectation.get("keyword").textValue();
    String keyword = AJV_TO_NETWORKNT_KEYWORD.getOrDefault(ajvKeyword, ajvKeyword);
    JsonNode doc = ContractFiles.example("invalid/" + name);

    List<SchemaViolation> violations =
        SchemaConformance.violations(doc, ContractFiles.schemas().scanResult());
    assertTrue(
        violations.stream().anyMatch(v -> v.pointer().equals(pointer) && v.keyword().equals(keyword)),
        name + " expected " + keyword + " at '" + pointer + "', got " + violations);

    for (Side side : Side.values()) {
      List<Problem> problems = problems(doc, side);
      assertTrue(
          problems.contains(
              new Problem(SchemaConformance.INPUT_SCHEMA_INVALID, pointer, side, null, null, null)),
          name + " " + side + " -> " + problems);
      assertTrue(
          problems.stream()
              .allMatch(p -> p.code().equals(SchemaConformance.INPUT_SCHEMA_INVALID) && p.side() == side),
          problems.toString());
    }

    // Named property for required / additionalProperties failures.
    String property =
        expectation.has("missingProperty")
            ? expectation.get("missingProperty").textValue()
            : expectation.has("additionalProperty")
                ? expectation.get("additionalProperty").textValue()
                : null;
    if (property != null) {
      List<Error> errors = ContractFiles.schemas().scanResult().validate(doc);
      assertTrue(
          errors.stream()
              .anyMatch(
                  e ->
                      keyword.equals(e.getKeyword())
                          && pointer.equals(String.valueOf(e.getInstanceLocation()))
                          && property.equals(e.getProperty())),
          name + " expected property " + property + " -> " + errors);
    }
  }

  @Test
  void falseSchemaKeywordMappingIsExplicitAndUsed() {
    assertEquals(
        "false schema",
        ContractFiles.invalidExpectations()
            .get("invalid-error-on-completed-target.json")
            .get("keyword")
            .textValue());
    assertEquals(Map.of("false schema", "false"), AJV_TO_NETWORKNT_KEYWORD);
  }

  @ParameterizedTest
  @MethodSource("semanticLayer")
  void semanticLayerInvalidExampleConformsAndMaps(String name) {
    ObjectNode tree = ContractFiles.example("invalid/" + name);
    Side side = Side.valueOf(tree.get("side").textValue());
    assertEquals(List.of(), problems(tree, side), name);
    ScanResult mapped = ScanResultJsonMapper.fromTree(tree);
    assertEquals(tree, ScanResultJsonMapper.toTree(mapped), name);
  }

  @Test
  void duplicateKeyInAContractExampleIsUnparsable() {
    String text = new String(ContractFiles.read("examples/valid-clean-base.json"), StandardCharsets.UTF_8);
    int brace = text.indexOf('{');
    String duplicated = text.substring(0, brace + 1) + "\"side\":\"HEAD\"," + text.substring(brace + 1);
    assertTrue(duplicated.contains("\"side\": \"BASE\"") || duplicated.contains("\"side\":\"BASE\""));
    assertThrows(
        UnparsableJsonException.class,
        () -> StrictJson.parse(duplicated.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void nonJsonAndTruncatedExamplesAreUnparsable() {
    byte[] bytes = ContractFiles.read("examples/valid-button-regression.json");
    byte[] truncated = Arrays.copyOf(bytes, bytes.length / 2);
    assertThrows(UnparsableJsonException.class, () -> StrictJson.parse(truncated));
    assertThrows(
        UnparsableJsonException.class,
        () -> StrictJson.parse("schemaVersion: 2.0.0".getBytes(StandardCharsets.UTF_8)));
    assertFalse(StrictJson.parse(bytes).isMissingNode());
  }
}
