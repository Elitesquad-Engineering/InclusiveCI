package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * Execution record for one manifest component state.
 *
 * @param error nullable; present exactly when status is not {@code COMPLETED} (schema rule)
 * @param startedAt nullable; absent exactly when status is {@code NOT_RUN} (schema rule)
 * @param completedAt nullable; absent exactly when status is {@code NOT_RUN} (schema rule)
 */
public record TargetExecution(
    String componentId,
    String stateId,
    TargetStatus status,
    ExecutionError error,
    String startedAt,
    String completedAt,
    List<Check> checks) {

  public TargetExecution {
    Objects.requireNonNull(componentId, "componentId");
    Objects.requireNonNull(stateId, "stateId");
    Objects.requireNonNull(status, "status");
    checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
  }
}
