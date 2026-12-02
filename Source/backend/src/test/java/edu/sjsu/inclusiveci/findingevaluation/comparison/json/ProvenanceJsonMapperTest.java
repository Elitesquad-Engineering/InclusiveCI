package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceDigest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Task 4.3: provenance mapping. The fixture is a byte-identical copy of the scanner's real canonical
 * scan output {@code Source/scanner/out/canonical-scan-1e188c0/provenance.json} (sha256 {@code
 * b8424c41…1d08}); the scanner's {@code out/} directory is git-ignored, so the file is kept as a test
 * resource.
 */
class ProvenanceJsonMapperTest {

  private static final String FIXTURE = "canonical-scan-1e188c0.provenance.json";

  private static ObjectNode realProvenance() {
    try (InputStream in = ProvenanceJsonMapperTest.class.getResourceAsStream(FIXTURE)) {
      if (in == null) {
        throw new IllegalStateException("missing test resource " + FIXTURE);
      }
      return (ObjectNode) StrictJson.parse(in.readAllBytes());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void realScannerProvenanceMapsEveryTypedField() {
    Provenance p = ProvenanceJsonMapper.fromTree(realProvenance(), Side.BASE).domain();

    assertEquals("1.1.0", p.provenanceVersion());
    assertEquals("canonical", p.mode());
    assertEquals(List.of(), p.relaxedCanonicalPreconditions());
    assertEquals("inclusiveci-scanner", p.scanner().name());
    assertEquals("0.1.0", p.scanner().version());
    assertEquals("1e188c088b3ecf5e956e196dfa2ad72bf68a2440", p.scanner().revision());
    assertTrue(p.scanner().trustedTreeClean());
    assertEquals(List.of(), p.scanner().trustedTreeProblems());
    assertEquals(
        "d2f3e92d58502da880a818dd5c13dd821fb4665c2eeaa48ce5d94c0089b61914",
        p.dependenciesLockfileSha256());
    assertEquals("scanner-build", p.build().kind());
    assertEquals("1e188c088b3ecf5e956e196dfa2ad72bf68a2440", p.build().commitSha());
    assertEquals("Source/examples/component-harness", p.build().applicationPath());
    assertEquals(
        "8850857849ae16c2e87c040fd30116200db24ccc289bd1282365a1e4039eabe0",
        p.build().distTreeHashBefore());
    assertEquals(p.build().distTreeHashBefore(), p.build().distTreeHashAfter());
    assertEquals(
        "a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd",
        p.configurationHash());
    assertEquals(List.of(), p.withheldDiagnoses());
    assertEquals(7, p.evidenceFiles().size());
    assertEquals("evidence/confirmation-modal/default/axe.json", p.evidenceFiles().get(0));
    assertEquals(7, p.evidenceDigests().size());
    assertEquals(
        new EvidenceDigest(
            "evidence/confirmation-modal/default/axe.json",
            "f096a86f6dd8a388f36b37c02512696ecd08d414f2d46d9a5fe4b3057127cb70"),
        p.evidenceDigests().get(0));
  }

  @Test
  void rawPreservesTheWholeDocumentIncludingUninterpretedAndUnknownFields() {
    ObjectNode doc = realProvenance();
    doc.put("futureField", "kept");
    ((ObjectNode) doc.get("build")).put("extra", 1);
    ParsedProvenance parsed = ProvenanceJsonMapper.fromTree(doc, Side.HEAD);

    JsonNode raw = parsed.raw();
    assertEquals(doc, raw);
    assertEquals("kept", raw.get("futureField").textValue());
    assertEquals("11.20.0", raw.get("npmVersion").textValue());
    assertEquals("testEngine", raw.get("axeCoreVersionSource").textValue());
    assertEquals("f2332c933681ea38cb1a7a0e8a7bc96a6979fc25", raw.at("/build/treeId").textValue());
    assertEquals(2, raw.at("/build/commands").size());
    assertFalse(raw.at("/dependencies/installedTreeVerified").booleanValue());
    assertEquals(
        "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac",
        raw.at("/configuration/manifestSha256").textValue());

    // Defensive copies: neither the input nor a returned tree can change the stored one.
    doc.put("futureField", "changed");
    ((ObjectNode) raw).remove("npmVersion");
    assertEquals("kept", parsed.raw().get("futureField").textValue());
    assertTrue(parsed.raw().has("npmVersion"));
  }

  @Test
  void withheldDiagnosisEvidenceRefsAreMappedAndOtherMembersKeptRaw() {
    ObjectNode doc = realProvenance();
    ObjectNode diagnosis = ((ArrayNode) doc.get("withheldDiagnoses")).addObject();
    diagnosis.put("componentId", "payment-button");
    diagnosis.put("stateId", "default");
    diagnosis.put("checkType", "AXE");
    diagnosis.put("ruleId", "button-name");
    diagnosis.put("targetMapping", "DECLARED");
    diagnosis.put("stableTargetId", "payment-button");
    diagnosis.put("occurrence", 1);
    diagnosis.put("targetStatus", "EXECUTION_ERROR");
    diagnosis.putArray("evidenceRefs").add("evidence/payment-button/default/axe.json");

    ParsedProvenance parsed = ProvenanceJsonMapper.fromTree(doc, Side.BASE);
    assertEquals(
        List.of("evidence/payment-button/default/axe.json"),
        parsed.domain().withheldDiagnoses().get(0).evidenceRefs());
    assertEquals("button-name", parsed.raw().at("/withheldDiagnoses/0/ruleId").textValue());
  }

  @Test
  void nonScannerBuildNeedsNoDistHashes() {
    ObjectNode doc = realProvenance();
    ObjectNode build = (ObjectNode) doc.get("build");
    build.removeAll();
    build.put("kind", "app-dist");
    build.put("commitSha", "1e188c088b3ecf5e956e196dfa2ad72bf68a2440");
    build.put("applicationPath", "Source/examples/component-harness");
    build.put("distTreeHash", "unverified");
    ((ObjectNode) doc.get("dependencies")).remove("lockfileSha256");

    Provenance p = ProvenanceJsonMapper.fromTree(doc, Side.BASE).domain();
    assertEquals("app-dist", p.build().kind());
    assertNull(p.build().distTreeHashBefore());
    assertNull(p.build().distTreeHashAfter());
    assertNull(p.dependenciesLockfileSha256());
  }

  @Test
  void otherProvenanceVersionIsRejected() {
    ObjectNode doc = realProvenance();
    doc.put("provenanceVersion", "1.0.0");
    ProvenanceInvalidException e =
        assertThrows(
            ProvenanceInvalidException.class, () -> ProvenanceJsonMapper.fromTree(doc, Side.HEAD));
    assertEquals(
        new Problem("PROVENANCE_INVALID", "/provenance/provenanceVersion", Side.HEAD, null, null, null),
        e.problem());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/provenanceVersion",
        "/mode",
        "/relaxedCanonicalPreconditions",
        "/scanner",
        "/scanner/name",
        "/scanner/version",
        "/scanner/revision",
        "/scanner/trustedTreeClean",
        "/scanner/trustedTreeProblems",
        "/dependencies",
        "/build",
        "/build/kind",
        "/build/commitSha",
        "/build/applicationPath",
        "/build/distTreeHashBefore",
        "/build/distTreeHashAfter",
        "/configurationHash",
        "/withheldDiagnoses",
        "/evidenceFiles",
        "/evidenceDigests",
        "/evidenceDigests/0/path",
        "/evidenceDigests/0/sha256"
      })
  void missingRequiredFieldIsRejectedAtItsPointer(String pointer) {
    ObjectNode doc = realProvenance();
    int slash = pointer.lastIndexOf('/');
    ((ObjectNode) doc.at(pointer.substring(0, slash))).remove(pointer.substring(slash + 1));
    ProvenanceInvalidException e =
        assertThrows(
            ProvenanceInvalidException.class, () -> ProvenanceJsonMapper.fromTree(doc, Side.BASE));
    assertEquals(pointer, e.pointer());
    assertEquals("/provenance" + pointer, e.problem().field());
    assertEquals(Side.BASE, e.problem().side());
  }

  @Test
  void mistypedFieldsAreRejectedAtTheirPointer() {
    ObjectNode nullMode = realProvenance();
    nullMode.putNull("mode");
    assertPointer("/mode", nullMode);

    ObjectNode stringClean = realProvenance();
    ((ObjectNode) stringClean.get("scanner")).put("trustedTreeClean", "true");
    assertPointer("/scanner/trustedTreeClean", stringClean);

    ObjectNode numericFile = realProvenance();
    ((ArrayNode) numericFile.get("evidenceFiles")).insert(0, 3);
    assertPointer("/evidenceFiles/0", numericFile);

    ObjectNode lockfile = realProvenance();
    ((ObjectNode) lockfile.get("dependencies")).put("lockfileSha256", 5);
    assertPointer("/dependencies/lockfileSha256", lockfile);

    ObjectNode diagnosis = realProvenance();
    ((ArrayNode) diagnosis.get("withheldDiagnoses")).addObject().put("componentId", "payment-button");
    assertPointer("/withheldDiagnoses/0/evidenceRefs", diagnosis);

    assertPointer("", StrictJson.parse("[]".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }

  private static void assertPointer(String pointer, JsonNode doc) {
    ProvenanceInvalidException e =
        assertThrows(
            ProvenanceInvalidException.class, () -> ProvenanceJsonMapper.fromTree(doc, Side.HEAD));
    assertEquals(pointer, e.pointer());
  }
}
