package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/**
 * One side's scan result and provenance after they passed the evidence validator. The constructor is
 * package-private so that only the validator in this package (EvidenceValidator, task 5.1) can create
 * instances; the engine therefore cannot receive unvalidated evidence (Req 1.3).
 */
public final class ValidatedSideEvidence {

  private final ScanResult result;
  private final Provenance provenance;

  ValidatedSideEvidence(ScanResult result, Provenance provenance) {
    this.result = Objects.requireNonNull(result, "result");
    this.provenance = Objects.requireNonNull(provenance, "provenance");
  }

  public ScanResult result() {
    return result;
  }

  public Provenance provenance() {
    return provenance;
  }
}
