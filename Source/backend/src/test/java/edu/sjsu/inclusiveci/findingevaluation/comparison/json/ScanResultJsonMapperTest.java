package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Finding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetExecution;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Round-trip tests for task 4.2. Broader parsing and mapping tests come in task 4.4. Contract files
 * are read in place through {@link ContractFiles}.
 */
class ScanResultJsonMapperTest {

  private static ContractSchemas schemas;
  @BeforeAll
  static void load() {
    schemas = ContractFiles.schemas();
  }
  private static JsonNode example(String name) {
    return ContractFiles.example(name);
  }
  private static void assertRoundTrips(JsonNode tree) {
    ScanResult mapped = ScanResultJsonMapper.fromTree(tree);
    ObjectNode written = ScanResultJsonMapper.toTree(mapped);
    assertEquals(tree, written, "toTree(fromTree(tree)) equals tree");
    assertEquals(mapped, ScanResultJsonMapper.fromTree(written), "fromTree(toTree(x)) equals x");
    // Re-parsing the written text gives the same tree (number node types match the parser).
    assertEquals(tree, StrictJson.parse(written.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "valid-clean-base.json",
        "valid-button-regression.json",
        "valid-incomplete-missing-target.json",
        "valid-keyboard-failure.json"
      })
  void validExamplesRoundTrip(String name) {
    assertRoundTrips(example(name));
  }

  /**
   * Derives from {@code valid-keyboard-failure} a schema-conformant document that uses every optional
   * member at least once and also omits each one at least once.
   */
  static ObjectNode fullOptionalDocument() {
    ObjectNode doc = (ObjectNode) example("valid-keyboard-failure.json");
    // Repository id beyond int range exercises long mapping.
    ((ObjectNode) doc.get("repository")).put("id", 5_000_000_000L);
    doc.put("runStatus", "INCOMPLETE");
    ArrayNode targets = (ArrayNode) doc.get("targets");

    // payment-button/default: EXECUTION_ERROR with error, ERROR and NOT_RUN checks with errors.
    ObjectNode errored = (ObjectNode) targets.get(0);
    errored.put("status", "EXECUTION_ERROR");
    errored.putObject("error").put("code", "NAVIGATION_TIMEOUT").put("message", "Timed out.");
    ObjectNode axe = (ObjectNode) errored.get("checks").get(0);
    axe.put("status", "ERROR");
    axe.putObject("error").put("code", "AXE_CRASHED").put("message", "axe threw.");
    ObjectNode keyboard = (ObjectNode) errored.get("checks").get(1);
    keyboard.put("status", "NOT_RUN");
    keyboard.putObject("error").put("code", "SKIPPED").put("message", "Not attempted.");

    // help-tooltip/default: NOT_RUN without timestamps.
    ObjectNode notRun = (ObjectNode) targets.get(2);
    notRun.put("status", "NOT_RUN");
    notRun.remove("startedAt");
    notRun.remove("completedAt");
    notRun.putObject("error").put("code", "NOT_RUN").put("message", "Run aborted.");
    ((ArrayNode) notRun.get("checks")).removeAll();

    ArrayNode findings = (ArrayNode) doc.get("findings");
    ((ObjectNode) findings.get(0)).put("helpUrl", "https://dequeuniversity.com/rules/axe/4.14/label");
    ((ObjectNode) findings.get(1)).put("selector", "[data-testid=\"tooltip-trigger\"]");
    ObjectNode unmapped = findings.addObject();
    unmapped.put("findingType", "AXE_RULE");
    unmapped.put("componentId", "legacy-debt");
    unmapped.put("stateId", "default");
    unmapped.put("ruleId", "color-contrast");
    unmapped.put("targetMapping", "UNMAPPED");
    unmapped.put("occurrence", 2);
    unmapped.put("impact", "serious");
    unmapped.put("message", "Elements must meet minimum color contrast ratio thresholds");
    unmapped.put("selector", ".legacy > span");
    unmapped.putArray("evidenceRefs").add("artifacts/head/legacy-debt/default/axe.json").add("a/b.png");
    return doc;
  }

  @Test
  void fullOptionalDocumentIsSchemaConformantAndRoundTrips() {
    ObjectNode doc = fullOptionalDocument();
    assertEquals(List.of(), SchemaConformance.violations(doc, schemas.scanResult()));
    assertRoundTrips(doc);

    ScanResult r = ScanResultJsonMapper.fromTree(doc);
    assertEquals(5_000_000_000L, r.repository().id());
    assertEquals("example-org/example-components", r.repository().fullName());
    assertEquals(1280, r.environment().viewportWidth());
    assertEquals(800, r.environment().viewportHeight());
    assertEquals("en-US", r.environment().locale());

    TargetExecution errored = r.targets().get(0);
    assertEquals(TargetStatus.EXECUTION_ERROR, errored.status());
    assertEquals("NAVIGATION_TIMEOUT", errored.error().code());
    assertEquals(CheckStatus.ERROR, errored.checks().get(0).status());
    assertEquals("AXE_CRASHED", errored.checks().get(0).error().code());
    assertNull(errored.checks().get(0).scenarioId());
    assertEquals("payment-button-keyboard-activation", errored.checks().get(1).scenarioId());

    TargetExecution notRun = r.targets().get(2);
    assertNull(notRun.startedAt());
    assertNull(notRun.completedAt());
    assertEquals(List.of(), notRun.checks());
    assertNull(r.targets().get(1).error());

    Finding label = r.findings().get(0);
    assertEquals("https://dequeuniversity.com/rules/axe/4.14/label", label.helpUrl());
    assertNull(label.scenarioId());
    assertNull(label.expected());
    Finding kb = r.findings().get(1);
    assertNull(kb.ruleId());
    assertNull(kb.helpUrl());
    assertTrue(kb.expected().startsWith("Keyboard focus"));
    assertTrue(kb.observed().startsWith("No element"));
    assertEquals(Impact.UNKNOWN, kb.impact());
    Finding um = r.findings().get(2);
    assertEquals(TargetMapping.UNMAPPED, um.targetMapping());
    assertNull(um.stableTargetId());
    assertEquals(Impact.SERIOUS, um.impact());
    assertEquals(List.of("artifacts/head/legacy-debt/default/axe.json", "a/b.png"), um.evidenceRefs());
  }

  @Test
  void absentOptionalMembersStayAbsent() {
    ObjectNode written =
        ScanResultJsonMapper.toTree(ScanResultJsonMapper.fromTree(fullOptionalDocument()));
    JsonNode completed = written.get("targets").get(1);
    assertFalse(completed.has("error"));
    JsonNode notRun = written.get("targets").get(2);
    assertFalse(notRun.has("startedAt"));
    assertFalse(notRun.has("completedAt"));
    JsonNode unmapped = written.get("findings").get(2);
    assertFalse(unmapped.has("stableTargetId"));
    assertFalse(unmapped.has("helpUrl"));
    assertFalse(unmapped.has("scenarioId"));
    assertTrue(written.get("repository").get("id").isLong());
    assertTrue(written.get("attempt").isInt());
  }

  @Test
  void unexpectedShapesFailWithPointer() {
    ObjectNode missing = (ObjectNode) example("valid-clean-base.json");
    missing.remove("side");
    assertEquals("/side", mappingError(missing).pointer());

    ObjectNode wrongType = (ObjectNode) example("valid-clean-base.json");
    ((ObjectNode) wrongType.get("environment").get("viewport")).put("width", "1280");
    assertEquals("/environment/viewport/width", mappingError(wrongType).pointer());

    ObjectNode fractional = (ObjectNode) example("valid-clean-base.json");
    fractional.put("attempt", 1.5);
    assertEquals("/attempt", mappingError(fractional).pointer());

    ObjectNode nullOptional = (ObjectNode) example("valid-clean-base.json");
    ((ObjectNode) nullOptional.get("targets").get(0)).putNull("startedAt");
    assertEquals("/targets/0/startedAt", mappingError(nullOptional).pointer());

    ObjectNode unknown = (ObjectNode) example("valid-clean-base.json");
    ((ObjectNode) unknown.get("toolchain")).put("extra", true);
    assertEquals("/toolchain/extra", mappingError(unknown).pointer());

    ObjectNode badEnum = (ObjectNode) example("valid-clean-base.json");
    badEnum.put("runStatus", "complete");
    assertEquals("/runStatus", mappingError(badEnum).pointer());

    ObjectNode badImpact = (ObjectNode) example("valid-button-regression.json");
    ((ObjectNode) badImpact.get("findings").get(0)).put("impact", "CRITICAL");
    assertEquals("/findings/0/impact", mappingError(badImpact).pointer());

    assertEquals("", mappingError(StrictJson.parse("[]".getBytes())).pointer());
  }

  private static ScanResultMappingException mappingError(JsonNode tree) {
    return assertThrows(ScanResultMappingException.class, () -> ScanResultJsonMapper.fromTree(tree));
  }
}
