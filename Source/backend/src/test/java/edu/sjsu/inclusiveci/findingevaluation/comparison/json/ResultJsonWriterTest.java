package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.inclusiveci.findingevaluation.comparison.AffectedCheck;
import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonEngine;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonRequest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidatedSideEvidence;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Task 9.1: canonical JSON output of {@link ResultJsonWriter} (Req 15.2, 15.4). */
class ResultJsonWriterTest {

  private static final ExpectedComparison EXPECTED =
      new ExpectedComparison(
          1L,
          7,
          "00000000-0000-4000-8000-000000000001",
          1,
          BaseSelection.MERGE_BASE,
          "a".repeat(40),
          "b".repeat(40),
          "c".repeat(64),
          "d".repeat(64),
          "e".repeat(40));

  private static final String EXPECTED_JSON =
      "{\"attempt\":1,\"baseSelection\":\"MERGE_BASE\",\"baseSha\":\"" + "a".repeat(40)
          + "\",\"configurationHash\":\"" + "d".repeat(64)
          + "\",\"headSha\":\"" + "b".repeat(40)
          + "\",\"manifestSha256\":\"" + "c".repeat(64)
          + "\",\"pullRequestNumber\":7,\"repositoryId\":1"
          + ",\"runId\":\"00000000-0000-4000-8000-000000000001\""
          + ",\"scannerRevision\":\"" + "e".repeat(40) + "\"}";

  private static TreeMap<Classification, Integer> counts(Map<Classification, Integer> nonZero) {
    TreeMap<Classification, Integer> m = new TreeMap<>();
    for (Classification c : Classification.values()) {
      m.put(c, nonZero.getOrDefault(c, 0));
    }
    return m;
  }

