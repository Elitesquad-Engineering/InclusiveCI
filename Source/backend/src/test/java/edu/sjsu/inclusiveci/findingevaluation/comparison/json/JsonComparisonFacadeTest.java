package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonEngine;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonRequest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Task 9.3: facade and writer tests through {@link JsonComparisonAdapter} with bytes.
 *
 * <ul>
 *   <li>T12: byte-identical {@link ResultJsonWriter} output under shuffled arrays, reordered object
 *       keys, varied timestamps, and integral-literal variants (Req 1.1, 5.5, 15.1 to 15.4);
 *   <li>T13: accepted full-optional document; INVALID_INPUT cases; all 11 invalid contract examples
 *       in each slot (Req 3.5, 3.9, 4.15, 4.25, 14.4);
 *   <li>T-INV: INVALID_INPUT and INCOMPATIBLE results carry no classification and no payload text.
 * </ul>
 */
class JsonComparisonFacadeTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final ExampleDerivations.Pair T1 = ExampleDerivations.t1Pair();
  private static final int PERMUTATIONS = 25;

  /** Engine that counts invocations and delegates to the real engine. */
  private static final class SpyEngine extends ComparisonEngine {
    int calls;

    @Override
    public ComparisonResult compare(ComparisonRequest request) {
      calls++;
      return super.compare(request);
    }
  }

  /** Untrusted documents of one side as JSON trees (serialized just before the call). */
  private record SideTrees(ObjectNode result, ObjectNode provenance) {
    SideTrees copy() {
      return new SideTrees(result.deepCopy(), provenance.deepCopy());
    }

    SideDocuments docs() {
      return new SideDocuments(bytes(result), bytes(provenance));
    }
  }

  // ------------------------------------------------------------------ fixtures

  private static byte[] bytes(JsonNode node) {
    try {
      return JSON.writeValueAsBytes(node);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static ObjectNode provenanceTree(Provenance p) {
    return JsonComparisonAdapterTest.provenanceTree(p);
  }

  /** Result tree plus canonical provenance of the domain result. */
  private static SideTrees trees(ScanResult r) {
    return new SideTrees(
        ScanResultJsonMapper.toTree(r), provenanceTree(ProvenanceFixtures.canonicalFor(r)));
  }

  /** A schema-valid result tree with canonical provenance derived from its mapped content. */
  private static SideTrees treesOf(ObjectNode resultTree) {
    ScanResult mapped = ScanResultJsonMapper.fromTree(resultTree);
    return new SideTrees(resultTree, provenanceTree(ProvenanceFixtures.canonicalFor(mapped)));
  }

  private static ScanResult slotResult(Side slot) {
    return slot == Side.BASE ? T1.base() : T1.head();
  }

  private static ComparisonResult compare(
      SpyEngine spy, ExpectedComparison expected, SideDocuments base, SideDocuments head) {
    return new JsonComparisonAdapter(spy)
        .compare(expected, base, head, ContractFiles.manifestBytes(), ContractFiles.schemas());
  }

  private static ComparisonResult compareInSlot(SpyEngine spy, Side slot, SideDocuments bad) {
    SideDocuments base = slot == Side.BASE ? bad : trees(T1.base()).docs();
    SideDocuments head = slot == Side.HEAD ? bad : trees(T1.head()).docs();
    return compare(spy, T1.expected(), base, head);
  }

  /** T-INV: no classification, no coverage, all counts zero, decision inputs incomplete. */
  private static void assertZeroClassification(ComparisonResult r) {
    assertTrue(
        r.status() == ComparisonStatus.INVALID_INPUT || r.status() == ComparisonStatus.INCOMPATIBLE,
        r.status()::toString);
    assertFalse(r.problems().isEmpty());
    assertTrue(r.findings().isEmpty(), "findings");
    assertTrue(r.coverage().isEmpty(), "coverage");
    assertEquals(EnumSet.allOf(Classification.class), r.counts().keySet());
    assertTrue(r.counts().values().stream().allMatch(c -> c == 0), r.counts()::toString);
    assertFalse(r.decisionInputsComplete());
  }

  private static void assertInvalid(ComparisonResult r, SpyEngine spy) {
    assertEquals(0, spy.calls, "engine must not be invoked");
    assertEquals(ComparisonStatus.INVALID_INPUT, r.status());
    assertEquals(T1.expected(), r.expected());
    assertZeroClassification(r);
  }

  private static Set<String> codes(ComparisonResult r) {
    return r.problems().stream().map(Problem::code).collect(Collectors.toSet());
  }

  private static Set<Side> sides(ComparisonResult r) {
    return r.problems().stream().map(Problem::side).collect(Collectors.toSet());
  }

  private static boolean hasProblem(ComparisonResult r, String code, String field, Side side) {
    return r.problems().stream()
        .anyMatch(p -> p.code().equals(code) && p.field().equals(field) && p.side() == side);
  }

  // ------------------------------------------------------------- T12 helpers

  /** Recursively rebuilds every object with its keys in a random order. */
  private static JsonNode reorderKeys(JsonNode node, Random rnd) {
    if (node.isObject()) {
      List<String> names = new ArrayList<>();
      node.fieldNames().forEachRemaining(names::add);
      Collections.shuffle(names, rnd);
      ObjectNode out = JSON.createObjectNode();
      for (String name : names) {
        out.set(name, reorderKeys(node.get(name), rnd));
      }
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = JSON.createArrayNode();
      node.forEach(e -> out.add(reorderKeys(e, rnd)));
      return out;
    }
    return node;
  }

  private static void shuffleArray(ObjectNode parent, String field, Random rnd) {
    JsonNode array = parent.get(field);
    if (array == null || !array.isArray()) {
      return;
    }
    List<JsonNode> elements = new ArrayList<>();
    array.forEach(elements::add);
    Collections.shuffle(elements, rnd);
    ArrayNode replaced = parent.putArray(field);
    elements.forEach(replaced::add);
  }

  /**
   * Seeded variant of one side: shuffled targets, checks, findings, evidenceRefs, evidenceFiles
   * (never evidenceDigests, Req 4.20), varied valid timestamps, and reordered object keys.
   */
  private static SideTrees permuted(SideTrees in, long seed) {
    Random rnd = new Random(seed);
    ObjectNode result = in.result().deepCopy();
    int day = 1 + rnd.nextInt(28);
    String date = String.format("2026-%02d-%02d", 1 + rnd.nextInt(12), day);
    result.put("startedAt", date + "T00:" + String.format("%02d", rnd.nextInt(60)) + ":00Z");
    result.put("completedAt", date + "T23:" + String.format("%02d", rnd.nextInt(60)) + ":00.5Z");
    for (JsonNode t : result.get("targets")) {
      ObjectNode target = (ObjectNode) t;
      if (target.has("startedAt")) {
        int hour = 1 + rnd.nextInt(10);
        target.put("startedAt", String.format("%sT%02d:00:00Z", date, hour));
        target.put("completedAt", String.format("%sT%02d:30:00.123Z", date, hour));
      }
      shuffleArray(target, "checks", rnd);
    }
    shuffleArray(result, "targets", rnd);
    for (JsonNode f : result.get("findings")) {
      shuffleArray((ObjectNode) f, "evidenceRefs", rnd);
    }
    shuffleArray(result, "findings", rnd);

    ObjectNode provenance = in.provenance().deepCopy();
    shuffleArray(provenance, "evidenceFiles", rnd);
    return new SideTrees(
        (ObjectNode) reorderKeys(result, rnd), (ObjectNode) reorderKeys(provenance, rnd));
  }

  private static byte[] written(SideTrees base, SideTrees head) {
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compare(spy, T1.expected(), base.docs(), head.docs());
    assertEquals(1, spy.calls);
    return ResultJsonWriter.write(r);
  }

  private static void assertDeterministic(SideTrees base, SideTrees head, ComparisonStatus status) {
    SpyEngine spy = new SpyEngine();
    ComparisonResult reference = compare(spy, T1.expected(), base.docs(), head.docs());
    assertEquals(status, reference.status(), reference.problems()::toString);
    byte[] expected = ResultJsonWriter.write(reference);
    assertArrayEquals(expected, written(base, head), "second run gives identical bytes");

    Set<String> distinctInputs = new java.util.HashSet<>();
    for (long seed = 1; seed <= PERMUTATIONS; seed++) {
      SideTrees b = permuted(base, seed);
      SideTrees h = permuted(head, seed * 7919);
      distinctInputs.add(new String(bytes(b.result()), StandardCharsets.UTF_8));
      assertArrayEquals(expected, written(b, h), "seed " + seed);
    }
    assertTrue(distinctInputs.size() > PERMUTATIONS / 2, "permutations actually vary the input");
  }

  // ----------------------------------------------------------------------- T12

  /**
   * Result tree of {@code r} where every finding carries several evidenceRefs (so shuffling
   * evidenceRefs and evidenceFiles changes the input), with canonical provenance listing them.
   */
  private static SideTrees withSeveralRefs(ScanResult r) {
    ObjectNode tree = ScanResultJsonMapper.toTree(r);
    String side = r.side().name().toLowerCase(java.util.Locale.ROOT);
    int i = 0;
    for (JsonNode f : tree.get("findings")) {
      ArrayNode refs = (ArrayNode) f.get("evidenceRefs");
      refs.add("artifacts/" + side + "/extra-" + i + "-c.json");
      refs.add("artifacts/" + side + "/extra-" + i + "-a.png");
      refs.add("artifacts/" + side + "/extra-" + i + "-b.html");
      i++;
    }
    return treesOf(tree);
  }

  @Test
  void t12ComparableCompletePairIsByteIdenticalUnderPermutation() {
    assertDeterministic(trees(T1.base()), trees(T1.head()), ComparisonStatus.COMPARABLE_COMPLETE);
    assertDeterministic(
        withSeveralRefs(T1.base()),
        withSeveralRefs(T1.head()),
        ComparisonStatus.COMPARABLE_COMPLETE);
  }

  @Test
  void t12ComparableIncompletePairIsByteIdenticalUnderPermutation() {
    ScanResult base =
        ExampleDerivations.withTargetStatus(
            T1.base(), "help-tooltip", "tooltip-open", TargetStatus.NOT_RUN);
    ScanResult head =
        ExampleDerivations.withTargetStatus(
            T1.head(),
            "payment-button",
            "default",
            TargetStatus.EXECUTION_ERROR,
            CheckStatus.ERROR);
    assertDeterministic(trees(base), trees(head), ComparisonStatus.COMPARABLE_INCOMPLETE);
  }

  @Test
  void t12IntegralLiteralVariantsGiveIdenticalOutput() {
    SideTrees base = trees(T1.base());
    SideTrees head = trees(T1.head());
    byte[] expected = written(base, head);

    SideTrees base2 = base.copy();
    SideTrees head2 = head.copy();
    for (SideTrees s : List.of(base2, head2)) {
      s.result().put("attempt", new BigDecimal("1.0").multiply(BigDecimal.valueOf(s.result().get("attempt").asLong())));
      ObjectNode viewport = (ObjectNode) s.result().get("environment").get("viewport");
      viewport.put("width", new BigDecimal(viewport.get("width").asText() + ".0"));
      ObjectNode first = (ObjectNode) s.result().get("findings").get(0);
      first.put("occurrence", new BigDecimal(first.get("occurrence").asText() + ".00"));
    }
    String variantText = new String(bytes(head2.result()), StandardCharsets.UTF_8);
    assertTrue(variantText.contains("\"attempt\":1.0"), variantText);
    assertNotEquals(
        new String(bytes(head.result()), StandardCharsets.UTF_8), variantText);

    assertArrayEquals(expected, written(base2, head2));
  }

  // ----------------------------------------------------------------- T13 (a)

  @Test
  void t13FullOptionalDocumentRoundTripsAndIsAccepted() {
    ObjectNode headTree = ScanResultJsonMapperTest.fullOptionalDocument();
    assertEquals(headTree, ScanResultJsonMapper.toTree(ScanResultJsonMapper.fromTree(headTree)));
    ScanResult head = ScanResultJsonMapper.fromTree(headTree);
    ScanResult base = ExampleDerivations.asSide(head, Side.BASE);

    SpyEngine spy = new SpyEngine();
    ComparisonResult r =
        new JsonComparisonAdapter(spy)
            .compare(
                ExampleDerivations.expectedFor(head),
                trees(base).docs(),
                new SideDocuments(
                    bytes(headTree), bytes(provenanceTree(ProvenanceFixtures.canonicalFor(head)))),
                ContractFiles.manifestBytes(),
                ContractFiles.schemas());

    assertEquals(1, spy.calls);
    assertEquals(List.of(), r.problems());
    assertEquals(ComparisonStatus.COMPARABLE_INCOMPLETE, r.status());
    assertFalse(r.findings().isEmpty());
  }

  // ----------------------------------------------------------------- T13 (b)

  /** One untrusted-input breakage: builds the bad side for a slot and checks the problems. */
  private record Breakage(String name, java.util.function.Function<Side, SideDocuments> build,
      Set<String> codes, String field) {
    @Override
    public String toString() {
      return name;
    }
  }

  private static SideDocuments mutatedResult(Side slot, UnaryOperator<ObjectNode> mutate) {
    SideTrees t = trees(slotResult(slot));
    return new SideDocuments(bytes(mutate.apply(t.result())), bytes(t.provenance()));
  }

  private static SideDocuments mutatedRaw(Side slot, String raw) {
    return new SideDocuments(
        raw.getBytes(StandardCharsets.UTF_8), trees(slotResult(slot)).docs().provenance());
  }

  /** Target index of a COMPLETED target without findings. */
  private static int targetWithoutFindings(ObjectNode result) {
    ArrayNode targets = (ArrayNode) result.get("targets");
    for (int i = 0; i < targets.size(); i++) {
      JsonNode t = targets.get(i);
      boolean hasFinding = false;
      for (JsonNode f : result.get("findings")) {
        hasFinding |=
            f.get("componentId").equals(t.get("componentId"))
                && f.get("stateId").equals(t.get("stateId"));
      }
      if (!hasFinding && t.get("status").asText().equals("COMPLETED") && t.get("checks").size() > 0) {
        return i;
      }
    }
    throw new IllegalStateException("no COMPLETED target without findings");
  }

  static Stream<Arguments> breakages() {
    List<Breakage> list =
        List.of(
            new Breakage(
                "unknown property",
                slot -> mutatedResult(slot, t -> {
                  ((ObjectNode) t.get("findings").get(0)).put("fingerprint", "fp1:x");
                  return t;
                }),
                Set.of(SchemaConformance.INPUT_SCHEMA_INVALID),
                "/findings/0"),
            new Breakage(
                "schemaVersion 1.0.0",
                slot -> mutatedResult(slot, t -> t.put("schemaVersion", "1.0.0")),
                Set.of(SchemaConformance.INPUT_SCHEMA_INVALID),
                "/schemaVersion"),
            new Breakage(
                "unparsable bytes",
                slot -> mutatedRaw(slot, "{\"schemaVersion\": \"2.0.0\" trailing"),
                Set.of(JsonComparisonAdapter.INPUT_UNPARSABLE),
                ""),
            new Breakage(
                "duplicate key",
                slot -> mutatedRaw(slot, "{\"schemaVersion\":\"2.0.0\",\"schemaVersion\":\"2.0.0\"}"),
                Set.of(JsonComparisonAdapter.INPUT_UNPARSABLE),
                ""),
            new Breakage(
                "finding on non-COMPLETED target",
                slot -> {
                  ScanResult r = slotResult(slot);
                  var f = r.findings().get(0);
                  ObjectNode tree =
                      ScanResultJsonMapper.toTree(
                          ExampleDerivations.withTargetStatus(
                              r, f.componentId(), f.stateId(), TargetStatus.TARGET_MISSING));
                  ((ArrayNode) tree.get("findings"))
                      .add(ScanResultJsonMapper.toTree(r).get("findings").get(0));
                  return treesOf(tree).docs();
                },
                Set.of(EvidenceValidator.FINDING_ON_NON_COMPLETED_TARGET),
                null),
            new Breakage(
                "duplicate occurrence",
                slot -> {
                  ObjectNode tree = ScanResultJsonMapper.toTree(slotResult(slot));
                  ArrayNode findings = (ArrayNode) tree.get("findings");
                  findings.add(findings.get(0).deepCopy());
                  return treesOf(tree).docs();
                },
                Set.of(EvidenceValidator.DUPLICATE_FINDING_OCCURRENCE),
                null),
            new Breakage(
                "missing required check",
                slot -> {
                  ObjectNode tree = ScanResultJsonMapper.toTree(slotResult(slot));
                  int i = targetWithoutFindings(tree);
                  ((ArrayNode) tree.get("targets").get(i).get("checks")).remove(0);
                  return treesOf(tree).docs();
                },
                Set.of(EvidenceValidator.CHECK_MISSING),
                null),
            new Breakage(
                "evidenceRef not in evidenceFiles or evidenceDigests",
                slot -> {
                  // The finding references a file that the (otherwise canonical) provenance
                  // lists in neither evidenceFiles nor evidenceDigests.
                  SideTrees t = trees(slotResult(slot));
                  ((ArrayNode) t.result().get("findings").get(0).get("evidenceRefs"))
                      .add("artifacts/unlisted/evidence.json");
                  return t.docs();
                },
                Set.of(EvidenceValidator.PROVENANCE_EVIDENCE_INVALID),
                null),
            new Breakage(
                "provenance missing required field",
                slot -> {
                  SideTrees t = trees(slotResult(slot));
                  t.provenance().remove("mode");
                  return t.docs();
                },
                Set.of(ProvenanceInvalidException.PROVENANCE_INVALID),
                null),
            new Breakage(
                "number out of limits",
                slot -> mutatedResult(slot, t -> {
                  ((ObjectNode) t.get("findings").get(0))
                      .put("occurrence", new BigDecimal("1e1000000"));
                  return t;
                }),
                Set.of(IntegerNormalization.INPUT_NUMBER_OUT_OF_LIMITS),
                "/findings/0/occurrence"));
    return list.stream()
        .flatMap(b -> Stream.of(Arguments.of(b, Side.BASE), Arguments.of(b, Side.HEAD)));
  }

  @ParameterizedTest(name = "{0} in {1}")
  @MethodSource("breakages")
  void t13BrokenSideGivesInvalidInputWithoutInvokingTheEngine(Breakage b, Side slot) {
    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compareInSlot(spy, slot, b.build().apply(slot));

    assertInvalid(r, spy);
    assertEquals(b.codes(), codes(r), r.problems()::toString);
    assertEquals(Set.of(slot), sides(r), r.problems()::toString);
    if (b.field() != null) {
      assertTrue(
          hasProblem(r, b.codes().iterator().next(), b.field(), slot), r.problems()::toString);
    }
    if (b.codes().contains(ProvenanceInvalidException.PROVENANCE_INVALID)) {
      assertTrue(r.problems().stream().allMatch(p -> p.field().startsWith("/provenance")));
    }
  }

  // ----------------------------------------------------------------- T13 (c)

  static Stream<Arguments> invalidContractExamples() {
    ObjectNode expectations = ContractFiles.invalidExpectations();
    List<Arguments> args = new ArrayList<>();
    Iterator<Map.Entry<String, JsonNode>> it = expectations.fields();
    while (it.hasNext()) {
      Map.Entry<String, JsonNode> e = it.next();
      for (Side slot : Side.values()) {
        args.add(Arguments.of(e.getKey(), slot, e.getValue()));
      }
    }
    return args.stream();
  }

  @Test
  void expectationsCoverAllElevenInvalidExamples() {
    assertEquals(22, invalidContractExamples().count());
    long schema =
        invalidContractExamples()
            .map(a -> (JsonNode) a.get()[2])
            .filter(x -> x.get("layer").asText().equals("schema"))
            .count();
    assertEquals(10, schema, "5 schema-layer examples, 2 slots each");
  }

  @ParameterizedTest(name = "{0} as {1}")
  @MethodSource("invalidContractExamples")
  void t13InvalidContractExampleIsRejectedInEitherSlot(String name, Side slot, JsonNode expectation) {
    byte[] resultBytes = ContractFiles.read("examples/invalid/" + name);
    boolean schemaLayer = expectation.get("layer").asText().equals("schema");
    Provenance provenance =
        schemaLayer
            ? ProvenanceFixtures.canonicalFor(slotResult(slot))
            : ProvenanceFixtures.canonicalFor(
                ScanResultJsonMapper.fromTree(ContractFiles.tree("examples/invalid/" + name)));
    SideDocuments bad = new SideDocuments(resultBytes, bytes(provenanceTree(provenance)));

    SpyEngine spy = new SpyEngine();
    ComparisonResult r = compareInSlot(spy, slot, bad);

    assertInvalid(r, spy);
    assertEquals(Set.of(slot), sides(r), r.problems()::toString);
    if (schemaLayer) {
      assertEquals(Set.of(SchemaConformance.INPUT_SCHEMA_INVALID), codes(r), r.problems()::toString);
      assertTrue(
          hasProblem(
              r,
              SchemaConformance.INPUT_SCHEMA_INVALID,
              expectation.get("instancePath").asText(),
              slot),
          r.problems()::toString);
    } else {
      assertEquals(Set.of(expectation.get("rule").asText()), codes(r), r.problems()::toString);
    }
  }

  // ---------------------------------------------------------------------- T-INV

  private static final String MARKER = "ZZ_PAYLOAD_MARKER_7f3a9c";

  private static ObjectNode withMarker(ObjectNode tree) {
    for (JsonNode f : tree.get("findings")) {
      ((ObjectNode) f).put("message", MARKER + " message");
      if (f.has("selector")) {
        ((ObjectNode) f).put("selector", "#" + MARKER);
      }
    }
    return tree;
  }

  private static void assertNoMarker(ComparisonResult r) {
    String written = new String(ResultJsonWriter.write(r), StandardCharsets.UTF_8);
    assertFalse(written.contains(MARKER), written);
    assertFalse(written.contains("startedAt"), "no timestamps in output");
    assertFalse(written.contains("completedAt"), "no timestamps in output");
  }

  @ParameterizedTest
  @EnumSource(Side.class)
  void tInvRejectedDocumentsNeverLeakPayloadText(Side slot) {
    // Semantic rejection: duplicate occurrence, with the marker in message and selector.
    ObjectNode semantic = withMarker(ScanResultJsonMapper.toTree(slotResult(slot)));
    ((ArrayNode) semantic.get("findings")).add(semantic.get("findings").get(0).deepCopy());
    SpyEngine spy = new SpyEngine();
    ComparisonResult r1 = compareInSlot(spy, slot, treesOf(semantic).docs());
    assertInvalid(r1, spy);
    assertNoMarker(r1);

    // Schema rejection: unknown property whose value is the marker.
    ObjectNode schema = withMarker(ScanResultJsonMapper.toTree(slotResult(slot)));
    schema.put("unexpected", MARKER);
    SpyEngine spy2 = new SpyEngine();
    ComparisonResult r2 =
        compareInSlot(spy2, slot, new SideDocuments(bytes(schema), trees(slotResult(slot)).docs().provenance()));
    assertInvalid(r2, spy2);
    assertNoMarker(r2);
  }

  @Test
  void tInvIncompatiblePairHasZeroClassificationAndNoPayloadText() {
    ExpectedComparison e = T1.expected();
    ExpectedComparison wrongConfiguration =
        new ExpectedComparison(
            e.repositoryId(), e.pullRequestNumber(), e.runId(), e.attempt(), e.baseSelection(),
            e.baseSha(), e.headSha(), e.manifestSha256(), "0".repeat(64), e.scannerRevision());
    SpyEngine spy = new SpyEngine();
    ComparisonResult r =
        compare(
            spy,
            wrongConfiguration,
            treesOf(withMarker(ScanResultJsonMapper.toTree(T1.base()))).docs(),
            treesOf(withMarker(ScanResultJsonMapper.toTree(T1.head()))).docs());

    assertEquals(1, spy.calls);
    assertEquals(ComparisonStatus.INCOMPATIBLE, r.status());
    assertTrue(codes(r).contains("CONFIGURATION_HASH_MISMATCH"), r.problems()::toString);
    assertZeroClassification(r);
    assertNoMarker(r);
    String written = new String(ResultJsonWriter.write(r), StandardCharsets.UTF_8);
    assertSortedKeys(StrictJson.parse(ResultJsonWriter.write(r)));
    assertFalse(written.contains(" "), "no insignificant whitespace");
  }

  @Test
  void invalidInputOutputHasSortedKeys() {
    ObjectNode tree = ScanResultJsonMapper.toTree(T1.head());
    tree.put("schemaVersion", "1.0.0");
    SpyEngine spy = new SpyEngine();
    ComparisonResult r =
        compareInSlot(spy, Side.HEAD, new SideDocuments(bytes(tree), trees(T1.head()).docs().provenance()));
    assertInvalid(r, spy);
    assertSortedKeys(StrictJson.parse(ResultJsonWriter.write(r)));
  }

  private static void assertSortedKeys(JsonNode node) {
    if (node.isObject()) {
      List<String> names = new ArrayList<>();
      node.fieldNames().forEachRemaining(names::add);
      assertEquals(names.stream().sorted().toList(), names);
      node.forEach(JsonComparisonFacadeTest::assertSortedKeys);
    } else if (node.isArray()) {
      node.forEach(JsonComparisonFacadeTest::assertSortedKeys);
    }
  }

  // ------------------------------------------------------- trusted vs untrusted

  @Test
  void semanticallyInvalidTrustedManifestThrowsInsteadOfInvalidInput() {
    ObjectNode manifest = (ObjectNode) StrictJson.parse(ContractFiles.manifestBytes());
    ArrayNode components = (ArrayNode) manifest.get("components");
    components.add(components.get(0).deepCopy());
    SpyEngine spy = new SpyEngine();
    JsonComparisonAdapter adapter = new JsonComparisonAdapter(spy);
    // Untrusted sides are also broken: the trusted failure still wins and no result is produced.
    SideDocuments brokenBase = mutatedRaw(Side.BASE, "not json");

    TrustedConfigurationException ex =
        assertThrows(
            TrustedConfigurationException.class,
            () ->
                adapter.compare(
                    T1.expected(),
                    brokenBase,
                    trees(T1.head()).docs(),
                    bytes(manifest),
                    ContractFiles.schemas()));
    assertEquals(ManifestJsonMapper.DUPLICATE_ID, ex.code());
    assertEquals(0, spy.calls);
  }
}
