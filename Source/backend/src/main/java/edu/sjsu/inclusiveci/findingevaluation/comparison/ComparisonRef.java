package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Scan result {@code comparison}: base selection strategy and the BASE and HEAD commit SHAs. */
public record ComparisonRef(BaseSelection baseSelection, String baseSha, String headSha) {

  public ComparisonRef {
    Objects.requireNonNull(baseSelection, "baseSelection");
    Objects.requireNonNull(baseSha, "baseSha");
    Objects.requireNonNull(headSha, "headSha");
  }
}
