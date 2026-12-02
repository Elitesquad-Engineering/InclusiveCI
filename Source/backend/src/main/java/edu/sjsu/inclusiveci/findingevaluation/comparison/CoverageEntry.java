package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * Coverage of one manifest state. Comparable iff both targets are {@code COMPLETED}.
 *
 * @param baseErrorCode nullable; the BASE target's error code when it has one
 * @param headErrorCode nullable; the HEAD target's error code when it has one
 * @param affectedChecks empty for comparable states
 */
public record CoverageEntry(
    String componentId,
    String stateId,
    boolean comparable,
    TargetStatus baseStatus,
    TargetStatus headStatus,
    String baseErrorCode,
    String headErrorCode,
    List<AffectedCheck> affectedChecks) {

  public CoverageEntry {
    Objects.requireNonNull(componentId, "componentId");
    Objects.requireNonNull(stateId, "stateId");
    Objects.requireNonNull(baseStatus, "baseStatus");
    Objects.requireNonNull(headStatus, "headStatus");
    affectedChecks = List.copyOf(Objects.requireNonNull(affectedChecks, "affectedChecks"));
  }
}
