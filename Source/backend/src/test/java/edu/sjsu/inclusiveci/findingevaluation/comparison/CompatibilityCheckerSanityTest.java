package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Task 7.1 sanity checks for {@link CompatibilityChecker}. The full mutation catalogue (T6) is task
 * 7.2.
 */
class CompatibilityCheckerSanityTest {

  private static ValidatedSideEvidence validated(Side slot, ScanResult r, Provenance p) {
    ValidationOutcome outcome =
        EvidenceValidator.validate(slot, r, p, ExampleDerivations.manifest());
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome).evidence();
  }

  @Test
  void t1PairWithCanonicalProvenanceIsCompatible() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    List<Problem> problems =
        CompatibilityChecker.check(
            pair.expected(),
            validated(Side.BASE, pair.base(), ProvenanceFixtures.canonicalFor(pair.base())),
            validated(Side.HEAD, pair.head(), ProvenanceFixtures.canonicalFor(pair.head())),
            ExampleDerivations.manifest());
    assertEquals(List.of(), problems);
  }

  @Test
  void diagnosticModeOnHeadIsNotCanonical() {
    ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
    Provenance headProvenance =
        ProvenanceFixtures.withMode(ProvenanceFixtures.canonicalFor(pair.head()), "diagnostic");
    List<Problem> problems =
        CompatibilityChecker.check(
            pair.expected(),
            validated(Side.BASE, pair.base(), ProvenanceFixtures.canonicalFor(pair.base())),
            validated(Side.HEAD, pair.head(), headProvenance),
            ExampleDerivations.manifest());
    assertEquals(
        List.of(
            new Problem(
                CompatibilityChecker.PROVENANCE_NOT_CANONICAL,
                "/provenance/mode",
                Side.HEAD,
                null,
                "diagnostic",
                "canonical")),
        problems);
  }
}
