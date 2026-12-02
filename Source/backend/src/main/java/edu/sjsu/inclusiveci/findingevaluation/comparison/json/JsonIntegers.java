package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * The single numeric rule for JSON integer fields, shared by {@link IntegerNormalization}, {@link
 * ScanResultJsonMapper}, and {@link ManifestJsonMapper} (architecture decision A, Req 3.4).
 *
 * <p>JSON Schema Draft 2020-12 treats any number with a zero fractional part as an integer, so
 * {@code 1}, {@code 1.0}, {@code 1e0}, and {@code 100000001.0} all satisfy {@code "type":
 * "integer"}. {@link StrictJson} parses fractions and exponents exactly as BigDecimal nodes.
 *
 * <p><b>Numeric limits.</b> Before any conversion that could be expensive, a nonzero BigDecimal is
 * checked against three bounds, each read from the BigDecimal's fields in constant time:
 *
 * <ul>
 *   <li>precision (significant digits) at most {@value #MAX_PRECISION};
 *   <li>|scale| at most {@value #MAX_ABS_SCALE};
 *   <li>integer digit count ({@code precision - scale}) at most {@value #MAX_INTEGER_DIGITS}.
 * </ul>
 *
 * Rationale: the largest contract integer is a {@code long} (19 digits), and the longest literal
 * {@link StrictJson} accepts is {@value StrictJson#MAX_NUMBER_LENGTH} characters. The bounds leave
 * room for any honest spelling of an integer (for example {@code 18446744073709551666.0}, {@code
 * 1e19}, {@code 1280.0}) while making {@code 1e1000000}, whose integer form would have a million
 * digits, fail in constant time. Within the bounds, conversion to {@link BigInteger} costs at most a
 * 40-digit multiplication.
 *
 * <p>A value within the limits and with zero fractional part is integral. Float and double nodes are
 * never integral here (fail closed): {@link StrictJson} never produces them, and a value that went
 * through {@code double} may already have lost precision.
 */
final class JsonIntegers {

  /** Largest accepted precision (significant digits) of a decimal literal. */
  static final int MAX_PRECISION = 40;

  /** Largest accepted |scale| of a decimal literal. */
  static final int MAX_ABS_SCALE = 20;

  /** Largest accepted number of integer digits ({@code precision - scale}) of a decimal literal. */
  static final int MAX_INTEGER_DIGITS = 40;

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final BigInteger INT_MIN = BigInteger.valueOf(Integer.MIN_VALUE);
  private static final BigInteger INT_MAX = BigInteger.valueOf(Integer.MAX_VALUE);
  private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

  private JsonIntegers() {}

  /** Whether a decimal is within the numeric limits; constant time, no conversion. */
  static boolean withinLimits(BigDecimal value) {
    if (value.signum() == 0) {
      return true;
    }
    int precision = value.precision();
    int scale = value.scale();
    return precision <= MAX_PRECISION
        && Math.abs(scale) <= MAX_ABS_SCALE
        && (long) precision - scale <= MAX_INTEGER_DIGITS;
  }

  /**
   * Exact integral value of a decimal within the limits, or {@code null} if it has a nonzero
   * fractional part.
   *
   * @throws IllegalArgumentException if the value is outside the limits (callers check first)
   */
  static BigInteger integralValue(BigDecimal value) {
    if (!withinLimits(value)) {
      throw new IllegalArgumentException("decimal outside the numeric limits");
    }
    if (value.signum() == 0) {
      return BigInteger.ZERO;
    }
    BigDecimal stripped = value.stripTrailingZeros();
    return stripped.scale() > 0 ? null : stripped.toBigIntegerExact();
  }

  /** The exact value as an {@code int}, or {@code null} if not an integral number in int range. */
  static Integer toInt(JsonNode node) {
    BigInteger value = integralValue(node);
    return value != null && inRange(value, INT_MIN, INT_MAX) ? value.intValue() : null;
  }

  /** The exact value as a {@code long}, or {@code null} if not an integral number in long range. */
  static Long toLong(JsonNode node) {
    BigInteger value = integralValue(node);
    return value != null && inRange(value, LONG_MIN, LONG_MAX) ? value.longValue() : null;
  }

  /** Canonical integer node: int node when the value fits in an int, otherwise long node. */
  static JsonNode node(long value) {
    return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE
        ? NODES.numberNode((int) value)
        : NODES.numberNode(value);
  }

  /** Smallest exact integer node for the value: int, then long, then BigInteger. */
  static JsonNode node(BigInteger value) {
    if (inRange(value, LONG_MIN, LONG_MAX)) {
      return node(value.longValue());
    }
    return NODES.numberNode(value);
  }

  /**
   * Exact integral value of an integer node or of a decimal node within the limits and with zero
   * fractional part; {@code null} otherwise.
   */
  private static BigInteger integralValue(JsonNode node) {
    if (node == null || !node.isNumber()) {
      return null;
    }
    if (node.isIntegralNumber()) {
      return node.bigIntegerValue();
    }
    if (!node.isBigDecimal()) {
      return null; // float or double node: never produced by StrictJson; fail closed
    }
    BigDecimal value = node.decimalValue();
    return withinLimits(value) ? integralValue(value) : null;
  }

  private static boolean inRange(BigInteger value, BigInteger min, BigInteger max) {
    return value.compareTo(min) >= 0 && value.compareTo(max) <= 0;
  }
}
