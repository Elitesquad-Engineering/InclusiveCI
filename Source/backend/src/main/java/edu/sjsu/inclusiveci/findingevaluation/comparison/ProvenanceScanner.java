package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/** Provenance {@code scanner}: self-reported scanner identity and trusted-tree cleanliness. */
public record ProvenanceScanner(
    String name,
    String version,
    String revision,
    boolean trustedTreeClean,
    List<String> trustedTreeProblems) {

  public ProvenanceScanner {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(revision, "revision");
    trustedTreeProblems =
        List.copyOf(Objects.requireNonNull(trustedTreeProblems, "trustedTreeProblems"));
  }
}
