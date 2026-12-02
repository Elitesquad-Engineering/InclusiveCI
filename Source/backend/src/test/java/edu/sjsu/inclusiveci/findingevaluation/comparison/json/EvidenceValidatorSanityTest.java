package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceFixtures;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Task 5.1 sanity checks for {@link EvidenceValidator}. The full validator suites (canonical
 * provenance fixtures, contract examples, per-rule tests) are tasks 5.2, 5.3, and 5.5.
 */
class EvidenceValidatorSanityTest {

  private static TrustedManifest manifest() {
    return ExampleDerivations.manifest();
  }

  private static Provenance canonicalFor(ScanResult r) {
    return ProvenanceFixtures.canonicalFor(r);
  }

  @Test
  void validCleanBaseWithCanonicalProvenanceIsValid() {
    ScanResult r = ScanResultJsonMapper.fromTree(ContractFiles.example("valid-clean-base.json"));
    Provenance p = canonicalFor(r);

    ValidationOutcome outcome = EvidenceValidator.validate(r, p, manifest());

    ValidationOutcome.Valid valid = assertInstanceOf(ValidationOutcome.Valid.class, outcome);
    assertSame(r, valid.evidence().result());
    assertSame(p, valid.evidence().provenance());
  }

  @Test
  void failedCheckWithoutFindingIsCheckFindingMismatch() {
    ScanResult r =
        ScanResultJsonMapper.fromTree(
            ContractFiles.example("invalid/invalid-failed-check-without-finding.json"));

    ValidationOutcome outcome = EvidenceValidator.validate(Side.HEAD, r, canonicalFor(r), manifest());

    List<Problem> problems =
        assertInstanceOf(ValidationOutcome.Invalid.class, outcome).problems();
    assertEquals(
        List.of(EvidenceValidator.CHECK_FINDING_MISMATCH),
        problems.stream().map(Problem::code).toList());
    assertEquals(Side.HEAD, problems.get(0).side());
  }
}
