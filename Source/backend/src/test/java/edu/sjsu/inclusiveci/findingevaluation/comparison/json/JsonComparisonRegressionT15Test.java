package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonEngine;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonRequest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T15 regression: a FAILED check whose finding was dropped is never turned into RESOLVED. The
 * contradictory side is rejected by the adapter before the engine runs (Req 3.9, 4.15, 4.16,
 * 4.17, 14.4).
 */
class JsonComparisonRegressionT15Test {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String CODE = EvidenceValidator.CHECK_FINDING_MISMATCH;

  private static final ScanResult CLEAN_BASE =
      ExampleDerivations.asSide(ExampleDerivations.example(ExampleDerivations.CLEAN_BASE), Side.BASE);
  private static final ScanResult CLEAN_HEAD =
      ExampleDerivations.asSide(ExampleDerivations.example(ExampleDerivations.CLEAN_BASE), Side.HEAD);
  private static final ExpectedComparison EXPECTED = ExampleDerivations.expectedFor(CLEAN_BASE);

  private static final class SpyEngine extends ComparisonEngine {
    int calls;

    @Override
    public ComparisonResult compare(ComparisonRequest request) {
      calls++;
      return super.compare(request);
    }
  }

  private record Doc(ObjectNode result) {
    SideDocuments docs() {
      try {
        ScanResult mapped = ScanResultJsonMapper.fromTree(result);
        return new SideDocuments(
            JSON.writeValueAsBytes(result),
            JSON.writeValueAsBytes(
                JsonComparisonAdapterTest.provenanceTree(ProvenanceFixtures.canonicalFor(mapped))));
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }
  }

  private static Doc consistent(ScanResult r) {
    return new Doc(ScanResultJsonMapper.toTree(r));
  }

  private static ScanResult axeBase() {
    return ExampleDerivations.withFinding(CLEAN_BASE, ExampleDerivations.buttonNameFinding());
  }

  private static ScanResult axeHeadWithFinding() {
    return ExampleDerivations.withFinding(CLEAN_HEAD, ExampleDerivations.buttonNameFinding());
  }

  private static ScanResult keyboardBase() {
    return ExampleDerivations.withFinding(CLEAN_BASE, ExampleDerivations.keyboardFinding());
  }

  /** Removes the findings of a rule or scenario from the tree, leaving every check untouched. */
  private static Doc dropFinding(ScanResult r, String idField, String id) {
    ObjectNode tree = ScanResultJsonMapper.toTree(r);
    ArrayNode kept = JSON.createArrayNode();
    int removed = 0;
    for (JsonNode f : tree.get("findings")) {
      if (f.has(idField) && f.get(idField).asText().equals(id)) {
        removed++;
      } else {
        kept.add(f);
      }
    }
    assertEquals(1, removed);
    tree.set("findings", kept);
    return new Doc(tree);
  }

  private static Doc setCheckStatus(
      ScanResult r, String component, String state, String checkType, String scenarioId, String status) {
    ObjectNode tree = ScanResultJsonMapper.toTree(r);
    ((ObjectNode) check(tree, component, state, checkType, scenarioId)).put("status", status);
    return new Doc(tree);
  }

  private static JsonNode check(
      ObjectNode tree, String component, String state, String checkType, String scenarioId) {
    for (JsonNode t : tree.get("targets")) {
      if (t.get("componentId").asText().equals(component) && t.get("stateId").asText().equals(state)) {
        for (JsonNode c : t.get("checks")) {
          if (c.get("checkType").asText().equals(checkType)
              && (scenarioId == null || c.get("scenarioId").asText().equals(scenarioId))) {
            return c;
          }
        }
      }
    }
    throw new IllegalStateException("check not found");
  }

  /** JSON Pointer {@code /targets/i/checks/j/status}. */
  private static String statusPointer(
      Doc d, String component, String state, String checkType, String scenarioId) {
    JsonNode targets = d.result().get("targets");
    for (int i = 0; i < targets.size(); i++) {
      JsonNode t = targets.get(i);
      if (t.get("componentId").asText().equals(component) && t.get("stateId").asText().equals(state)) {
        for (int j = 0; j < t.get("checks").size(); j++) {
          JsonNode c = t.get("checks").get(j);
          if (c.get("checkType").asText().equals(checkType)
              && (scenarioId == null || c.get("scenarioId").asText().equals(scenarioId))) {
            return "/targets/" + i + "/checks/" + j + "/status";
          }
        }
      }
    }
    throw new IllegalStateException("check not found");
  }

