package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/**
 * Scan result {@code environment}. The contract nests width and height under {@code viewport}
 * ({@code /environment/viewport/width}); the domain record flattens them as in the design, and the
 * JSON adapter maps the nesting.
 */
public record Environment(int viewportWidth, int viewportHeight, String locale) {

  public Environment {
    Objects.requireNonNull(locale, "locale");
  }
}
