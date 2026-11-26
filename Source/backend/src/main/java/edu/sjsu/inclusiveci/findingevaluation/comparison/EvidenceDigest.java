package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/**
 * Provenance {@code evidenceDigests[]} entry. The sha256 format is checked by the evidence validator
 * (Req 4.19), not here, so malformed values can be reported as problems.
 */
public record EvidenceDigest(String path, String sha256) {

  public EvidenceDigest {
    Objects.requireNonNull(path, "path");
    Objects.requireNonNull(sha256, "sha256");
  }
}
