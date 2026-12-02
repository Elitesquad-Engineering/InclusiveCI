package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Task 5.3: the evidence validator against the contract examples (Req 4.25).
 *
 * <p>Layer that rejects each of the 11 invalid examples (from {@code expectations.json}):
 *
 * <ul>
 *   <li>schema layer ({@code INPUT_SCHEMA_INVALID} from {@link SchemaConformance}, before mapping or
 *       validation): unsupported-schema-version, malformed-sha, missing-side,
 *       error-on-completed-target, unknown-property;
 *   <li>semantic layer ({@link EvidenceValidator}, schema-conformant input): missing-coverage
 *       ({@code COVERAGE_MISSING_TARGET}), finding-on-non-completed-target ({@code
 *       FINDING_ON_NON_COMPLETED_TARGET}), duplicate-occurrence ({@code
 *       DUPLICATE_FINDING_OCCURRENCE}), missing-keyboard-check ({@code CHECK_MISSING}),
 *       check-error-on-completed-target ({@code CHECK_NOT_TERMINAL}), failed-check-without-finding
 *       ({@code CHECK_FINDING_MISMATCH}).
 * </ul>
 *
 * <p>That {@code ValidatedSideEvidence} has no non-package-private constructor is asserted in
 * {@code DomainRecordsTest} (task 2.2) and not repeated here.
 */
class EvidenceValidatorContractExamplesTest {

  private static TrustedManifest manifest() {
    return ExampleDerivations.manifest();
  }

  private static ObjectNode expectations() {
    return ContractFiles.invalidExpectations();
  }

  private static List<String> namesInLayer(String layer) {
    List<String> names = new ArrayList<>();
    expectations()
        .properties()
        .forEach(
            e -> {
              if (e.getValue().get("layer").textValue().equals(layer)) {
                names.add(e.getKey());
              }
            });
    return names.stream().sorted().toList();
  }

  static Stream<Arguments> validExamplesBySlot() {
    return ContractFiles.VALID_EXAMPLES.stream()
        .flatMap(n -> Stream.of(Side.values()).map(s -> Arguments.of(n, s)));
  }

  static Stream<Arguments> semanticBySlot() {
    return namesInLayer("semantic").stream()
        .flatMap(n -> Stream.of(Side.values()).map(s -> Arguments.of(n, s)));
  }

  static Stream<Arguments> schemaBySlot() {
    return namesInLayer("schema").stream()
        .flatMap(n -> Stream.of(Side.values()).map(s -> Arguments.of(n, s)));
  }

  private static ScanResult load(String relative) {
    return ScanResultJsonMapper.fromTree(ContractFiles.example(relative));
  }

  @Test
  void expectationsHaveFiveSchemaAndSixSemanticExamples() {
    assertEquals(5, namesInLayer("schema").size());
    assertEquals(6, namesInLayer("semantic").size());
  }

  @ParameterizedTest
  @MethodSource("validExamplesBySlot")
  void validExampleWithCanonicalProvenanceIsValid(String name, Side slot) {
    ScanResult r = load(name);
    Provenance p = ProvenanceFixtures.canonicalFor(r);

    ValidationOutcome.Valid valid =
        assertInstanceOf(
            ValidationOutcome.Valid.class, EvidenceValidator.validate(slot, r, p, manifest()));

    assertSame(r, valid.evidence().result());
    assertSame(p, valid.evidence().provenance());
  }

  @ParameterizedTest
  @MethodSource("validExamplesBySlot")
  void validExampleIsValidThroughTheSlotlessOverload(String name, Side ignored) {
    ScanResult r = load(name);
    Provenance p = ProvenanceFixtures.canonicalFor(r);
    ValidationOutcome.Valid valid =
        assertInstanceOf(ValidationOutcome.Valid.class, EvidenceValidator.validate(r, p, manifest()));
    assertSame(r, valid.evidence().result());
    assertSame(p, valid.evidence().provenance());
  }

