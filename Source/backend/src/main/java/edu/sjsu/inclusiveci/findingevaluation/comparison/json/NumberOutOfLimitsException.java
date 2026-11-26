package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import java.util.List;
import java.util.Objects;

/**
 * A number at an integer-typed location is outside the {@link JsonIntegers} numeric limits ({@link
 * IntegerNormalization}). The message names only the pointers, never the number itself.
 */
public final class NumberOutOfLimitsException extends RuntimeException {

  private final List<String> pointers;

  NumberOutOfLimitsException(List<String> pointers) {
    super("number outside the numeric limits at " + String.join(", ", pointers));
    this.pointers = List.copyOf(pointers);
    if (this.pointers.isEmpty()) {
      throw new IllegalArgumentException("pointers must not be empty");
    }
  }

  /** Sorted JSON Pointers of every out-of-limits value. */
  public List<String> pointers() {
    return pointers;
  }

  /** One {@code INPUT_NUMBER_OUT_OF_LIMITS} Problem per pointer for an uploaded side. */
  public List<Problem> problems(Side side) {
    Objects.requireNonNull(side, "side");
    return pointers.stream()
        .map(
            p ->
                new Problem(
                    IntegerNormalization.INPUT_NUMBER_OUT_OF_LIMITS, p, side, null, null, null))
        .toList();
  }
}
