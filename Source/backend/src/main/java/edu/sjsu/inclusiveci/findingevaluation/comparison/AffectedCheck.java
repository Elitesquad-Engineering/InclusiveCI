package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;
import java.util.Set;

/**
 * A check of a coverage-gap state that is {@code ERROR}, {@code NOT_RUN}, or absent ({@code MISSING}).
 *
 * @param scenarioId nullable; present for {@code KEYBOARD_SCENARIO} checks
 * @param status {@code ERROR}, {@code NOT_RUN}, or {@code MISSING}
 * @param errorCode nullable; the check's error code when it has one
 */
public record AffectedCheck(
    Side side, CheckType checkType, String scenarioId, String status, String errorCode) {

  public static final String ERROR = "ERROR";
  public static final String NOT_RUN = "NOT_RUN";
  public static final String MISSING = "MISSING";
  private static final Set<String> STATUSES = Set.of(ERROR, NOT_RUN, MISSING);

  public AffectedCheck {
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(checkType, "checkType");
    Objects.requireNonNull(status, "status");
    if (!STATUSES.contains(status)) {
      throw new IllegalArgumentException("status: must be ERROR, NOT_RUN, or MISSING, was " + status);
    }
  }
}
