package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/**
 * One validation or compatibility failure. Values are short strings (IDs, hashes, enum names), never
 * messages, selectors, or payloads.
 *
 * @param code rule code, for example {@code COVERAGE_MISSING_TARGET}
 * @param field JSON Pointer of the failing location ({@code ""} for the document root)
 * @param side nullable; the side the problem belongs to, absent for cross-side problems
 * @param baseValue nullable
 * @param headValue nullable
 * @param expectedValue nullable
 */
public record Problem(
    String code,
    String field,
    Side side,
    String baseValue,
    String headValue,
    String expectedValue) {

  public Problem {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(field, "field");
  }
}
