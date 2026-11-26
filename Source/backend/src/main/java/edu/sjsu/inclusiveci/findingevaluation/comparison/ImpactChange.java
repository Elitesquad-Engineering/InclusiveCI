package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Impact change of an {@code EXISTING} group (Req 13.1 to 13.3). */
public enum ImpactChange {
  WORSENED,
  IMPROVED,
  UNCHANGED,
  UNKNOWN;

  /**
   * Derives the change from the BASE impact to the HEAD impact. {@code UNKNOWN} if either impact is
   * {@link Impact#UNKNOWN}; otherwise compared by the severity order minor &lt; moderate &lt;
   * serious &lt; critical. The order is explicit and does not depend on {@link Impact} declaration
   * order.
   *
   * @throws NullPointerException if either impact is {@code null}
   */
  public static ImpactChange of(Impact base, Impact head) {
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(head, "head");
    if (base == Impact.UNKNOWN || head == Impact.UNKNOWN) {
      return UNKNOWN;
    }
    int diff = Integer.compare(severity(head), severity(base));
    if (diff > 0) {
      return WORSENED;
    }
    if (diff < 0) {
      return IMPROVED;
    }
    return UNCHANGED;
  }

  private static int severity(Impact impact) {
    return switch (impact) {
      case MINOR -> 0;
      case MODERATE -> 1;
      case SERIOUS -> 2;
      case CRITICAL -> 3;
      case UNKNOWN -> throw new IllegalArgumentException("impact: unknown has no severity");
    };
  }
}
