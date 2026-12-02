package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * Provenance {@code withheldDiagnoses[]} entry: only its evidenceRefs. Other fields stay uninterpreted
 * in the adapter's raw provenance tree.
 */
public record WithheldDiagnosis(List<String> evidenceRefs) {

  public WithheldDiagnosis {
    evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
  }
}
