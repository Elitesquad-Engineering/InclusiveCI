package edu.sjsu.inclusiveci.findingevaluation.policy.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyDecision;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyEvaluator;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyOutcome;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyReason;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicySnapshot;
import edu.sjsu.inclusiveci.findingevaluation.policy.ReasonCode;
import edu.sjsu.inclusiveci.findingevaluation.policy.ReasonSeverity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Canonical JSON for {@link PolicyDecision} (Req 1.5, 7.4, 7.5, 5.4; PT14 and PT16 JSON parts). */
class PolicyDecisionJsonWriterTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String MARKER = "MARKER-5d2e81";

  private static final String A40 = "a".repeat(40);
  private static final String B40 = "b".repeat(40);
  private static final String C64 = "c".repeat(64);
  private static final String D64 = "d".repeat(64);
  private static final String E40 = "e".repeat(40);
  private static final String RUN_ID = "123e4567-e89b-42d3-a456-426614174000";

  private static final ExpectedComparison EXPECTED =
      new ExpectedComparison(
          1L, 7, RUN_ID, 1, BaseSelection.MERGE_BASE, A40, B40, C64, D64, E40);

  /** Every component name of PolicyDecision, ExpectedComparison, PolicyReason and the counts. */
  private static final Set<String> ALLOWED_KEYS =
      Set.of(
          "outcome", "policyId", "policyVersion", "comparatorVersion", "fingerprintVersion",
          "comparisonStatus", "expected", "reasons", "severityCounts",
          "repositoryId", "pullRequestNumber", "runId", "attempt", "baseSelection", "baseSha",
          "headSha", "manifestSha256", "configurationHash", "scannerRevision",
          "code", "severity", "classification", "findingType", "componentId", "stateId", "ruleId",
          "scenarioId", "stableTargetId", "fingerprint", "impact", "impactChange", "problemCode",
          "problemField", "side", "baseStatus", "headStatus", "baseErrorCode", "headErrorCode",
          "INCONCLUSIVE", "BLOCKING", "WARNING", "INFO");

  // ------------------------------------------------------------------ exact bytes

  @Test
  void smallDecisionHasExactCanonicalBytes() {
    String expected =
        "{\"comparatorVersion\":\"0.1.0\",\"comparisonStatus\":\"COMPARABLE_COMPLETE\","
            + "\"expected\":{\"attempt\":1,\"baseSelection\":\"MERGE_BASE\",\"baseSha\":\"" + A40
            + "\",\"configurationHash\":\"" + D64 + "\",\"headSha\":\"" + B40
            + "\",\"manifestSha256\":\"" + C64 + "\",\"pullRequestNumber\":7,\"repositoryId\":1,"
            + "\"runId\":\"" + RUN_ID + "\",\"scannerRevision\":\"" + E40 + "\"},"
            + "\"fingerprintVersion\":\"fp1\",\"outcome\":\"BLOCK\","
            + "\"policyId\":\"inclusiveci-default\",\"policyVersion\":\"0.1.0\","
            + "\"reasons\":["
            + "{\"classification\":\"NEW\",\"code\":\"NEW_AXE_BLOCKING_IMPACT\","
            + "\"componentId\":\"payment-button\",\"findingType\":\"AXE_RULE\","
            + "\"fingerprint\":\"" + fp('a') + "\",\"impact\":\"CRITICAL\","
            + "\"ruleId\":\"button-name\",\"severity\":\"BLOCKING\","
            + "\"stableTargetId\":\"pay-button\",\"stateId\":\"default\"},"
            + "{\"classification\":\"EXISTING\",\"code\":\"EXISTING_FINDING\","
            + "\"componentId\":\"legacy-debt\",\"findingType\":\"AXE_RULE\","
            + "\"fingerprint\":\"" + fp('b') + "\",\"impact\":\"SERIOUS\","
            + "\"impactChange\":\"UNCHANGED\",\"ruleId\":\"label\",\"severity\":\"INFO\","
            + "\"stableTargetId\":\"legacy-input\",\"stateId\":\"default\"}],"
            + "\"severityCounts\":{\"BLOCKING\":1,\"INCONCLUSIVE\":0,\"INFO\":1,\"WARNING\":0}}";

    byte[] bytes = PolicyDecisionJsonWriter.write(smallDecision());

    assertEquals(expected, new String(bytes, StandardCharsets.UTF_8));
    assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), bytes);
  }

  @Test
  void nullMembersAreOmittedAndReasonsAlwaysWritten() throws IOException {
    PolicyReason bare = reason(ReasonCode.RESULT_INCONSISTENT, ReasonSeverity.INCONCLUSIVE);
    PolicyDecision d = decision(PolicyOutcome.INCONCLUSIVE, List.of(bare), counts(1, 0, 0, 0));

    JsonNode tree = MAPPER.readTree(PolicyDecisionJsonWriter.write(d));
    JsonNode r = tree.get("reasons").get(0);
    assertEquals(List.of("code", "severity"), fieldNames(r));
    assertEquals("RESULT_INCONSISTENT", r.get("code").asText());
    assertFalse(tree.toString().contains("null"));

    JsonNode empty =
        MAPPER.readTree(
            PolicyDecisionJsonWriter.write(
                decision(PolicyOutcome.PASS, List.of(), counts(0, 0, 0, 0))));
    assertTrue(empty.get("reasons").isArray());
    assertEquals(0, empty.get("reasons").size());
  }

  @Test
  void allFourSeverityCountsAreAlwaysWritten() throws IOException {
    SortedMap<ReasonSeverity, Integer> partial = new TreeMap<>();
    partial.put(ReasonSeverity.BLOCKING, 2);
    PolicyDecision d = decision(PolicyOutcome.BLOCK, List.of(), partial);

    JsonNode counts = MAPPER.readTree(PolicyDecisionJsonWriter.write(d)).get("severityCounts");
    assertEquals(List.of("BLOCKING", "INCONCLUSIVE", "INFO", "WARNING"), fieldNames(counts));
    assertEquals(2, counts.get("BLOCKING").intValue());
    assertTrue(counts.get("BLOCKING").isIntegralNumber());
    assertEquals(0, counts.get("INCONCLUSIVE").intValue());
    assertEquals(0, counts.get("INFO").intValue());
    assertEquals(0, counts.get("WARNING").intValue());
  }

  @Test
  void outputIsCompactSortedAndStable() throws IOException {
    for (PolicyDecision d :
        List.of(
            smallDecision(),
            evaluate(JsonComparisonRealEvidenceT14Test.runA()),
            evaluate(JsonComparisonRealEvidenceT14Test.runB()),
            evaluate(incompatible()))) {
      byte[] bytes = PolicyDecisionJsonWriter.write(d);
      assertCanonical(bytes);
      assertArrayEquals(bytes, PolicyDecisionJsonWriter.write(d), "writing twice");
    }
  }

  @Test
  void nullDecisionIsRejected() {
    NullPointerException e =
        assertThrows(NullPointerException.class, () -> PolicyDecisionJsonWriter.write(null));
    assertEquals("decision", e.getMessage());
  }

  // ------------------------------------------------------------------ PT14 JSON part

  @Test
  void shuffledInputsProduceByteIdenticalJson() {
    for (ComparisonResult result :
        List.of(
            JsonComparisonRealEvidenceT14Test.runA(),
            JsonComparisonRealEvidenceT14Test.runB(),
            incompatible(),
            incompleteWithFindings())) {
      byte[] reference = PolicyDecisionJsonWriter.write(evaluate(result));
      boolean anyOrderChanged = false;
      for (long seed = 1; seed <= 20; seed++) {
        ComparisonResult shuffled = shuffle(result, new Random(seed));
        anyOrderChanged |=
            !shuffled.findings().equals(result.findings())
                || !shuffled.coverage().equals(result.coverage())
                || !shuffled.problems().equals(result.problems());
        assertArrayEquals(
            reference, PolicyDecisionJsonWriter.write(evaluate(shuffled)), "seed " + seed);
      }
      assertTrue(anyOrderChanged, "no seed changed the input order");
    }
  }

  // ------------------------------------------------------------------ PT16 JSON part

  @Test
  void markerInRealFindingMessageSelectorAndHelpUrlNeverAppears() throws IOException {
    byte[] headScan = JsonComparisonRealEvidenceT14Test.side("A-head").result();
    String planted =
        new String(headScan, StandardCharsets.UTF_8)
            .replace(
                "\"Buttons must have discernible text\"",
                "\"Buttons must have discernible text " + MARKER + "\"")
            .replace(
                "\"https://dequeuniversity.com/rules/axe/4.14/button-name?application=playwright\"",
                "\"https://example.invalid/" + MARKER + "\"")
            .replace(
                "\"button[data-testid=\\\"payment-button\\\"]\"",
                "\"button[data-" + MARKER + "]\"");
    assertEquals(3, countOccurrences(planted, MARKER), "marker planted three times");
    SideDocuments head =
        new SideDocuments(
            planted.getBytes(StandardCharsets.UTF_8),
            JsonComparisonRealEvidenceT14Test.side("A-head").provenance());

    ComparisonResult result =
        JsonComparisonRealEvidenceT14Test.compare(
            JsonComparisonRealEvidenceT14Test.expected(
                JsonComparisonRealEvidenceT14Test.RUN_A,
                JsonComparisonRealEvidenceT14Test.R0,
                JsonComparisonRealEvidenceT14Test.R1,
                JsonComparisonRealEvidenceT14Test.SCANNER_REVISION),
            JsonComparisonRealEvidenceT14Test.side("A-base"),
            head);
    PolicyDecision d = evaluate(result);
    // The planted scan was accepted and still produces the run A decision.
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, result.status());
    assertEquals(PolicyOutcome.BLOCK, d.outcome());

    assertNoUntrustedText(PolicyDecisionJsonWriter.write(d));
  }

  @Test
  void markerInProblemValuesSelectorAndEvidenceRefsNeverAppears() throws IOException {
    ComparisonResult incompatible =
        result(
            ComparisonStatus.INCOMPATIBLE,
            List.of(
                new Problem(
                    "PROVENANCE_RELAXED_PRECONDITIONS", "/provenance/relaxed", Side.HEAD,
                    MARKER + "-base", MARKER + "-head", MARKER + "-expected")),
            List.of(),
            List.of());
    ClassifiedFinding unmapped =
        new ClassifiedFinding(
            Classification.UNMAPPED, null, FindingType.AXE_RULE, "payment-button", "default",
            "color-contrast", null, TargetMapping.UNMAPPED, null, Side.HEAD, 0,
            "div." + MARKER, 0, 1, null, Impact.SERIOUS, null, List.of(),
            List.of("evidence/" + MARKER + ".json"));
    ComparisonResult withUnmapped =
        result(
            ComparisonStatus.COMPARABLE_COMPLETE,
            List.of(),
            List.of(comparable("payment-button", "default")),
            List.of(unmapped));

    for (ComparisonResult r : List.of(incompatible, withUnmapped)) {
      PolicyDecision d = evaluate(r);
      assertEquals(PolicyOutcome.INCONCLUSIVE, d.outcome());
      assertNoUntrustedText(PolicyDecisionJsonWriter.write(d));
    }
  }

  // ------------------------------------------------------------------ assertions

  private static void assertNoUntrustedText(byte[] bytes) throws IOException {
    String json = new String(bytes, StandardCharsets.UTF_8);
    assertFalse(json.contains(MARKER), json);
    Set<String> keys = new HashSet<>();
    collectKeys(MAPPER.readTree(bytes), keys);
    assertTrue(ALLOWED_KEYS.containsAll(keys), "unexpected keys: " + keys);
    for (String forbidden :
        List.of(
            "message", "helpUrl", "selector", "baseValue", "headValue", "expectedValue",
            "evidenceRefs", "baseEvidenceRefs", "headEvidenceRefs", "timestamp", "createdAt",
            "evaluatedAt")) {
      assertFalse(keys.contains(forbidden), forbidden);
    }
  }

  /** Compact (equal to Jackson's compact re-serialization), sorted keys, no trailing newline. */
  private static void assertCanonical(byte[] bytes) throws IOException {
    JsonNode tree = MAPPER.readTree(bytes);
    assertArrayEquals(MAPPER.writeValueAsBytes(tree), bytes, "no insignificant whitespace");
    assertNotEquals('\n', bytes[bytes.length - 1]);
    assertNotEquals((byte) 0xEF, bytes[0], "no byte order mark");
    assertSortedEverywhere(tree);
  }

  private static void assertSortedEverywhere(JsonNode node) {
    if (node.isObject()) {
      List<String> names = fieldNames(node);
      List<String> sorted = new ArrayList<>(names);
      sorted.sort(String::compareTo);
      assertEquals(sorted, names);
      node.elements().forEachRemaining(PolicyDecisionJsonWriterTest::assertSortedEverywhere);
    } else if (node.isArray()) {
      node.elements().forEachRemaining(PolicyDecisionJsonWriterTest::assertSortedEverywhere);
    }
  }

  private static void collectKeys(JsonNode node, Set<String> keys) {
    if (node.isObject()) {
      node.fieldNames().forEachRemaining(keys::add);
    }
    node.elements().forEachRemaining(child -> collectKeys(child, keys));
  }

  private static List<String> fieldNames(JsonNode node) {
    List<String> names = new ArrayList<>();
    for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
      names.add(it.next());
    }
    return names;
  }

  private static int countOccurrences(String s, String sub) {
    int n = 0;
    for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + 1)) {
      n++;
    }
    return n;
  }

  // ------------------------------------------------------------------ inputs

  private static PolicyDecision evaluate(ComparisonResult result) {
    return PolicyEvaluator.evaluate(result, PolicySnapshot.DEFAULT);
  }

  private static PolicyDecision smallDecision() {
    PolicyReason blocking =
        new PolicyReason(
            ReasonCode.NEW_AXE_BLOCKING_IMPACT, ReasonSeverity.BLOCKING, Classification.NEW,
            FindingType.AXE_RULE, "payment-button", "default", "button-name", null, "pay-button",
            fp('a'), Impact.CRITICAL, null, null, null, null, null, null, null, null);
    PolicyReason info =
        new PolicyReason(
            ReasonCode.EXISTING_FINDING, ReasonSeverity.INFO, Classification.EXISTING,
            FindingType.AXE_RULE, "legacy-debt", "default", "label", null, "legacy-input",
            fp('b'), Impact.SERIOUS, ImpactChange.UNCHANGED, null, null, null, null, null, null,
            null);
    return decision(PolicyOutcome.BLOCK, List.of(blocking, info), counts(0, 1, 0, 1));
  }

  private static PolicyDecision decision(
      PolicyOutcome outcome,
      List<PolicyReason> reasons,
      SortedMap<ReasonSeverity, Integer> counts) {
    return new PolicyDecision(
        outcome, "inclusiveci-default", "0.1.0", ComparisonResult.COMPARATOR_VERSION,
        ComparisonResult.FINGERPRINT_VERSION, ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED,
        reasons, counts);
  }

  private static PolicyReason reason(String code, ReasonSeverity severity) {
    return new PolicyReason(
        code, severity, null, null, null, null, null, null, null, null, null, null, null, null,
        null, null, null, null, null);
  }

  private static SortedMap<ReasonSeverity, Integer> counts(
      int inconclusive, int blocking, int warning, int info) {
    SortedMap<ReasonSeverity, Integer> m = new TreeMap<>();
    m.put(ReasonSeverity.INCONCLUSIVE, inconclusive);
    m.put(ReasonSeverity.BLOCKING, blocking);
    m.put(ReasonSeverity.WARNING, warning);
    m.put(ReasonSeverity.INFO, info);
    return m;
  }

  private static String fp(char c) {
    return "fp1:" + String.valueOf(c).repeat(64);
  }

  private static ComparisonResult incompatible() {
    return result(
        ComparisonStatus.INCOMPATIBLE,
        List.of(
            new Problem("SIDE_MISMATCH", "/side", Side.HEAD, "HEAD", "BASE", null),
            new Problem("SIDE_MISMATCH", "/side", Side.BASE, "BASE", "HEAD", null),
            new Problem("RUN_ID_MISMATCH", "/runId", null, "run-1", "run-2", null),
            new Problem("MANIFEST_MISMATCH", "/manifestSha256", Side.HEAD, "x", "y", "z")),
        List.of(),
        List.of());
  }

  /** COMPARABLE_INCOMPLETE with gaps and NEW, EXISTING, RESOLVED and UNVERIFIED findings. */
  private static ComparisonResult incompleteWithFindings() {
    return result(
        ComparisonStatus.COMPARABLE_INCOMPLETE,
        List.of(),
        List.of(
            comparable("payment-button", "default"),
            comparable("legacy-debt", "default"),
            new CoverageEntry(
                "tooltip", "open", false, TargetStatus.TARGET_MISSING, TargetStatus.COMPLETED,
                "TARGET_MISSING", null, List.of()),
            new CoverageEntry(
                "tooltip", "hover", false, TargetStatus.COMPLETED, TargetStatus.NOT_RUN, null,
                null, List.of())),
        List.of(
            axe(Classification.NEW, "payment-button", "button-name", "pay-button", 'a', null,
                Impact.CRITICAL, null),
            axe(Classification.NEW, "payment-button", "button-name", "pay-button", 'b', null,
                Impact.CRITICAL, null),
            axe(Classification.NEW, "payment-button", "color-contrast", "pay-button", 'c', null,
                Impact.MINOR, null),
            axe(Classification.EXISTING, "legacy-debt", "label", "legacy-input", 'd',
                Impact.MODERATE, Impact.SERIOUS, ImpactChange.WORSENED),
            axe(Classification.RESOLVED, "legacy-debt", "image-alt", "logo", 'e',
                Impact.SERIOUS, null, null),
            new ClassifiedFinding(
                Classification.UNVERIFIED, fp('f'), FindingType.AXE_RULE, "tooltip", "open",
                "aria-tooltip-name", null, TargetMapping.DECLARED, "tooltip-trigger", null, null,
                null, 1, 0, Impact.SERIOUS, null, null, List.of("evidence/base.json"),
                List.of())));
  }

  private static ClassifiedFinding axe(
      Classification classification,
      String componentId,
      String ruleId,
      String stableTargetId,
      char fpChar,
      Impact baseImpact,
      Impact headImpact,
      ImpactChange impactChange) {
    return new ClassifiedFinding(
        classification, fp(fpChar), FindingType.AXE_RULE, componentId, "default", ruleId, null,
        TargetMapping.DECLARED, stableTargetId, null, null, null,
        baseImpact == null ? 0 : 1, headImpact == null ? 0 : 1, baseImpact, headImpact,
        impactChange,
        baseImpact == null ? List.of() : List.of("evidence/base.json"),
        headImpact == null ? List.of() : List.of("evidence/head.json"));
  }

  private static CoverageEntry comparable(String componentId, String stateId) {
    return new CoverageEntry(
        componentId, stateId, true, TargetStatus.COMPLETED, TargetStatus.COMPLETED, null, null,
        List.of());
  }

  /** A consistent result: counts and {@code decisionInputsComplete} derived as the engine does. */
  private static ComparisonResult result(
      ComparisonStatus status,
      List<Problem> problems,
      List<CoverageEntry> coverage,
      List<ClassifiedFinding> findings) {
    SortedMap<Classification, Integer> counts = new TreeMap<>();
    for (Classification c : Classification.values()) {
      counts.put(c, 0);
    }
    findings.forEach(f -> counts.merge(f.classification(), 1, Integer::sum));
    boolean complete =
        status == ComparisonStatus.COMPARABLE_COMPLETE
            && counts.get(Classification.AMBIGUOUS)
                    + counts.get(Classification.UNMAPPED)
                    + counts.get(Classification.UNVERIFIED)
                == 0;
    return new ComparisonResult(
        ComparisonResult.COMPARATOR_VERSION, ComparisonResult.FINGERPRINT_VERSION, status,
        EXPECTED, problems, coverage, findings, counts, complete);
  }

  private static ComparisonResult shuffle(ComparisonResult r, Random random) {
    return new ComparisonResult(
        r.comparatorVersion(), r.fingerprintVersion(), r.status(), r.expected(),
        shuffled(r.problems(), random), shuffled(r.coverage(), random),
        shuffled(r.findings(), random), r.counts(), r.decisionInputsComplete());
  }

  private static <T> List<T> shuffled(List<T> list, Random random) {
    List<T> copy = new ArrayList<>(list);
    Collections.shuffle(copy, random);
    return copy;
  }
}
