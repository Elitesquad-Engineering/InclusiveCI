package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T14: the comparator on REAL canonical scanner output (no synthetic fixtures, no edits).
 *
 * <p>The resources under {@code t14/} are byte-identical copies of {@code scan-result.json} and
 * {@code provenance.json} written by {@code npm run scan} (canonical mode, clean trusted tree,
 * scanner revision {@code 2bf8956f}) for three immutable local revisions: R0 (accessible button),
 * R1 (aria-label removed: button-name regression) and R2 (payment button removed: TARGET_MISSING).
 * Run A compares R0 to R1; run B compares R1 to R2. See {@code t14/README.md}. The test pins the
 * SHA-256 of every file so any edit is detected. repository id and pull request number are
 * placeholders (1); there is no GitHub pull request behind this evidence.
 */
public class JsonComparisonRealEvidenceT14Test {

  public static final String R0 = "2bf8956f8e113920293bf7fb6825b55e04c7cf9c";
  public static final String R1 = "91aaf89f5d8f6e02a0133969c6df9730207fa396";
  public static final String R2 = "550e3550303c678a1ea98a0a57e86a572075961b";
  public static final String RUN_A = "f640d5a3-a493-47f5-b35a-8ca96bc4106d";
  public static final String RUN_B = "c3c13639-0bf4-498b-89b6-015f81101347";
  static final String MANIFEST_SHA256 =
      "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";
  /** Recorded independently by the earlier canonical verification at 3b86881 and 1e188c0. */
  static final String CONFIGURATION_HASH =
      "a625d0150f4e5c9e2e7f974d0a7ea4156b9f044ef9d0c578bab837c307e9b3fd";
  /** The scanner revision is the trusted checkout's HEAD when the scans ran (R0). */
  public static final String SCANNER_REVISION = R0;

  public static final String FP_BUTTON_NAME =
      "fp1:220be5f653a45adeb455b834091c2baa9a3b5314b7e15b0614ded5a936c16e42";
  public static final String FP_LEGACY_LABEL =
      "fp1:e5b4a7781dc935f5677d9fd22d613028390e66f916f57921ec9af0a036bdaee4";

  static final Map<String, String> PINNED_SHA256 =
      Map.of(
          "A-base/scan-result.json", "e52831fa60e32b7afa7487aa86beb13305911c84ced7446087e29b47649323d7",
          "A-base/provenance.json", "706444617b493b81f1bb3d0e51bd2c8ccc66df0655f1b49e55775133b3bba974",
          "A-head/scan-result.json", "ec5dc81f5c3ac3191f0da434994a13a471834c399b6393371687e886143474aa",
          "A-head/provenance.json", "ad58739440f125ca06abf8e0d3f398146bb8bf98bea45eb6c597b4311a7eeafc",
          "B-base/scan-result.json", "df5b200d16ac0386d4f8add3450bc15ae63a72ecf0cbced0e0c3e31b247ade4a",
          "B-base/provenance.json", "e4b8341675306fa0fa293fa74047f8c7fac03f1204f0f7ec6dfa8c3dcb73f2ac",
          "B-head/scan-result.json", "1bebd4b012247dfc90dbc475e68df53281bcf9fc02cc124b9babe5ca2df4165e",
          "B-head/provenance.json", "6ed6a76bdc2a761d32020801573445d7e5554778f46d47bee3cf432293a2e863");