  private static ComparisonResult compare(SpyEngine spy, Doc base, Doc head) {
    return new JsonComparisonAdapter(spy)
        .compare(
            EXPECTED, base.docs(), head.docs(), ContractFiles.manifestBytes(), ContractFiles.schemas());
  }

  private static void assertRejected(
      ComparisonResult r, SpyEngine spy, Side side, String pointer) {
    assertEquals(0, spy.calls, "engine must not be invoked");
    assertEquals(ComparisonStatus.INVALID_INPUT, r.status());
    assertEquals(
        List.of(List.of(CODE, pointer, side.name())),
        r.problems().stream()
            .map(p -> List.of(p.code(), p.field(), p.side().name()))
            .toList(),
        r.problems()::toString);
    assertTrue(r.findings().isEmpty());
    assertTrue(r.coverage().isEmpty());
    assertTrue(r.counts().values().stream().allMatch(c -> c == 0));
    assertEquals(0, r.counts().get(Classification.RESOLVED));
    assertFalse(r.decisionInputsComplete());
  }

  @Test
  void axeCheckFailedWithDroppedHeadFindingIsRejectedNotResolved() {
    Doc head =
        dropFinding(axeHeadWithFinding(), "ruleId", "button-name"); // check stays FAILED
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compare(spy, consistent(axeBase()), head);
    assertRejected(r, spy, Side.HEAD, statusPointer(head, "payment-button", "default", "AXE", null));
    assertEquals(
        "FAILED", check(head.result(), "payment-button", "default", "AXE", null).get("status").asText());
  }

  @Test
  void keyboardCheckFailedWithDroppedHeadFindingIsRejectedNotResolved() {
    ScanResult headWith =
        ExampleDerivations.withFinding(CLEAN_HEAD, ExampleDerivations.keyboardFinding());
    Doc head = dropFinding(headWith, "scenarioId", "tooltip-keyboard-open");
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compare(spy, consistent(keyboardBase()), head);
    assertRejected(
        r, spy, Side.HEAD,
        statusPointer(head, "help-tooltip", "tooltip-open", "KEYBOARD_SCENARIO", "tooltip-keyboard-open"));
  }

  @Test
  void contradictoryEvidenceOnBaseIsRejectedOnTheBaseSlot() {
    Doc base = dropFinding(axeBase(), "ruleId", "button-name");
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compare(spy, base, consistent(CLEAN_HEAD));
    assertRejected(r, spy, Side.BASE, statusPointer(base, "payment-button", "default", "AXE", null));

    Doc keyboardBase = dropFinding(keyboardBase(), "scenarioId", "tooltip-keyboard-open");
    SpyEngine spy2 = new SpyEngine();
    ComparisonResult r2 = compare(spy2, keyboardBase, consistent(CLEAN_HEAD));
    assertRejected(
        r2, spy2, Side.BASE,
        statusPointer(
            keyboardBase, "help-tooltip", "tooltip-open", "KEYBOARD_SCENARIO", "tooltip-keyboard-open"));
  }

  @Test
  void consistentDroppedFindingIsResolved() {
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compare(spy, consistent(axeBase()), consistent(CLEAN_HEAD));
    assertEquals(1, spy.calls);
    assertEquals(List.of(), r.problems());
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, r.status());
    List<ClassifiedFinding> resolved =
        r.findings().stream().filter(x -> x.classification() == Classification.RESOLVED).toList();
    assertEquals(1, resolved.size());
    assertEquals("button-name", resolved.get(0).ruleId());
    assertEquals(1, r.counts().get(Classification.RESOLVED));
    assertTrue(r.decisionInputsComplete());
  }

  @Test
  void passedCheckWithPresentHeadFindingIsRejected() {
    Doc head =
        setCheckStatus(axeHeadWithFinding(), "payment-button", "default", "AXE", null, "PASSED");
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compare(spy, consistent(axeBase()), head);
    assertRejected(r, spy, Side.HEAD, statusPointer(head, "payment-button", "default", "AXE", null));
  }
}
