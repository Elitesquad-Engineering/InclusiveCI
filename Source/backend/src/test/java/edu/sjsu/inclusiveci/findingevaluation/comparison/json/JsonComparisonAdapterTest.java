package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonEngine;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonRequest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceDigest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidatedSideEvidence;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import edu.sjsu.inclusiveci.findingevaluation.comparison.WithheldDiagnosis;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Task 9.2: {@link JsonComparisonAdapter#compare} and {@link ComparisonResult#invalidInput}. Focused
 * facade checks; the full T12, T13, and T15 suites are tasks 9.3 and 9.9.
 */
class JsonComparisonAdapterTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();
  private static final ExampleDerivations.Pair T1 = ExampleDerivations.t1Pair();

  /** Engine that records invocations; delegates to the real engine. */
  private static final class SpyEngine extends ComparisonEngine {
    int calls;

    @Override
    public ComparisonResult compare(ComparisonRequest request) {
      calls++;
      return super.compare(request);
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

  private static ObjectNode resultTree(ScanResult r) {
    return ScanResultJsonMapper.toTree(r);
  }

  /** Provenance sidecar JSON in the scanner's 1.1.0 shape. */
  static ObjectNode provenanceTree(Provenance p) {
    ObjectNode n = JSON.createObjectNode();
    n.put("provenanceVersion", p.provenanceVersion());
    n.put("mode", p.mode());
    ArrayNode relaxed = n.putArray("relaxedCanonicalPreconditions");
    p.relaxedCanonicalPreconditions().forEach(relaxed::add);
    ObjectNode scanner = n.putObject("scanner");
    scanner.put("name", p.scanner().name());
    scanner.put("version", p.scanner().version());
    scanner.put("revision", p.scanner().revision());
    scanner.put("trustedTreeClean", p.scanner().trustedTreeClean());
    ArrayNode problems = scanner.putArray("trustedTreeProblems");
    p.scanner().trustedTreeProblems().forEach(problems::add);
    ObjectNode dependencies = n.putObject("dependencies");
    if (p.dependenciesLockfileSha256() != null) {
      dependencies.put("lockfileSha256", p.dependenciesLockfileSha256());
    }
    ObjectNode build = n.putObject("build");
    build.put("kind", p.build().kind());
    build.put("commitSha", p.build().commitSha());
    build.put("applicationPath", p.build().applicationPath());
    if (p.build().distTreeHashBefore() != null) {
      build.put("distTreeHashBefore", p.build().distTreeHashBefore());
    }
    if (p.build().distTreeHashAfter() != null) {
      build.put("distTreeHashAfter", p.build().distTreeHashAfter());
    }
    n.put("configurationHash", p.configurationHash());
    ArrayNode withheld = n.putArray("withheldDiagnoses");
    for (WithheldDiagnosis w : p.withheldDiagnoses()) {
      ArrayNode refs = withheld.addObject().putArray("evidenceRefs");
      w.evidenceRefs().forEach(refs::add);
    }
    ArrayNode files = n.putArray("evidenceFiles");
    p.evidenceFiles().forEach(files::add);
    ArrayNode digests = n.putArray("evidenceDigests");
    for (EvidenceDigest d : p.evidenceDigests()) {
      digests.addObject().put("path", d.path()).put("sha256", d.sha256());
    }
    return n;
  }

  private static SideDocuments docs(ScanResult r) {
    return new SideDocuments(
        bytes(resultTree(r)), bytes(provenanceTree(ProvenanceFixtures.canonicalFor(r))));
  }

  private static ValidatedSideEvidence valid(Side slot, ScanResult r) {
    ValidationOutcome outcome =
        EvidenceValidator.validate(slot, r, ProvenanceFixtures.canonicalFor(r), MANIFEST);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, outcome::toString).evidence();
  }

  private static ComparisonResult compare(
      SpyEngine spy, SideDocuments base, SideDocuments head) {
    return new JsonComparisonAdapter(spy)
        .compare(T1.expected(), base, head, ContractFiles.manifestBytes(), ContractFiles.schemas());
  }

  private static void assertInvalidShape(ComparisonResult r, SpyEngine spy) {
    assertEquals(0, spy.calls, "engine must not be invoked");
    assertEquals(ComparisonStatus.INVALID_INPUT, r.status());
    assertEquals(T1.expected(), r.expected());
    assertEquals("0.1.0", r.comparatorVersion());
    assertEquals("fp1", r.fingerprintVersion());
    assertFalse(r.problems().isEmpty());
    assertTrue(r.coverage().isEmpty());
    assertTrue(r.findings().isEmpty());
    assertEquals(EnumSet.allOf(Classification.class), r.counts().keySet());
    assertTrue(r.counts().values().stream().allMatch(c -> c == 0));
    assertFalse(r.decisionInputsComplete());
  }

  private static Problem problem(String code, String field, Side side) {
    return new Problem(code, field, side, null, null, null);
  }

  // --------------------------------------------------------------------- tests

  @Test
  void validT1BytesGiveTheSameResultAsTheEngineDirectly() {
    SpyEngine spy = new SpyEngine();
    SideDocuments base =
        new SideDocuments(
            ContractFiles.read("examples/" + ExampleDerivations.CLEAN_BASE),
            bytes(provenanceTree(ProvenanceFixtures.canonicalFor(T1.base()))));
    SideDocuments head =
        new SideDocuments(
            ContractFiles.read("examples/" + ExampleDerivations.BUTTON_REGRESSION),
            bytes(provenanceTree(ProvenanceFixtures.canonicalFor(T1.head()))));

    ComparisonResult viaAdapter = compare(spy, base, head);
    ComparisonResult direct =
        new ComparisonEngine()
            .compare(
                new ComparisonRequest(
                    T1.expected(),
                    valid(Side.BASE, T1.base()),
                    valid(Side.HEAD, T1.head()),
                    MANIFEST));

    assertEquals(1, spy.calls);
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, viaAdapter.status());
    assertEquals(direct, viaAdapter);
    assertArrayEquals(ResultJsonWriter.write(direct), ResultJsonWriter.write(viaAdapter));
  }

  @Test
  void unparsableHeadResultGivesInvalidInputWithoutInvokingTheEngine() {
    SpyEngine spy = new SpyEngine();
    String secret = "ghp_SECRET_TOKEN_VALUE";
    SideDocuments head =
        new SideDocuments(
            ("{\"runId\": \"" + secret + "\",").getBytes(StandardCharsets.UTF_8),
            docs(T1.head()).provenance());

    ComparisonResult r = compare(spy, docs(T1.base()), head);

    assertInvalidShape(r, spy);
    assertEquals(List.of(problem(JsonComparisonAdapter.INPUT_UNPARSABLE, "", Side.HEAD)), r.problems());
    String written = new String(ResultJsonWriter.write(r), StandardCharsets.UTF_8);
    assertFalse(written.contains(secret), "problems must not echo document content");
  }

  @Test
  void duplicateKeyAndAbsentDocumentsAreUnparsable() {
    SpyEngine spy = new SpyEngine();
    SideDocuments base =
        new SideDocuments(docs(T1.base()).result(), "{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8));
    SideDocuments head = new SideDocuments(null, null);

    ComparisonResult r = compare(spy, base, head);

    assertInvalidShape(r, spy);
    assertEquals(
        List.of(
            problem(JsonComparisonAdapter.INPUT_UNPARSABLE, "", Side.HEAD),
            problem(JsonComparisonAdapter.INPUT_UNPARSABLE, "/provenance", Side.BASE),
            problem(JsonComparisonAdapter.INPUT_UNPARSABLE, "/provenance", Side.HEAD)),
        r.problems());
  }

  @Test
  void bothSidesBrokenReportProblemsFromBothSides() {
    SpyEngine spy = new SpyEngine();
    // BASE: unknown root property (schema) and wrong provenance version.
    ObjectNode baseTree = resultTree(T1.base());
    baseTree.put("unexpected", true);
    ObjectNode baseProvenance = provenanceTree(ProvenanceFixtures.canonicalFor(T1.base()));
    baseProvenance.put("provenanceVersion", "1.0.0");
    // HEAD: schema-valid, but a finding evidenceRef is missing from evidenceFiles (validator).
    Provenance headProvenance =
        ProvenanceFixtures.withEvidenceDigests(
            ProvenanceFixtures.withEvidenceFiles(
                ProvenanceFixtures.canonicalFor(T1.head()), List.of()),
            List.of());
    SideDocuments base = new SideDocuments(bytes(baseTree), bytes(baseProvenance));
    SideDocuments head =
        new SideDocuments(bytes(resultTree(T1.head())), bytes(provenanceTree(headProvenance)));

    ComparisonResult r = compare(spy, base, head);

    assertInvalidShape(r, spy);
    assertTrue(r.problems().contains(problem(SchemaConformance.INPUT_SCHEMA_INVALID, "", Side.BASE)));
    assertTrue(
        r.problems()
            .contains(
                problem(
                    ProvenanceInvalidException.PROVENANCE_INVALID,
                    "/provenance/provenanceVersion",
                    Side.BASE)));
    assertTrue(
        r.problems().stream()
            .anyMatch(
                p ->
                    p.side() == Side.HEAD
                        && p.code().equals(EvidenceValidator.PROVENANCE_EVIDENCE_INVALID)));
    List<Problem> sorted =
        r.problems().stream()
            .sorted(
                java.util.Comparator.comparing(Problem::code)
                    .thenComparing(Problem::field)
                    .thenComparing(Problem::side))
            .toList();
    assertEquals(sorted, r.problems(), "problems are sorted");
  }

  @Test
  void numberOutOfLimitsGivesItsProblem() {
    SpyEngine spy = new SpyEngine();
    ObjectNode baseTree = resultTree(T1.base());
    baseTree.put("attempt", new BigDecimal("1e1000000"));

    ComparisonResult r =
        compare(
            spy, new SideDocuments(bytes(baseTree), docs(T1.base()).provenance()), docs(T1.head()));

    assertInvalidShape(r, spy);
    assertEquals(
        List.of(problem(IntegerNormalization.INPUT_NUMBER_OUT_OF_LIMITS, "/attempt", Side.BASE)),
        r.problems());
  }

  @Test
  void problemsAreLabelledWithTheSlotSide() {
    SpyEngine spy = new SpyEngine();
    // HEAD content supplied in the BASE slot: the semantic problem is a BASE problem.
    ObjectNode baseTree = resultTree(T1.head());
    ((ArrayNode) baseTree.get("targets")).remove(0);
    SideDocuments base =
        new SideDocuments(bytes(baseTree), docs(T1.head()).provenance());

    ComparisonResult r = compare(spy, base, docs(T1.head()));

    assertInvalidShape(r, spy);
    assertTrue(r.problems().stream().allMatch(p -> p.side() == Side.BASE), r.problems()::toString);
    assertTrue(
        r.problems().stream()
            .anyMatch(p -> p.code().equals(EvidenceValidator.COVERAGE_MISSING_TARGET)));
  }

  @Test
  void invalidTrustedManifestThrowsAndNeverYieldsAResult() {
    SpyEngine spy = new SpyEngine();
    JsonComparisonAdapter adapter = new JsonComparisonAdapter(spy);
    TrustedConfigurationException e =
        assertThrows(
            TrustedConfigurationException.class,
            () ->
                adapter.compare(
                    T1.expected(),
                    docs(T1.base()),
                    docs(T1.head()),
                    "not json".getBytes(StandardCharsets.UTF_8),
                    ContractFiles.schemas()));
    assertEquals(ManifestJsonMapper.MANIFEST_UNPARSABLE, e.code());
    assertEquals(0, spy.calls);
  }

  @Test
  void nullTrustedArgumentsThrow() {
    JsonComparisonAdapter adapter = new JsonComparisonAdapter();
    byte[] manifest = ContractFiles.manifestBytes();
    ContractSchemas schemas = ContractFiles.schemas();
    SideDocuments base = docs(T1.base());
    SideDocuments head = docs(T1.head());
    assertThrows(NullPointerException.class, () -> adapter.compare(null, base, head, manifest, schemas));
    assertThrows(
        NullPointerException.class, () -> adapter.compare(T1.expected(), base, head, null, schemas));
    assertThrows(
        NullPointerException.class, () -> adapter.compare(T1.expected(), base, head, manifest, null));
    assertThrows(NullPointerException.class, () -> new JsonComparisonAdapter(null));
  }

  @Test
  void invalidInputFactoryRejectsEmptyProblemsAndSorts() {
    ExpectedComparison expected = T1.expected();
    assertThrows(IllegalArgumentException.class, () -> ComparisonResult.invalidInput(expected, List.of()));
    Problem b = problem("B_CODE", "/x", Side.HEAD);
    Problem a = problem("A_CODE", "/y", Side.BASE);
    ComparisonResult r = ComparisonResult.invalidInput(expected, List.of(b, a));
    assertEquals(List.of(a, b), r.problems());
    assertEquals(ComparisonStatus.INVALID_INPUT, r.status());
    assertTrue(r.findings().isEmpty());
    assertTrue(r.coverage().isEmpty());
    assertFalse(r.decisionInputsComplete());
    assertEquals(6, r.counts().size());
  }

  @Test
  void sideDocumentsCopiesItsArrays() {
    byte[] bytes = {1, 2};
    SideDocuments d = new SideDocuments(bytes, null);
    bytes[0] = 9;
    assertEquals(1, d.result()[0]);
    d.result()[1] = 9;
    assertEquals(2, d.result()[1]);
    assertEquals(new SideDocuments(new byte[] {1, 2}, null), d);
  }
}