  static byte[] resource(String name) {
    try (InputStream in = JsonComparisonRealEvidenceT14Test.class.getResourceAsStream("t14/" + name)) {
      assertNotNull(in, "missing resource t14/" + name);
      return in.readAllBytes();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static SideDocuments side(String dir) {
    return new SideDocuments(resource(dir + "/scan-result.json"), resource(dir + "/provenance.json"));
  }

  public static ExpectedComparison expected(String runId, String baseSha, String headSha, String scannerRevision) {
    return new ExpectedComparison(
        1L, 1, runId, 1, BaseSelection.MERGE_BASE, baseSha, headSha, MANIFEST_SHA256,
        CONFIGURATION_HASH, scannerRevision);
  }

  public static ComparisonResult compare(ExpectedComparison expected, SideDocuments base, SideDocuments head) {
    return new JsonComparisonAdapter()
        .compare(expected, base, head, ContractFiles.manifestBytes(), ContractFiles.schemas());
  }

  public static ComparisonResult runA() {
    return compare(expected(RUN_A, R0, R1, SCANNER_REVISION), side("A-base"), side("A-head"));
  }

  public static ComparisonResult runB() {
    return compare(expected(RUN_B, R1, R2, SCANNER_REVISION), side("B-base"), side("B-head"));
  }

  static ClassifiedFinding only(ComparisonResult r, String fingerprint) {
    List<ClassifiedFinding> m = r.findings().stream().filter(f -> fingerprint.equals(f.fingerprint())).toList();
    assertEquals(1, m.size(), "exactly one finding for " + fingerprint);
    return m.get(0);
  }

  static int count(ComparisonResult r, Classification c) {
    return r.counts().getOrDefault(c, 0);
  }

  @Test
  void evidenceFilesAreByteIdenticalToTheRecordedScannerOutput() {
    assertEquals(8, PINNED_SHA256.size());
    PINNED_SHA256.forEach((name, sha) -> assertEquals(sha, sha256(resource(name)), name));
  }

  @Test
  void runA_buttonNameRegressionIsNewAndLegacyLabelStaysExisting() {
    ComparisonResult r = runA();

    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, r.status());
    assertTrue(r.decisionInputsComplete());
    assertEquals(List.<Problem>of(), r.problems());
    assertEquals(7, r.coverage().size());
    assertTrue(r.coverage().stream().allMatch(CoverageEntry::comparable));
    assertEquals(2, r.findings().size());

    ClassifiedFinding buttonName = only(r, FP_BUTTON_NAME);
    assertEquals(Classification.NEW, buttonName.classification());
    assertEquals("button-name", buttonName.ruleId());
    assertEquals("payment-button", buttonName.componentId());
    assertEquals("payment-button", buttonName.stableTargetId());
    assertEquals(0, buttonName.baseCount());
    assertEquals(1, buttonName.headCount());
    assertEquals(Impact.CRITICAL, buttonName.headImpact());
    assertFalse(buttonName.headEvidenceRefs().isEmpty());

    ClassifiedFinding legacy = only(r, FP_LEGACY_LABEL);
    assertEquals(Classification.EXISTING, legacy.classification());
    assertEquals("legacy-input", legacy.stableTargetId());
    assertEquals(1, legacy.baseCount());
    assertEquals(1, legacy.headCount());
    assertEquals(ImpactChange.UNCHANGED, legacy.impactChange());

    assertEquals(1, count(r, Classification.NEW));
    assertEquals(1, count(r, Classification.EXISTING));
    for (Classification c : Classification.values()) {
      if (c != Classification.NEW && c != Classification.EXISTING) {
        assertEquals(0, count(r, c), c.name());
      }
    }
  }

  @Test
  void runA_outputIsDeterministic() {
    byte[] first = ResultJsonWriter.write(runA());
    byte[] second = ResultJsonWriter.write(runA());
    assertArrayEquals(first, second);
    String json = new String(first, java.nio.charset.StandardCharsets.UTF_8);
    assertTrue(json.contains("\"status\":\"COMPARABLE_COMPLETE\""));
    assertTrue(json.contains("\"decisionInputsComplete\":true"));
    assertEquals(sha256(first), sha256(ResultJsonWriter.write(runA())));
  }

  @Test
  void runB_missingTargetNeverBecomesResolved() {
    ComparisonResult r = runB();

    assertEquals(ComparisonStatus.COMPARABLE_INCOMPLETE, r.status());
    assertFalse(r.decisionInputsComplete());
    assertEquals(List.<Problem>of(), r.problems());

    CoverageEntry gap =
        r.coverage().stream()
            .filter(c -> c.componentId().equals("payment-button") && c.stateId().equals("default"))
            .findFirst()
            .orElseThrow();
    assertFalse(gap.comparable());
    assertEquals(TargetStatus.COMPLETED, gap.baseStatus());
    assertEquals(TargetStatus.TARGET_MISSING, gap.headStatus());
    assertEquals(6, r.coverage().stream().filter(CoverageEntry::comparable).count());

    // BASE reported button-name; HEAD simply has no coverage there. It must not read as fixed.
    ClassifiedFinding buttonName = only(r, FP_BUTTON_NAME);
    assertEquals(Classification.UNVERIFIED, buttonName.classification());
    assertEquals(1, buttonName.baseCount());
    assertEquals(0, buttonName.headCount());
    assertEquals(0, count(r, Classification.RESOLVED));
    assertTrue(r.findings().stream().noneMatch(f -> f.classification() == Classification.RESOLVED));

    // Comparable states are still classified: the legacy debt stays EXISTING.
    assertEquals(Classification.EXISTING, only(r, FP_LEGACY_LABEL).classification());
    assertEquals(1, count(r, Classification.UNVERIFIED));
    assertEquals(1, count(r, Classification.EXISTING));
  }

  @Test
  void runB_outputIsDeterministic() {
    assertArrayEquals(ResultJsonWriter.write(runB()), ResultJsonWriter.write(runB()));
  }

  @Test
  void realEvidenceFromDifferentRunsIsIncompatible() {
    ComparisonResult r =
        compare(expected(RUN_A, R0, R1, SCANNER_REVISION), side("A-base"), side("B-head"));
    assertIncompatibleWith(r, "RUN_ID_MISMATCH", "COMMIT_SHA_MISMATCH");
  }

  @Test
  void swappedSlotsAreIncompatible() {
    ComparisonResult r =
        compare(expected(RUN_A, R0, R1, SCANNER_REVISION), side("A-head"), side("A-base"));
    assertIncompatibleWith(r, "SIDE_MISMATCH");
  }

  @Test
  void trustedScannerRevisionBindsTheEvidence() {
    ComparisonResult r = compare(expected(RUN_A, R0, R1, R1), side("A-base"), side("A-head"));
    assertIncompatibleWith(r, "SCANNER_MISMATCH");
  }

  static void assertIncompatibleWith(ComparisonResult r, String... codes) {
    assertEquals(ComparisonStatus.INCOMPATIBLE, r.status());
    assertFalse(r.decisionInputsComplete());
    assertEquals(List.of(), r.findings());
    assertEquals(List.of(), r.coverage());
    r.counts().values().forEach(v -> assertEquals(0, v));
    List<String> actual = r.problems().stream().map(Problem::code).toList();
    for (String code : codes) {
      assertTrue(actual.contains(code), code + " in " + actual);
    }
  }
}
