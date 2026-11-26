package edu.sjsu.inclusiveci.findingevaluation.comparison;

/**
 * Finding impact. The contract spells values in lowercase, so each constant carries its exact contract
 * spelling in {@link #jsonValue()}; the JSON adapter maps through {@link #jsonValue()} and
 * {@link #fromJsonValue(String)}. No JSON library is used here.
 */
public enum Impact {
  CRITICAL("critical"),
  SERIOUS("serious"),
  MODERATE("moderate"),
  MINOR("minor"),
  UNKNOWN("unknown");

  private final String jsonValue;

  Impact(String jsonValue) {
    this.jsonValue = jsonValue;
  }

  /** The exact contract spelling, for example {@code "critical"}. */
  public String jsonValue() {
    return jsonValue;
  }

  /**
   * Returns the constant whose contract spelling equals {@code value} exactly (case-sensitive).
   *
   * @throws IllegalArgumentException if no constant has that spelling
   */
  public static Impact fromJsonValue(String value) {
    for (Impact impact : values()) {
      if (impact.jsonValue.equals(value)) {
        return impact;
      }
    }
    throw new IllegalArgumentException("impact: unknown value " + value);
  }
}
