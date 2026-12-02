package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Integral numbers written in non-integer form (architecture decision A, Req 3.4, 3.11).
 *
 * <p>JSON Schema Draft 2020-12 defines {@code "type": "integer"} as any number with a zero
 * fractional part, so {@code 1.0}, {@code 1e0}, and {@code 1.00} are integers; the Contract_Validator
 * (Ajv, {@code Number.isInteger}) accepts them too. The upload pipeline is {@link StrictJson#parse}
 * (exact BigDecimal), {@link IntegerNormalization} (integral decimals at integer locations become
 * exact integer nodes; decimals outside the numeric limits are rejected), schema conformance, and
 * mapping. Schema {@code minimum} and {@code maximum} therefore always see exact integers.
 */
class IntegralNumberRoundTripTest {

  private static final String EXAMPLE = "examples/valid-button-regression.json";
  private static final Duration QUICK = Duration.ofSeconds(2);
  private static final String REAL_MANIFEST_SHA =
      "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";

  private static ContractSchemas schemas;

  @BeforeAll
  static void load() {
    schemas = ContractFiles.schemas();
  }

  private static String replaced(String text, String literal, String replacement) {
    int at = text.indexOf(literal);
    assertTrue(at >= 0, "fixture literal present: " + literal);
    return text.substring(0, at) + replacement + text.substring(at + literal.length());
  }

  /** Strictly parsed example with the first occurrence of {@code literal} replaced. */
  private static JsonNode parsedReplaced(String literal, String replacement) {
    String text = new String(ContractFiles.read(EXAMPLE), StandardCharsets.UTF_8);
    return StrictJson.parse(replaced(text, literal, replacement).getBytes(StandardCharsets.UTF_8));
  }

  /** Parsed and normalized example with the first occurrence of {@code literal} replaced. */
  private static JsonNode normalizedReplaced(String literal, String replacement) {
    return IntegerNormalization.scanResult(parsedReplaced(literal, replacement));
  }

  private static JsonNode withRepositoryId(String literal) {
    return normalizedReplaced("\"id\": 100000001,", "\"id\": " + literal + ",");
  }

  private static JsonNode withAttempt(String literal) {
    return normalizedReplaced("\"attempt\": 1,", "\"attempt\": " + literal + ",");
  }

  private static List<String> keywordsAt(JsonNode doc, String pointer) {
    return SchemaConformance.violations(doc, schemas.scanResult()).stream()
        .filter(v -> v.pointer().equals(pointer))
        .map(SchemaConformance.SchemaViolation::keyword)
        .toList();
  }

  // ------------------------------------------------------------- accepted integral forms

  @ParameterizedTest(name = "[{index}] {1} -> {2} at {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "/attempt|\"attempt\": 1,|\"attempt\": 1.0,",
        "/attempt|\"attempt\": 1,|\"attempt\": 1e0,",
        "/attempt|\"attempt\": 1,|\"attempt\": 1.00,",
        "/repository/id|\"id\": 100000001,|\"id\": 100000001.0,",
        "/pullRequestNumber|\"pullRequestNumber\": 42,|\"pullRequestNumber\": 4.2e1,",
        "/environment/viewport/width|\"width\": 1280,|\"width\": 1280.0,",
        "/environment/viewport/height|\"height\": 800|\"height\": 8.00e2",
        "/findings/0/occurrence|\"occurrence\": 1,|\"occurrence\": 1.0,"
      })
  void integralNonIntegerLiteralNormalizesToIntegerNode(
      String pointer, String literal, String replacement) {
    JsonNode original = ContractFiles.tree(EXAMPLE);
    JsonNode parsed = parsedReplaced(literal, replacement);
    assertTrue(parsed.at(pointer).isBigDecimal(), "parsed exactly as a BigDecimal node");
    assertNotEquals(original, parsed, "input differs from the integer-literal example");

    JsonNode doc = IntegerNormalization.scanResult(parsed);
    assertTrue(parsed.at(pointer).isBigDecimal(), "input tree is not modified");
    assertTrue(doc.at(pointer).isInt(), "normalized to an int node");
    assertEquals(original, doc, "normalized tree equals the integer-literal example");
    assertEquals(
        List.of(), SchemaConformance.violations(doc, schemas.scanResult()), "schema-conformant");

    ScanResult mapped = ScanResultJsonMapper.fromTree(doc);
    assertEquals(ScanResultJsonMapper.fromTree(original), mapped, "same domain value as integer");
    assertEquals(original, ScanResultJsonMapper.toTree(mapped), "written in integer form");
  }

  @ParameterizedTest
  @CsvSource({"9007199254740993", "9007199254740993.0", "9007199254740993e0"})
  void idBeyond2Pow53IsKeptExactly(String literal) {
    JsonNode doc = withRepositoryId(literal);
    assertTrue(doc.at("/repository/id").isLong(), "exact long node");
    assertEquals(List.of(), SchemaConformance.violations(doc, schemas.scanResult()));

    ScanResult mapped = ScanResultJsonMapper.fromTree(doc);
    assertEquals(9007199254740993L, mapped.repository().id(), "not rounded to 9007199254740992");
    JsonNode written = ScanResultJsonMapper.toTree(mapped).at("/repository/id");
    assertTrue(written.isLong(), "written as a long node");
    assertEquals(9007199254740993L, written.longValue());
  }

  @Test
  void validContractExamplesAreUnchangedByNormalization() {
    for (String name : ContractFiles.VALID_EXAMPLES) {
      JsonNode tree = ContractFiles.tree("examples/" + name);
      assertEquals(tree, IntegerNormalization.scanResult(tree), name);
    }
  }

  // ------------------------------------------------------------- schema bounds are exact

  /** After normalization, minimum and maximum see exact integers (attempt is 1..100). */
  @ParameterizedTest(name = "[{index}] attempt {0} -> {1}")
  @CsvSource({
    "0.0,minimum",
    "101.0,maximum",
    "1.01e2,maximum",
    "1e3,maximum",
    "1e19,maximum",
    "1e20,maximum",
    "18446744073709551666.0,maximum",
    "18446744073709551617,maximum",
    "-18446744073709551615.0,minimum",
    "1e2,",
    "100.0,"
  })
  void boundsApplyExactlyAfterNormalization(String literal, String keyword) {
    JsonNode doc = withAttempt(literal);
    assertTrue(doc.at("/attempt").isIntegralNumber(), "exact integer node");
    assertEquals(keyword == null ? List.of() : List.of(keyword), keywordsAt(doc, "/attempt"));
  }

  @Test
  void valuesBeyondLongBecomeBigIntegerNodes() {
    JsonNode doc = withAttempt("18446744073709551666.0");
    assertTrue(doc.at("/attempt").isBigInteger());
    assertEquals(new BigInteger("18446744073709551666"), doc.at("/attempt").bigIntegerValue());
    assertTrue(withAttempt("1e19").at("/attempt").isBigInteger());
  }

  @Test
  void nonIntegralValueStaysDecimalAndFailsWithType() {
    JsonNode doc = withAttempt("1.5");
    assertTrue(doc.at("/attempt").isBigDecimal(), "not normalized");
    assertEquals(List.of("type"), keywordsAt(doc, "/attempt"));
    assertThrows(ScanResultMappingException.class, () -> ScanResultJsonMapper.fromTree(doc));
  }

  // ------------------------------------------------------------- numeric limits

  @ParameterizedTest
  @CsvSource({"1e1000000", "1e-1000000", "1e21", "1.000000000000000000001", "-1e1000000"})
  void decimalOutsideLimitsIsRejectedBeforeSchema(String literal) {
    JsonNode parsed = parsedReplaced("\"id\": 100000001,", "\"id\": " + literal + ",");
    NumberOutOfLimitsException e =
        assertTimeoutPreemptively(
            QUICK,
            () ->
                assertThrows(
                    NumberOutOfLimitsException.class,
                    () -> IntegerNormalization.scanResult(parsed)));
    assertEquals(List.of("/repository/id"), e.pointers());
    assertEquals(
        List.of(
            new Problem(
                IntegerNormalization.INPUT_NUMBER_OUT_OF_LIMITS,
                "/repository/id",
                Side.HEAD,
                null,
                null,
                null)),
        e.problems(Side.HEAD));
    assertTrue(!e.getMessage().contains("1e"), "message never echoes the number");
  }

  @Test
  void hugeExponentIsRejectedQuicklyByTheLimitRule() {
    assertTimeoutPreemptively(
        QUICK,
        () -> {
          JsonNode parsed =
              parsedReplaced("\"attempt\": 1,", "\"attempt\": 1e1000000,");
          NumberOutOfLimitsException e =
              assertThrows(
                  NumberOutOfLimitsException.class, () -> IntegerNormalization.scanResult(parsed));
          assertEquals(List.of("/attempt"), e.pointers());
          assertEquals(
              IntegerNormalization.INPUT_NUMBER_OUT_OF_LIMITS, e.problems(Side.BASE).get(0).code());
        });
  }

  @Test
  void everyOutOfLimitsLocationIsReported() {
    String text = new String(ContractFiles.read(EXAMPLE), StandardCharsets.UTF_8);
    text = replaced(text, "\"attempt\": 1,", "\"attempt\": 1e999,");
    text = replaced(text, "\"occurrence\": 1,", "\"occurrence\": 1e999,");
    JsonNode parsed = StrictJson.parse(text.getBytes(StandardCharsets.UTF_8));
    NumberOutOfLimitsException e =
        assertThrows(
            NumberOutOfLimitsException.class, () -> IntegerNormalization.scanResult(parsed));
    assertEquals(List.of("/attempt", "/findings/0/occurrence"), e.pointers());
  }

  @Test
  void veryLongDigitStringIsRejectedByNumberLengthLimit() {
    String digits = "1" + "0".repeat(StrictJson.MAX_NUMBER_LENGTH);
    String text = new String(ContractFiles.read(EXAMPLE), StandardCharsets.UTF_8);
    byte[] bytes =
        replaced(text, "\"id\": 100000001,", "\"id\": " + digits + ",")
            .getBytes(StandardCharsets.UTF_8);
    assertTimeoutPreemptively(
        QUICK, () -> assertThrows(UnparsableJsonException.class, () -> StrictJson.parse(bytes)));
  }

  @ParameterizedTest
  @CsvSource({"9223372036854775808", "9223372036854775808.0"})
  void longFieldAboveLongMaxIsRejectedByMapper(String literal) {
    JsonNode doc = withRepositoryId(literal);
    ScanResultMappingException e =
        assertThrows(ScanResultMappingException.class, () -> ScanResultJsonMapper.fromTree(doc));
    assertEquals("/repository/id", e.pointer());
  }

  @ParameterizedTest
  @CsvSource({"2147483648", "2147483648.0"})
  void intFieldAboveIntMaxIsRejectedByMapper(String literal) {
    JsonNode doc =
        normalizedReplaced("\"pullRequestNumber\": 42,", "\"pullRequestNumber\": " + literal + ",");
    ScanResultMappingException e =
        assertThrows(ScanResultMappingException.class, () -> ScanResultJsonMapper.fromTree(doc));
    assertEquals("/pullRequestNumber", e.pointer());
  }

  @Test
  void sharedRuleRejectsDoubleNodesFractionsAndOutOfLimits() {
    assertEquals(1, JsonIntegers.toInt(DecimalNode.valueOf(new BigDecimal("1.000"))));
    assertNull(JsonIntegers.toInt(DoubleNode.valueOf(1.0)), "double nodes fail closed");
    assertNull(JsonIntegers.toInt(DecimalNode.valueOf(new BigDecimal("1.5"))));
    assertNull(JsonIntegers.toLong(DecimalNode.valueOf(new BigDecimal("1E+1000000"))));
    assertTrue(JsonIntegers.withinLimits(new BigDecimal("18446744073709551666.0")));
    assertTrue(!JsonIntegers.withinLimits(new BigDecimal("1E+1000000")));
  }

  // ------------------------------------------------------------- scope of normalization

  @Test
  void otherLocationsAreNotNormalized() {
    JsonNode parsed =
        parsedReplaced("\"runStatus\":", "\"opaque\": 1.0, \"attemptLike\": [1.0], \"runStatus\":");
    JsonNode doc = IntegerNormalization.scanResult(parsed);
    assertTrue(doc.at("/opaque").isBigDecimal());
    assertTrue(doc.at("/attemptLike/0").isBigDecimal());
  }

  @Test
  void provenanceOpaqueDecimalIsPreservedInRaw() {
    String text;
    try (InputStream in =
        IntegralNumberRoundTripTest.class.getResourceAsStream(
            "canonical-scan-1e188c0.provenance.json")) {
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    text = replaced(text, "{", "{\"opaqueNumber\": 1.0, \"opaqueHuge\": 1e1000000,");
    JsonNode tree = StrictJson.parse(text.getBytes(StandardCharsets.UTF_8));

    JsonNode raw = ProvenanceJsonMapper.fromTree(tree, Side.BASE).raw();
    assertTrue(raw.get("opaqueNumber").isBigDecimal(), "not normalized");
    assertEquals(0, new BigDecimal("1.0").compareTo(raw.get("opaqueNumber").decimalValue()));
    assertTrue(raw.get("opaqueHuge").isBigDecimal(), "opaque numbers are not limit-checked");
  }

  // ------------------------------------------------------------- trusted manifest

  private static byte[] manifestWithWidth(String replacement) {
    String text = new String(ContractFiles.manifestBytes(), StandardCharsets.UTF_8);
    return replaced(text, "\"width\": 1280,", "\"width\": " + replacement + ",")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  @Test
  void manifestIntegralWidthMapsEqualAndHashesItsOwnBytes() throws Exception {
    TrustedManifest real = ManifestJsonMapper.fromBytes(ContractFiles.manifestBytes(), schemas);
    byte[] variantBytes = manifestWithWidth("1280.0");
    TrustedManifest variant = ManifestJsonMapper.fromBytes(variantBytes, schemas);

    assertEquals(REAL_MANIFEST_SHA, real.sha256());
    assertEquals(sha256(variantBytes), variant.sha256(), "sha256 of the variant's original bytes");
    assertNotEquals(real.sha256(), variant.sha256());
    assertEquals(
        new TrustedManifest(
            real.manifestId(),
            real.manifestVersion(),
            variant.sha256(),
            real.environment(),
            real.components()),
        variant,
        "maps equal to the real manifest apart from the hash");
  }

  @Test
  void manifestNonIntegralWidthFailsSchema() {
    TrustedConfigurationException e =
        assertThrows(
            TrustedConfigurationException.class,
            () -> ManifestJsonMapper.fromBytes(manifestWithWidth("1280.5"), schemas));
    assertEquals(ManifestJsonMapper.MANIFEST_SCHEMA_INVALID, e.code());
    assertEquals("/environment/viewport/width", e.pointer());
  }

  @Test
  void manifestWidthBeyondLongFailsSchemaMaximum() {
    TrustedConfigurationException e =
        assertThrows(
            TrustedConfigurationException.class,
            () -> ManifestJsonMapper.fromBytes(manifestWithWidth("18446744073709551616.0"), schemas));
    assertEquals(ManifestJsonMapper.MANIFEST_SCHEMA_INVALID, e.code());
    assertEquals("/environment/viewport/width", e.pointer());
  }

  @Test
  void manifestHugeExponentIsRejectedByTheLimitRule() {
    TrustedConfigurationException e =
        assertTimeoutPreemptively(
            QUICK,
            () ->
                assertThrows(
                    TrustedConfigurationException.class,
                    () -> ManifestJsonMapper.fromBytes(manifestWithWidth("1e1000000"), schemas)));
    assertEquals(ManifestJsonMapper.MANIFEST_NUMBER_OUT_OF_LIMITS, e.code());
    assertEquals("/environment/viewport/width", e.pointer());
  }
}
