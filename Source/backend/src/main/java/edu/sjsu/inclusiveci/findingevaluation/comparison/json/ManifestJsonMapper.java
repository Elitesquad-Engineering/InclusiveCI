package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.KeyboardScenarioDecl;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestComponent;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestEnvironment;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestState;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SchemaConformance.SchemaViolation;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Reads the trusted target manifest ({@code target-manifest.schema.json} 1.0.0) into a {@link
 * TrustedManifest} (Req 3.8, 3.10, 3.12, 3.13).
 *
 * <ol>
 *   <li>sha256 of the exact bytes, before any parsing (Req 3.8).
 *   <li>Strict parse ({@link StrictJson}); failure throws {@link TrustedConfigurationException}
 *       {@value #MANIFEST_UNPARSABLE}.
 *   <li>Integer normalization of the parsed tree ({@link IntegerNormalization#manifest}): an
 *       integral decimal such as {@code 1280.0} at an integer location becomes an exact integer
 *       node; a decimal outside the numeric limits throws {@value #MANIFEST_NUMBER_OUT_OF_LIMITS}.
 *       The sha256 of step 1 is of the original bytes and is unaffected.
 *   <li>Schema conformance against {@link ContractSchemas#manifest()}; any violation throws {@value
 *       #MANIFEST_SCHEMA_INVALID} at the first violation's pointer (sorted by pointer).
 *   <li>The comparison-relevant semantic rules of {@code validateManifest} in {@code
 *       Source/contracts/src/validate.ts}, with its codes and pointers: {@code DUPLICATE_ID} for a
 *       duplicate componentId, a duplicate stateId within a component, or a duplicate scenarioId
 *       within a state; {@code SCENARIO_UNDECLARED_TARGET} for a keyboard scenario whose
 *       stableTargetId is not one of its component's stableTargets. Together they make every
 *       (componentId, stateId) pair identify exactly one state. Errors are collected in {@code
 *       validate.ts} order and the first one is thrown.
 *   <li>Mapping. Integer members (viewport width and height) use the same {@link JsonIntegers} rule
 *       as the scan result mapper, so {@code 1280.0} maps to 1280; a value that rule rejects throws
 *       {@value #MANIFEST_MAPPING_INVALID}.
 * </ol>
 *
 * <p>The self-test rules of {@code validateManifest} are deliberately skipped (Req 3.13): duplicate
 * selfTestId ({@code DUPLICATE_ID} under {@code /selfTests}), {@code SELF_TEST_UNDECLARED_STATE},
 * {@code SELF_TEST_OUT_OF_SCOPE}, {@code SELF_TEST_UNDECLARED_TARGET}, {@code
 * SELF_TEST_SCENARIO_TARGET_MISMATCH}, and {@code SELF_TEST_AXE_DISABLED}. Self-tests only verify
 * the scanner against fixtures and do not affect comparison; they are not mapped.
 */
public final class ManifestJsonMapper {

  /** Manifest bytes are not one strict JSON document. */
  public static final String MANIFEST_UNPARSABLE = "MANIFEST_UNPARSABLE";

  /**
   * Manifest has a decimal at an integer location outside the {@link JsonIntegers} numeric limits
   * ({@link IntegerNormalization}); checked before schema conformance.
   */
  public static final String MANIFEST_NUMBER_OUT_OF_LIMITS = "MANIFEST_NUMBER_OUT_OF_LIMITS";

  /** Manifest does not conform to {@code target-manifest.schema.json}. */
  public static final String MANIFEST_SCHEMA_INVALID = "MANIFEST_SCHEMA_INVALID";

  /**
   * Schema-conformant manifest with a value the mapper cannot represent exactly, for example an
   * integer member that is not an integral number in int range under {@link JsonIntegers}.
   */
  public static final String MANIFEST_MAPPING_INVALID = "MANIFEST_MAPPING_INVALID";

  /** {@code validate.ts} code for duplicate component, state, or scenario IDs. */
  public static final String DUPLICATE_ID = "DUPLICATE_ID";

  /** {@code validate.ts} code for a scenario driving an undeclared stable target. */
  public static final String SCENARIO_UNDECLARED_TARGET = "SCENARIO_UNDECLARED_TARGET";

  private ManifestJsonMapper() {}

  /**
   * Parses, validates, and maps the trusted manifest.
   *
   * @throws TrustedConfigurationException naming the failing rule code and JSON Pointer
   */
  public static TrustedManifest fromBytes(byte[] bytes, ContractSchemas schemas) {
    Objects.requireNonNull(bytes, "bytes");
    Objects.requireNonNull(schemas, "schemas");
    String sha256 = sha256(bytes);

    JsonNode root;
    try {
      root = StrictJson.parse(bytes);
    } catch (UnparsableJsonException e) {
      throw new TrustedConfigurationException(
          MANIFEST_UNPARSABLE, "", "trusted manifest is unparsable: " + e.getMessage(), e);
    }

    try {
      root = IntegerNormalization.manifest(root);
    } catch (NumberOutOfLimitsException e) {
      throw new TrustedConfigurationException(
          MANIFEST_NUMBER_OUT_OF_LIMITS,
          e.pointers().get(0),
          "trusted manifest has a number outside the numeric limits",
          e);
    }

    List<SchemaViolation> violations = SchemaConformance.violations(root, schemas.manifest());
    if (!violations.isEmpty()) {
      SchemaViolation first = violations.get(0);
      throw new TrustedConfigurationException(
          MANIFEST_SCHEMA_INVALID,
          first.pointer(),
          "trusted manifest fails schema keyword '"
              + first.keyword()
              + "' ("
              + violations.size()
              + " violation(s))");
    }

    List<TrustedConfigurationException> semantic = semanticErrors(root);
    if (!semantic.isEmpty()) {
      throw semantic.get(0);
    }
    return map(root, sha256);
  }

  /** Comparison-relevant {@code validateManifest} rules, in {@code validate.ts} order. */
  private static List<TrustedConfigurationException> semanticErrors(JsonNode root) {
    List<TrustedConfigurationException> errors = new ArrayList<>();
    Set<String> componentIds = new HashSet<>();
    JsonNode components = root.get("components");
    for (int ci = 0; ci < components.size(); ci++) {
      JsonNode component = components.get(ci);
      String cPath = "/components/" + ci;
      String componentId = component.get("componentId").textValue();
      if (!componentIds.add(componentId)) {
        errors.add(duplicate(cPath + "/componentId", "componentId " + componentId));
      }
      Set<String> stableTargets = new HashSet<>();
      component.get("stableTargets").forEach(t -> stableTargets.add(t.textValue()));
      Set<String> stateIds = new HashSet<>();
      JsonNode states = component.get("states");
      for (int si = 0; si < states.size(); si++) {
        JsonNode state = states.get(si);
        String sPath = cPath + "/states/" + si;
        String stateId = state.get("stateId").textValue();
        if (!stateIds.add(stateId)) {
          errors.add(duplicate(sPath + "/stateId", "stateId " + stateId + " in " + componentId));
        }
        Set<String> scenarioIds = new HashSet<>();
        JsonNode scenarios = state.get("keyboardScenarios");
        for (int ki = 0; ki < scenarios.size(); ki++) {
          JsonNode scenario = scenarios.get(ki);
          String kPath = sPath + "/keyboardScenarios/" + ki;
          String scenarioId = scenario.get("scenarioId").textValue();
          if (!scenarioIds.add(scenarioId)) {
            errors.add(duplicate(kPath + "/scenarioId", "scenarioId " + scenarioId));
          }
          String target = scenario.get("stableTargetId").textValue();
          if (!stableTargets.contains(target)) {
            errors.add(
                new TrustedConfigurationException(
                    SCENARIO_UNDECLARED_TARGET,
                    kPath + "/stableTargetId",
                    "scenario "
                        + scenarioId
                        + " drives "
                        + target
                        + ", which is not a stable target of "
                        + componentId));
          }
        }
      }
    }
    // Self-test rules are intentionally not checked (Req 3.13); see the class comment.
    return errors;
  }

  private static TrustedConfigurationException duplicate(String pointer, String what) {
    return new TrustedConfigurationException(DUPLICATE_ID, pointer, "duplicate " + what);
  }

  /** Maps a schema-conformant, semantically valid manifest; shapes are guaranteed by the schema. */
  private static TrustedManifest map(JsonNode root, String sha256) {
    JsonNode env = root.get("environment");
    JsonNode viewport = env.get("viewport");
    ManifestEnvironment environment =
        new ManifestEnvironment(
            env.get("browser").get("name").textValue(),
            requiredInt(viewport.get("width"), "/environment/viewport/width"),
            requiredInt(viewport.get("height"), "/environment/viewport/height"),
            env.get("locale").textValue());
    List<ManifestComponent> components = new ArrayList<>();
    for (JsonNode c : root.get("components")) {
      List<String> stableTargets = new ArrayList<>();
      c.get("stableTargets").forEach(t -> stableTargets.add(t.textValue()));
      List<ManifestState> states = new ArrayList<>();
      for (JsonNode s : c.get("states")) {
        List<KeyboardScenarioDecl> scenarios = new ArrayList<>();
        for (JsonNode k : s.get("keyboardScenarios")) {
          scenarios.add(
              new KeyboardScenarioDecl(
                  k.get("scenarioId").textValue(), k.get("stableTargetId").textValue()));
        }
        states.add(
            new ManifestState(s.get("stateId").textValue(), s.get("axe").booleanValue(), scenarios));
      }
      components.add(
          new ManifestComponent(c.get("componentId").textValue(), stableTargets, states));
    }
    return new TrustedManifest(
        root.get("manifestId").textValue(),
        root.get("manifestVersion").textValue(),
        sha256,
        environment,
        components);
  }

  /** Integer member under the shared {@link JsonIntegers} rule; never silently truncated. */
  private static int requiredInt(JsonNode node, String pointer) {
    Integer value = JsonIntegers.toInt(node);
    if (value == null) {
      throw new TrustedConfigurationException(
          MANIFEST_MAPPING_INVALID, pointer, "expected an integer in int range");
    }
    return value;
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every Java platform", e);
    }
  }
}
