package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.KeyboardScenarioDecl;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestComponent;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestEnvironment;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestState;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Task 4.3: trusted manifest mapping. The real manifest and schemas are read in place from {@code
 * Source/contracts} through {@link ContractFiles}; mutated copies exist only in memory (one test
 * writes a copy to a JUnit temp directory). Also holds T17 (task 4.6): manifest semantic rules and
 * the skipped self-test rules.
 */
class ManifestJsonMapperTest {

  private static final String MANIFEST_SHA256 =
      "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";

  private static ContractSchemas schemas;
  private static byte[] manifestBytes;
  @BeforeAll
  static void load() {
    schemas = ContractFiles.schemas();
    manifestBytes = ContractFiles.manifestBytes();
  }
  private static ObjectNode manifestTree() {
    return (ObjectNode) StrictJson.parse(manifestBytes);
  }

  private static byte[] bytes(ObjectNode tree) {
    try {
      return new ObjectMapper().writeValueAsBytes(tree);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static TrustedConfigurationException rejected(byte[] bytes) {
    return assertThrows(
        TrustedConfigurationException.class, () -> ManifestJsonMapper.fromBytes(bytes, schemas));
  }

  @Test
  void realManifestBytesHaveThePinnedHashComputedIndependently() throws Exception {
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(manifestBytes);
    assertEquals(MANIFEST_SHA256, HexFormat.of().formatHex(digest));
  }

  @Test
  void tamperedManifestCopyInTempDirectoryIsAConfigurationError(@TempDir Path temp)
      throws IOException {
    ObjectNode tree = manifestTree();
    ((ObjectNode) tree.at("/components/0")).remove("states");
    Path copy = temp.resolve("target-manifest.json");
    Files.write(copy, bytes(tree));
    TrustedConfigurationException e = rejected(Files.readAllBytes(copy));
    assertEquals(ManifestJsonMapper.MANIFEST_SCHEMA_INVALID, e.code());
    assertEquals("/components/0", e.pointer());
    // The real manifest is untouched.
    assertEquals(MANIFEST_SHA256, ManifestJsonMapper.fromBytes(ContractFiles.manifestBytes(), schemas).sha256());
  }

  @Test
  void realManifestMapsWithItsExactByteHash() {
    TrustedManifest m = ManifestJsonMapper.fromBytes(manifestBytes, schemas);

    assertEquals(MANIFEST_SHA256, m.sha256());
    assertEquals("component-harness", m.manifestId());
    assertEquals("1.0.0", m.manifestVersion());
    assertEquals(new ManifestEnvironment("chromium", 1280, 800, "en-US"), m.environment());
    assertEquals(5, m.components().size());
    assertEquals(7, m.components().stream().mapToInt(c -> c.states().size()).sum());
    assertEquals(
        3,
        m.components().stream()
            .flatMap(c -> c.states().stream())
            .mapToInt(s -> s.keyboardScenarios().size())
            .sum());
    assertEquals(
        new ManifestComponent(
            "payment-button",
            List.of("payment-button", "payment-status"),
            List.of(
                new ManifestState(
                    "default",
                    true,
                    List.of(
                        new KeyboardScenarioDecl(
                            "payment-button-keyboard-activation", "payment-button"))))),
        m.components().get(0));
    assertEquals(
        List.of("payment-button", "email-field", "help-tooltip", "confirmation-modal", "legacy-debt"),
        m.components().stream().map(ManifestComponent::componentId).toList());
  }

  @Test
  void hashIsOfTheExactBytesNotTheParsedContent() {
    // Same JSON content, different bytes (compact re-serialization): a different hash.
    TrustedManifest compact = ManifestJsonMapper.fromBytes(bytes(manifestTree()), schemas);
    assertFalse(MANIFEST_SHA256.equals(compact.sha256()));
    assertEquals(
        ManifestJsonMapper.fromBytes(manifestBytes, schemas).components(), compact.components());
  }

  @Test
  void unparsableAndSchemaInvalidManifestsAreConfigurationErrors() {
    TrustedConfigurationException unparsable =
        rejected("{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8));
    assertEquals(ManifestJsonMapper.MANIFEST_UNPARSABLE, unparsable.code());

    ObjectNode tree = manifestTree();
    tree.put("schemaVersion", "2.0.0");
    TrustedConfigurationException schema = rejected(bytes(tree));
    assertEquals(ManifestJsonMapper.MANIFEST_SCHEMA_INVALID, schema.code());
    assertEquals("/schemaVersion", schema.pointer());
  }

  @Test
  void duplicateComponentIdIsRejected() {
    ObjectNode tree = manifestTree();
    ArrayNode components = (ArrayNode) tree.get("components");
    components.add(components.get(0).deepCopy());
    TrustedConfigurationException e = rejected(bytes(tree));
    assertEquals("DUPLICATE_ID", e.code());
    assertEquals("/components/5/componentId", e.pointer());
  }

  @Test
  void scenarioOnUndeclaredStableTargetIsRejected() {
    ObjectNode tree = manifestTree();
    ((ObjectNode) tree.at("/components/0/states/0/keyboardScenarios/0"))
        .put("stableTargetId", "not-declared");
    TrustedConfigurationException e = rejected(bytes(tree));
    assertEquals("SCENARIO_UNDECLARED_TARGET", e.code());
    assertEquals("/components/0/states/0/keyboardScenarios/0/stableTargetId", e.pointer());
  }

  // ---- T17 (task 4.6, Req 3.10, 3.12, 3.13). duplicateComponentIdIsRejected,
  // scenarioOnUndeclaredStableTargetIsRejected, and selfTestOnlyViolationIsAccepted above are
  // part of T17; the cases below complete it. Pointers follow validateManifest in validate.ts.

  @Test
  void duplicateStateIdWithinAComponentIsRejected() {
    ObjectNode tree = manifestTree();
    assertEquals("help-tooltip", tree.at("/components/2/componentId").textValue());
    assertEquals("default", tree.at("/components/2/states/0/stateId").textValue());
    ((ObjectNode) tree.at("/components/2/states/1")).put("stateId", "default");
    TrustedConfigurationException e = rejected(bytes(tree));
    assertEquals("DUPLICATE_ID", e.code());
    assertEquals("/components/2/states/1/stateId", e.pointer());
  }

  @Test
  void duplicateScenarioIdWithinAStateIsRejected() {
    ObjectNode tree = manifestTree();
    ArrayNode scenarios = (ArrayNode) tree.at("/components/0/states/0/keyboardScenarios");
    ObjectNode copy = scenarios.get(0).deepCopy();
    // Same scenarioId, different declared target, so only the duplicate-ID rule can fire.
    copy.put("stableTargetId", "payment-status");
    scenarios.add(copy);
    TrustedConfigurationException e = rejected(bytes(tree));
    assertEquals("DUPLICATE_ID", e.code());
    assertEquals("/components/0/states/0/keyboardScenarios/1/scenarioId", e.pointer());
  }

  @Test
  void sameStateIdInDifferentComponentsIsAccepted() {
    // The real manifest declares stateId "default" in every component.
    TrustedManifest m = ManifestJsonMapper.fromBytes(manifestBytes, schemas);
    assertEquals(
        5,
        m.components().stream()
            .filter(c -> c.states().stream().anyMatch(s -> s.stateId().equals("default")))
            .count());
  }

  @Test
  void selfTestUndeclaredStateIsAccepted() {
    ObjectNode tree = manifestTree();
    ((ObjectNode) tree.at("/selfTests/0/scope/0")).put("stateId", "not-declared");
    TrustedManifest m = ManifestJsonMapper.fromBytes(bytes(tree), schemas);
    assertEquals(ManifestJsonMapper.fromBytes(manifestBytes, schemas).components(), m.components());
  }

  @Test
  void selfTestScenarioTargetMismatchIsAccepted() {
    ObjectNode tree = manifestTree();
    ObjectNode expected = (ObjectNode) tree.at("/selfTests/4/expectedFindings/0");
    assertEquals("modal-focus-contained", expected.get("scenarioId").textValue());
    // outside-dialog is a declared stable target of confirmation-modal, but the scenario drives
    // modal-trigger: only SELF_TEST_SCENARIO_TARGET_MISMATCH applies.
    expected.put("stableTargetId", "outside-dialog");
    TrustedManifest m = ManifestJsonMapper.fromBytes(bytes(tree), schemas);
    assertEquals(ManifestJsonMapper.fromBytes(manifestBytes, schemas).components(), m.components());
  }

  @AfterAll
  static void realManifestOnDiskIsUnchanged() throws Exception {
    byte[] onDisk = Files.readAllBytes(ContractFiles.dir().resolve("target-manifest.json"));
    assertEquals(
        MANIFEST_SHA256, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(onDisk)));
    assertEquals(MANIFEST_SHA256, ManifestJsonMapper.fromBytes(onDisk, schemas).sha256());
  }

  @Test
  void selfTestOnlyViolationIsAccepted() {
    ObjectNode tree = manifestTree();
    ArrayNode selfTests = (ArrayNode) tree.get("selfTests");
    selfTests.add(selfTests.get(0).deepCopy()); // duplicate selfTestId, a self-test-only rule
    TrustedManifest m = ManifestJsonMapper.fromBytes(bytes(tree), schemas);
    assertEquals(5, m.components().size());
  }
}
