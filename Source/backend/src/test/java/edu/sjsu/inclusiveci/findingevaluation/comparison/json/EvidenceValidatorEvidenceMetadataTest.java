package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceDigest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import edu.sjsu.inclusiveci.findingevaluation.comparison.WithheldDiagnosis;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Task 5.5, T18 (Req 4.18 to 4.22): Evidence_Metadata consistency gives {@code
 * PROVENANCE_EVIDENCE_INVALID} with side and provenance pointer. Only metadata is checked; no
 * evidence bytes exist here and no digest is recomputed.
 *
 * <p>The scan result is {@code valid-button-regression} (HEAD); its only evidenceRef is {@link #A}
 * on finding 1 ({@code button-name}). Provenance starts from {@link
 * ProvenanceFixtures#canonicalFor} and lists an extra file {@link #B} so ordering can be broken.
 */
class EvidenceValidatorEvidenceMetadataTest {

  private static final TrustedManifest MANIFEST = ExampleDerivations.manifest();
  private static final String A = "artifacts/head/payment-button/default/axe.json";
  private static final String B = "artifacts/head/run.log";

  private static ScanResult result() {
    ScanResult r = ExampleDerivations.example(ExampleDerivations.BUTTON_REGRESSION);
    assertEquals(List.of(A), r.findings().get(1).evidenceRefs());
    return r;
  }

  private static Provenance provenance(List<String> files, List<EvidenceDigest> digests) {
    Provenance p = ProvenanceFixtures.canonicalFor(result());
    return ProvenanceFixtures.withEvidenceDigests(
        ProvenanceFixtures.withEvidenceFiles(p, files), digests);
  }

  private static Provenance consistent() {
    Provenance p = provenance(List.of(A, B), ProvenanceFixtures.digestsFor(List.of(A, B)));
    return ProvenanceFixtures.withWithheldDiagnoses(p, List.of(new WithheldDiagnosis(List.of(B))));
  }

  private static void assertEvidenceProblem(Provenance p, String field) {
    List<Problem> problems =
        assertInstanceOf(
                ValidationOutcome.Invalid.class,
                EvidenceValidator.validate(result(), p, MANIFEST))
            .problems();
    assertEquals(
        List.of(
            new Problem(
                EvidenceValidator.PROVENANCE_EVIDENCE_INVALID, field, Side.HEAD, null, null, null)),
        problems);
  }

  @Test
  void consistentMetadataWithExtraFileAndWithheldRefIsValid() {
    assertInstanceOf(
        ValidationOutcome.Valid.class, EvidenceValidator.validate(result(), consistent(), MANIFEST));
  }

  @Test
  void duplicateEvidenceFilesPath() {
    assertEvidenceProblem(
        provenance(List.of(A, A, B), ProvenanceFixtures.digestsFor(List.of(A, B))),
        "/provenance/evidenceFiles/1");
  }

  @Test
  void duplicateEvidenceDigestsPath() {
    assertEvidenceProblem(
        provenance(List.of(A, B), ProvenanceFixtures.digestsFor(List.of(A, A, B))),
        "/provenance/evidenceDigests/1/path");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"uppercase", "63 chars", "non-hex", "ABC"})
  void malformedDigest(String kind) {
    String good = ProvenanceFixtures.syntheticSha256(A);
    String bad =
        switch (kind) {
          case "uppercase" -> good.toUpperCase(Locale.ROOT);
          case "63 chars" -> good.substring(1);
          case "non-hex" -> "g" + good.substring(1);
          default -> "ABC";
        };
    assertEvidenceProblem(
        provenance(
            List.of(A, B),
            List.of(new EvidenceDigest(A, bad), new EvidenceDigest(B, ProvenanceFixtures.syntheticSha256(B)))),
        "/provenance/evidenceDigests/0/sha256");
  }

  @Test
  void unsortedEvidenceDigests() {
    assertEvidenceProblem(
        provenance(List.of(A, B), ProvenanceFixtures.digestsFor(List.of(B, A))),
        "/provenance/evidenceDigests/1/path");
  }

  @Test
  void digestForUnlistedFile() {
    assertEvidenceProblem(
        provenance(List.of(A), ProvenanceFixtures.digestsFor(List.of(A, B))),
        "/provenance/evidenceDigests");
  }

  @Test
  void listedFileWithoutDigest() {
    assertEvidenceProblem(
        provenance(List.of(A, B), ProvenanceFixtures.digestsFor(List.of(A))),
        "/provenance/evidenceDigests");
  }

  @Test
  void findingEvidenceRefNotInEvidenceFiles() {
    assertEvidenceProblem(
        provenance(List.of(B), ProvenanceFixtures.digestsFor(List.of(B))),
        "/findings/1/evidenceRefs/0");
  }

  @Test
  void withheldDiagnosisEvidenceRefNotInEvidenceFiles() {
    assertEvidenceProblem(
        ProvenanceFixtures.withWithheldDiagnoses(
            consistent(),
            List.of(
                new WithheldDiagnosis(List.of(B)),
                new WithheldDiagnosis(List.of(A, "artifacts/head/unlisted.json")))),
        "/provenance/withheldDiagnoses/1/evidenceRefs/1");
  }
}
