package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Scan result {@code manifest}: the manifest a side reports having used. */
public record ManifestRef(String manifestId, String manifestVersion, String sha256) {

  public ManifestRef {
    Objects.requireNonNull(manifestId, "manifestId");
    Objects.requireNonNull(manifestVersion, "manifestVersion");
    Objects.requireNonNull(sha256, "sha256");
  }
}
