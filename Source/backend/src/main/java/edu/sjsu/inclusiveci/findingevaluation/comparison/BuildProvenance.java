package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/**
 * Provenance {@code build}.
 *
 * @param kind {@code scanner-build}, {@code app-dist}, or {@code base-url}
 * @param distTreeHashBefore nullable; present for {@code scanner-build}
 * @param distTreeHashAfter nullable; present for {@code scanner-build}
 */
public record BuildProvenance(
    String kind,
    String commitSha,
    String applicationPath,
    String distTreeHashBefore,
    String distTreeHashAfter) {

  public BuildProvenance {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(commitSha, "commitSha");
    Objects.requireNonNull(applicationPath, "applicationPath");
  }
}
