package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * The parsed trusted target manifest plus the sha256 of its exact file bytes. Only the fields the
 * comparator uses are modelled.
 */
public record TrustedManifest(
    String manifestId,
    String manifestVersion,
    String sha256,
    ManifestEnvironment environment,
    List<ManifestComponent> components) {

  public TrustedManifest {
    Objects.requireNonNull(manifestId, "manifestId");
    Objects.requireNonNull(manifestVersion, "manifestVersion");
    Objects.requireNonNull(sha256, "sha256");
    Objects.requireNonNull(environment, "environment");
    components = List.copyOf(Objects.requireNonNull(components, "components"));
  }
}
