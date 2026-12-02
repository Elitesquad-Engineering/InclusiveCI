package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/**
 * Execution record for one check of one target.
 *
 * @param scenarioId nullable; present exactly for {@code KEYBOARD_SCENARIO} checks (schema rule)
 * @param error nullable; present exactly when status is {@code ERROR} or {@code NOT_RUN} (schema rule)
 */
public record Check(CheckType checkType, String scenarioId, CheckStatus status, ExecutionError error) {

  public Check {
    Objects.requireNonNull(checkType, "checkType");
    Objects.requireNonNull(status, "status");
  }
}