  @ParameterizedTest
  @MethodSource("semanticBySlot")
  void semanticInvalidExampleIsInvalidWithExactlyTheExpectedCode(String name, Side slot) {
    String rule = expectations().get(name).get("rule").textValue();
    ObjectNode tree = ContractFiles.example("invalid/" + name);
    assertEquals(
        List.of(),
        SchemaConformance.check(tree, ContractFiles.schemas().scanResult(), slot),
        name + " must pass the schema layer");
    ScanResult r = ScanResultJsonMapper.fromTree(tree);

    ValidationOutcome outcome =
        EvidenceValidator.validate(slot, r, ProvenanceFixtures.canonicalFor(r), manifest());

    List<Problem> problems = assertInstanceOf(ValidationOutcome.Invalid.class, outcome).problems();
    assertFalse(problems.isEmpty());
    // Each example breaks exactly one rule; no unrelated codes are reported.
    assertEquals(
        List.of(rule),
        problems.stream().map(Problem::code).distinct().toList(),
        name + " -> " + problems);
    assertTrue(problems.stream().allMatch(p -> p.side() == slot), problems.toString());
    assertTrue(problems.stream().allMatch(p -> p.field().startsWith("/") || p.field().isEmpty()));
  }

  @ParameterizedTest
  @MethodSource("semanticBySlot")
  void problemOrderIsDeterministic(String name, Side slot) {
    ScanResult r = load("invalid/" + name);
    Provenance p = ProvenanceFixtures.canonicalFor(r);
    ValidationOutcome first = EvidenceValidator.validate(slot, r, p, manifest());
    ValidationOutcome second =
        EvidenceValidator.validate(
            slot,
            load("invalid/" + name),
            ProvenanceFixtures.canonicalFor(load("invalid/" + name)),
            manifest());
    assertEquals(
        assertInstanceOf(ValidationOutcome.Invalid.class, first).problems(),
        assertInstanceOf(ValidationOutcome.Invalid.class, second).problems());
  }

  @ParameterizedTest
  @MethodSource("schemaBySlot")
  void schemaInvalidExampleIsRejectedBeforeValidation(String name, Side slot) {
    JsonNode doc = ContractFiles.example("invalid/" + name);
    List<Problem> problems = SchemaConformance.check(doc, ContractFiles.schemas().scanResult(), slot);
    assertFalse(problems.isEmpty(), name);
    assertTrue(
        problems.stream()
            .allMatch(
                p -> p.code().equals(SchemaConformance.INPUT_SCHEMA_INVALID) && p.side() == slot),
        problems.toString());
    String pointer = expectations().get(name).get("instancePath").textValue();
    assertTrue(problems.stream().anyMatch(p -> p.field().equals(pointer)), name + " -> " + problems);
  }

  /** Every invalid example, in both slots, is rejected by exactly the layer expectations.json names. */
  @Test
  void allElevenInvalidExamplesAreRejectedInBothSlots() {
    Map<String, String> rejectedBy = new TreeMap<>();
    expectations()
        .properties()
        .forEach(
            e -> {
              String name = e.getKey();
              String layer = e.getValue().get("layer").textValue();
              for (Side slot : Side.values()) {
                JsonNode doc = ContractFiles.example("invalid/" + name);
                List<Problem> schemaProblems =
                    SchemaConformance.check(doc, ContractFiles.schemas().scanResult(), slot);
                String code;
                if (!schemaProblems.isEmpty()) {
                  code = SchemaConformance.INPUT_SCHEMA_INVALID;
                  assertEquals("schema", layer, name);
                } else {
                  assertEquals("semantic", layer, name);
                  ScanResult r = ScanResultJsonMapper.fromTree(doc);
                  ValidationOutcome outcome =
                      EvidenceValidator.validate(
                          slot, r, ProvenanceFixtures.canonicalFor(r), manifest());
                  code =
                      assertInstanceOf(ValidationOutcome.Invalid.class, outcome, name)
                          .problems()
                          .get(0)
                          .code();
                  assertEquals(e.getValue().get("rule").textValue(), code, name);
                }
                String previous = rejectedBy.put(name, layer + ":" + code);
                if (previous != null) {
                  assertEquals(previous, layer + ":" + code, name + " differs between slots");
                }
              }
            });
    assertEquals(11, rejectedBy.size(), rejectedBy.toString());
  }
}