  private static String utf8(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  /** A small gap result with one UNVERIFIED group, written to an exact byte string. */
  private static ComparisonResult smallGapResult() {
    CoverageEntry gap =
        new CoverageEntry(
            "c1", "s1", false, TargetStatus.COMPLETED, TargetStatus.TARGET_MISSING, null,
            "TARGET_NOT_FOUND",
            List.of(new AffectedCheck(Side.HEAD, CheckType.AXE, null, AffectedCheck.MISSING, null)));
    ClassifiedFinding unverified =
        new ClassifiedFinding(
            Classification.UNVERIFIED, "fp1:" + "0".repeat(64), FindingType.AXE_RULE, "c1", "s1",
            "button-name", null, TargetMapping.DECLARED, "t1", null, null, null, 1, 0, null, null,
            null, List.of("artifacts/base/a.json"), List.of());
    return new ComparisonResult(
        ComparisonResult.COMPARATOR_VERSION, ComparisonResult.FINGERPRINT_VERSION,
        ComparisonStatus.COMPARABLE_INCOMPLETE, EXPECTED, List.of(), List.of(gap),
        List.of(unverified), counts(Map.of(Classification.UNVERIFIED, 1)), false);
  }

  @Test
  void knownSmallResultHasExactBytes() {
    String expected =
        "{\"comparatorVersion\":\"0.1.0\""
            + ",\"counts\":{\"AMBIGUOUS\":0,\"EXISTING\":0,\"NEW\":0,\"RESOLVED\":0,\"UNMAPPED\":0,"
            + "\"UNVERIFIED\":1}"
            + ",\"coverage\":[{\"affectedChecks\":[{\"checkType\":\"AXE\",\"side\":\"HEAD\","
            + "\"status\":\"MISSING\"}],\"baseStatus\":\"COMPLETED\",\"comparable\":false,"
            + "\"componentId\":\"c1\",\"headErrorCode\":\"TARGET_NOT_FOUND\","
            + "\"headStatus\":\"TARGET_MISSING\",\"stateId\":\"s1\"}]"
            + ",\"decisionInputsComplete\":false"
            + ",\"expected\":" + EXPECTED_JSON
            + ",\"findings\":[{\"baseCount\":1,\"baseEvidenceRefs\":[\"artifacts/base/a.json\"],"
            + "\"classification\":\"UNVERIFIED\",\"componentId\":\"c1\",\"findingType\":\"AXE_RULE\","
            + "\"fingerprint\":\"fp1:" + "0".repeat(64) + "\",\"headCount\":0,"
            + "\"headEvidenceRefs\":[],\"ruleId\":\"button-name\",\"stableTargetId\":\"t1\","
            + "\"stateId\":\"s1\",\"targetMapping\":\"DECLARED\"}]"
            + ",\"fingerprintVersion\":\"fp1\""
            + ",\"problems\":[]"
            + ",\"status\":\"COMPARABLE_INCOMPLETE\"}";
    byte[] bytes = ResultJsonWriter.write(smallGapResult());
    assertEquals(expected, utf8(bytes));
    assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), bytes);
    assertFalse(utf8(bytes).endsWith("\n"), "no trailing newline");
  }

  @Test
  void problemsOmitNullValuesAndKeepSortedKeys() {
    List<Problem> problems =
        List.of(
            new Problem("SCANNER_MISMATCH", "/scanner/revision", null, "x", "y", "z"),
            new Problem("EXECUTABLE_OVERRIDE", "/toolchain/executableOverride", Side.HEAD, null,
                null, null));
    ComparisonResult r =
        new ComparisonResult(
            "0.1.0", "fp1", ComparisonStatus.INCOMPATIBLE, EXPECTED, problems, List.of(), List.of(),
            counts(Map.of()), false);
    String json = utf8(ResultJsonWriter.write(r));
    assertTrue(
        json.contains(
            "\"problems\":[{\"baseValue\":\"x\",\"code\":\"SCANNER_MISMATCH\",\"expectedValue\":\"z\","
                + "\"field\":\"/scanner/revision\",\"headValue\":\"y\"},"
                + "{\"code\":\"EXECUTABLE_OVERRIDE\",\"field\":\"/toolchain/executableOverride\","
                + "\"side\":\"HEAD\"}]"),
        json);
    assertTrue(json.contains("\"coverage\":[]"), json);
    assertTrue(json.contains("\"findings\":[]"), json);
    assertFalse(json.contains("null"), json);
    assertKeysSortedEverywhere(json);
  }

  @Test
  void findingImpactsSideOccurrenceAndSelectorAreWritten() {
    ClassifiedFinding existing =
        new ClassifiedFinding(
            Classification.EXISTING, "fp1:" + "1".repeat(64), FindingType.AXE_RULE, "c1", "s1",
            "label", null, TargetMapping.DECLARED, "t1", null, null, null, 1, 1, Impact.SERIOUS,
            Impact.CRITICAL, ImpactChange.WORSENED, List.of("b.json"), List.of("h.json"));
    ClassifiedFinding unmapped =
        new ClassifiedFinding(
            Classification.UNMAPPED, null, FindingType.AXE_RULE, "c1", "s1", "label", null,
            TargetMapping.UNMAPPED, null, Side.HEAD, 2, "#x > \"q\"", 0, 1, null, null, null,
            List.of(), List.of("h.json"));
    ComparisonResult r =
        new ComparisonResult(
            "0.1.0", "fp1", ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED, List.of(), List.of(),
            List.of(existing, unmapped),
            counts(Map.of(Classification.EXISTING, 1, Classification.UNMAPPED, 1)), false);
    String json = utf8(ResultJsonWriter.write(r));
    assertTrue(
        json.contains(
            "\"baseImpact\":\"SERIOUS\",\"classification\":\"EXISTING\""), json);
    assertTrue(json.contains("\"headImpact\":\"CRITICAL\",\"impactChange\":\"WORSENED\""), json);
    assertTrue(
        json.contains(
            "\"headEvidenceRefs\":[\"h.json\"],\"occurrence\":2,\"ruleId\":\"label\","
                + "\"selector\":\"#x > \\\"q\\\"\",\"side\":\"HEAD\",\"stateId\":\"s1\","
                + "\"targetMapping\":\"UNMAPPED\"}"),
        json);
    assertKeysSortedEverywhere(json);
  }

  @Test
  void countsAlwaysHaveAllSixClassifications() {
    // ComparisonResult accepts a partial map; the writer still emits all six (absent as 0).
    ComparisonResult r =
        new ComparisonResult(
            "0.1.0", "fp1", ComparisonStatus.INCOMPATIBLE, EXPECTED,
            List.of(new Problem("SIDE_MISMATCH", "/side", Side.BASE, null, null, null)), List.of(),
            List.of(), new TreeMap<>(Map.of(Classification.NEW, 0)), false);
    JsonNode counts = StrictJson.parse(ResultJsonWriter.write(r)).get("counts");
    List<String> names = new ArrayList<>();
    counts.fieldNames().forEachRemaining(names::add);
    assertEquals(
        List.of("AMBIGUOUS", "EXISTING", "NEW", "RESOLVED", "UNMAPPED", "UNVERIFIED"), names);
    counts.elements().forEachRemaining(n -> {
      assertTrue(n.isInt(), "integer literal");
      assertEquals(0, n.intValue());
    });
  }

  @Test
  void writeIsIdempotentAndReparsesToSameBytes() throws Exception {
    ComparisonResult r = smallGapResult();
    byte[] first = ResultJsonWriter.write(r);
    assertArrayEquals(first, ResultJsonWriter.write(r));
    // Parse, sort keys independently, and write compactly: the bytes do not change.
    JsonNode parsed = StrictJson.parse(first);
    byte[] rewritten = new ObjectMapper().writeValueAsBytes(ResultJsonWriter.sortKeys(parsed));
    assertArrayEquals(first, rewritten);
  }

  @Test
  void t1EngineResultIsWrittenIdenticallyAndWithoutTimestamps() {
    TrustedManifest manifest = ExampleDerivations.manifest();
    ExampleDerivations.Pair t1 = ExampleDerivations.t1Pair();
    ComparisonRequest request =
        new ComparisonRequest(
            t1.expected(), valid(t1.base(), manifest), valid(t1.head(), manifest), manifest);
    ComparisonResult a = new ComparisonEngine().compare(request);
    ComparisonResult b = new ComparisonEngine().compare(request);
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, a.status());
    byte[] bytesA = ResultJsonWriter.write(a);
    assertArrayEquals(bytesA, ResultJsonWriter.write(a));
    assertArrayEquals(bytesA, ResultJsonWriter.write(b));
    String json = utf8(bytesA);
    assertKeysSortedEverywhere(json);
    assertFalse(json.contains(t1.base().startedAt()), "no run timestamp");
    assertFalse(json.contains(t1.head().completedAt()), "no run timestamp");
    assertFalse(json.contains("startedAt") || json.contains("completedAt"), json);
    assertFalse(json.contains("message"), "no raw finding message");
    assertTrue(json.contains("\"classification\":\"NEW\""), json);
    assertTrue(json.contains("\"classification\":\"EXISTING\""), json);
    assertTrue(json.contains("\"decisionInputsComplete\":true"), json);
  }

  private static ValidatedSideEvidence valid(ScanResult r, TrustedManifest manifest) {
    ValidationOutcome outcome =
        EvidenceValidator.validate(r, ProvenanceFixtures.canonicalFor(r), manifest);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, outcome::toString).evidence();
  }

  /** Every object in the document has keys in ascending {@link String#compareTo} order. */
  private static void assertKeysSortedEverywhere(String json) {
    assertSorted(StrictJson.parse(json.getBytes(StandardCharsets.UTF_8)), "");
    assertFalse(json.contains(" ") && !json.contains("#x > "), "no insignificant whitespace");
    assertFalse(json.contains("\n") || json.contains("\t") || json.contains("\r"), json);
  }

  private static void assertSorted(JsonNode node, String pointer) {
    if (node.isObject()) {
      String previous = null;
      for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
        String name = it.next();
        assertTrue(previous == null || previous.compareTo(name) < 0, pointer + ": " + name);
        previous = name;
        assertSorted(node.get(name), pointer + "/" + name);
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        assertSorted(node.get(i), pointer + "/" + i);
      }
    }
  }
}
