package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SchemaConformance.SchemaViolation;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Smoke checks for task 4.1: Draft 2020-12 compilation of the real contract schemas, format
 * assertion for {@code uuid}, {@code date-time}, {@code uri}, and correct handling of the schemas'
 * {@code $ref}, {@code if/then/else}, false schemas, and patterns. The format tests together form
 * T16 (task 4.6, Req 3.14): each malformed value gives exactly one {@code format} violation at its
 * pointer, and well-formed values and edge cases the contract accepts conform. Contract files are read in place through {@link ContractFiles}. Example
 * conformance and the schema-layer invalid examples are covered by {@link
 * ContractExamplesParsingTest}.
 */
class SchemaConformanceSmokeTest {

  private static ContractSchemas schemas;
  @BeforeAll
  static void load() {
    schemas = ContractFiles.schemas();
  }
  private static byte[] read(String relative) {
    return ContractFiles.read(relative);
  }
  private static JsonNode example(String name) {
    return ContractFiles.example(name);
  }
  private static List<SchemaViolation> scanViolations(JsonNode doc) {
    return SchemaConformance.violations(doc, schemas.scanResult());
  }

  @Test
  void trustedManifestConforms() {
    assertEquals(
        List.of(),
        SchemaConformance.violations(
            StrictJson.parse(read("target-manifest.json")), schemas.manifest()));
  }

  @Test
  void malformedUuidFailsFormat() {
    ObjectNode doc = (ObjectNode) example("valid-button-regression.json");
    doc.put("runId", "not-a-uuid");
    assertOnlyFormatAt(doc, "/runId");
  }

  @Test
  void malformedDateTimeFailsFormat() {
    ObjectNode doc = (ObjectNode) example("valid-button-regression.json");
    doc.put("startedAt", "2026-13-45T25:61:00Z");
    assertOnlyFormatAt(doc, "/startedAt");
  }

  @Test
  void malformedUriFailsFormat() {
    ObjectNode doc = (ObjectNode) example("valid-button-regression.json");
    int index = -1;
    for (int i = 0; i < doc.get("findings").size(); i++) {
      if (doc.get("findings").get(i).has("helpUrl")) {
        index = i;
        break;
      }
    }
    assertTrue(index >= 0, "example has a finding with helpUrl");
    // Matches the schema pattern ^https:// so only the uri format can reject it.
    ((ObjectNode) doc.get("findings").get(index)).put("helpUrl", "https://exa mple.com");
    assertOnlyFormatAt(doc, "/findings/" + index + "/helpUrl");
  }

  // ---- T16 (task 4.6): remaining format-assertion cases. The malformed runId, run startedAt,
  // and helpUrl cases above are part of T16 and are not repeated here.

  private static final String TARGET_COMPLETED_AT = "/targets/0/completedAt";
  private static final String HELP_URL = "/findings/1/helpUrl";

  private static ObjectNode regression() {
    ObjectNode doc = ContractFiles.example("valid-button-regression.json");
    assertTrue(doc.at(TARGET_COMPLETED_AT).isTextual(), "example target 0 has completedAt");
    assertTrue(doc.at(HELP_URL).isTextual(), "example finding 1 has helpUrl");
    return doc;
  }

  private static void set(ObjectNode doc, String pointer, String value) {
    int slash = pointer.lastIndexOf('/');
    ((ObjectNode) doc.at(pointer.substring(0, slash))).put(pointer.substring(slash + 1), value);
  }

  private static void assertConforms(ObjectNode doc) {
    assertEquals(List.of(), scanViolations(doc));
  }

  @Test
  void malformedTargetCompletedAtFailsFormat() {
    ObjectNode doc = regression();
    set(doc, TARGET_COMPLETED_AT, "2026-11-25T18:05:65Z");
    assertOnlyFormatAt(doc, TARGET_COMPLETED_AT);
  }

  @Test
  void wellFormedReplacementValuesConform() {
    ObjectNode doc = regression();
    set(doc, "/runId", "0f8fad5b-d9cb-469f-a165-70867728950e");
    set(doc, "/startedAt", "2026-01-02T03:04:05Z");
    set(doc, TARGET_COMPLETED_AT, "2026-01-02T03:04:06Z");
    set(doc, HELP_URL, "https://example.com/rules/button-name");
    assertConforms(doc);
  }

  @Test
  void uppercaseHexUuidIsAccepted() {
    ObjectNode doc = regression();
    set(doc, "/runId", "0F8FAD5B-D9CB-469F-A165-70867728950E");
    assertConforms(doc);
  }

  @Test
  void uuidWithWrongGroupLengthFailsFormat() {
    ObjectNode doc = regression();
    set(doc, "/runId", "0f8fad5b-d9cb-469f-a165-70867728950");
    assertOnlyFormatAt(doc, "/runId");
  }

  @Test
  void dateTimeWithOffsetAndFractionalSecondsIsAccepted() {
    ObjectNode doc = regression();
    set(doc, "/startedAt", "2026-11-25T23:35:00+05:30");
    set(doc, TARGET_COMPLETED_AT, "2026-11-25T18:05:05.123Z");
    assertConforms(doc);
  }

  @Test
  void dateTimeWithoutOffsetFailsFormat() {
    ObjectNode doc = regression();
    set(doc, "/startedAt", "2026-11-25T18:05:00");
    assertOnlyFormatAt(doc, "/startedAt");
  }

  @Test
  void uriWithQueryAndFragmentIsAccepted() {
    ObjectNode doc = regression();
    set(doc, HELP_URL, "https://dequeuniversity.com/rules/axe/4.14/button-name?lang=en#fix");
    assertConforms(doc);
  }

  private static void assertOnlyFormatAt(JsonNode doc, String pointer) {
    List<SchemaViolation> violations = scanViolations(doc);
    assertEquals(1, violations.size(), violations.toString());
    assertEquals(pointer, violations.get(0).pointer());
    assertEquals("format", violations.get(0).keyword());
    assertEquals(
        List.of(new Problem("INPUT_SCHEMA_INVALID", pointer, Side.HEAD, null, null, null)),
        SchemaConformance.check(doc, schemas.scanResult(), Side.HEAD));
  }

  @Test
  void rejectsNonDraft202012Schema() {
    byte[] draft7 =
        "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\"}"
            .getBytes(StandardCharsets.UTF_8);
    TrustedConfigurationException e =
        assertThrows(
            TrustedConfigurationException.class,
            () -> ContractSchemas.load(draft7, read("target-manifest.schema.json")));
    assertEquals(TrustedConfigurationException.CONTRACT_SCHEMA_INVALID, e.code());
  }

  @Test
  void rejectsUnparsableSchemaBytes() {
    TrustedConfigurationException e =
        assertThrows(
            TrustedConfigurationException.class,
            () ->
                ContractSchemas.load(
                    read("scan-result.schema.json"), "{".getBytes(StandardCharsets.UTF_8)));
    assertEquals(TrustedConfigurationException.CONTRACT_SCHEMA_INVALID, e.code());
  }
}
