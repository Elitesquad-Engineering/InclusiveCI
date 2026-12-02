package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Engine input: expected run identity, validated BASE and HEAD evidence, and the trusted manifest. */
public record ComparisonRequest(
    ExpectedComparison expected,
    ValidatedSideEvidence base,
    ValidatedSideEvidence head,
    TrustedManifest manifest) {

  public ComparisonRequest {
    Objects.requireNonNull(expected, "expected");
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(head, "head");
    Objects.requireNonNull(manifest, "manifest");
  }
}
