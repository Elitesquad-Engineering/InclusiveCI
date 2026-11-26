package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Normalizes integral decimals at the contract's integer-typed locations before schema conformance
 * (architecture decision A, Req 3.4, 3.11).
 *
 * <p>Why: {@link StrictJson} parses {@code 1.0} or {@code 1e19} exactly as a BigDecimal node, and
 * networknt json-schema-validator 2.0.8 checks {@code minimum} and {@code maximum} on BigDecimal
 * nodes beyond {@code long} range using only the low 64 bits, so {@code attempt}
 * {@code 18446744073709551666.0} would pass {@code maximum: 100}. Integer nodes (int, long,
 * BigInteger) are checked exactly. Replacing each integral decimal at an integer location with the
 * smallest exact integer node makes every {@code minimum} and {@code maximum} on an integer field
 * operate on an exact integer.
 *
 * <p>Rules, applied only at the locations in {@link #SCAN_RESULT_INTEGER_LOCATIONS} and {@link
 * #MANIFEST_INTEGER_LOCATIONS} (every {@code "type": "integer"} location of the two contract
 * schemas; a test derives them from the schemas so a schema change is caught):
 *
 * <ul>
 *   <li>A BigDecimal node outside the {@link JsonIntegers} numeric limits is rejected: {@link
 *       NumberOutOfLimitsException} lists the concrete pointer of every such value. The check reads
 *       only precision and scale, so {@code 1e1000000} fails in constant time.
 *   <li>A BigDecimal node within the limits with zero fractional part becomes an int, long, or
 *       BigInteger node (smallest that fits) with the exact value.
 *   <li>A BigDecimal node with a nonzero fractional part stays as it is; schema conformance rejects
 *       it with keyword {@code type}.
 *   <li>Every other node, and every other location, is left untouched. Provenance documents are
 *       never normalized.
 * </ul>
 *
 * The input tree is not modified; the result is a normalized deep copy. The manifest sha256 is
 * computed from the original bytes, so normalization never affects it.
 */
public final class IntegerNormalization {

  /** Problem code for an upload with a number at an integer location outside the limits. */
  public static final String INPUT_NUMBER_OUT_OF_LIMITS = "INPUT_NUMBER_OUT_OF_LIMITS";

  /**
   * Integer-typed locations of {@code scan-result.schema.json} 2.0.0 as JSON Pointers; {@code *}
   * matches every array element.
   */
  public static final List<String> SCAN_RESULT_INTEGER_LOCATIONS =
      List.of(
          "/attempt",
          "/repository/id",
          "/pullRequestNumber",
          "/environment/viewport/width",
          "/environment/viewport/height",
          "/findings/*/occurrence");

  /** Integer-typed locations of {@code target-manifest.schema.json} 1.0.0. */
  public static final List<String> MANIFEST_INTEGER_LOCATIONS =
      List.of("/environment/viewport/width", "/environment/viewport/height");

  private IntegerNormalization() {}

  /**
   * Normalized copy of a parsed scan result tree.
   *
   * @throws NumberOutOfLimitsException naming every integer location whose decimal is out of limits
   */
  public static JsonNode scanResult(JsonNode tree) {
    return normalize(tree, SCAN_RESULT_INTEGER_LOCATIONS);
  }

  /**
   * Normalized copy of a parsed trusted manifest tree.
   *
   * @throws NumberOutOfLimitsException naming every integer location whose decimal is out of limits
   */
  public static JsonNode manifest(JsonNode tree) {
    return normalize(tree, MANIFEST_INTEGER_LOCATIONS);
  }

  private static JsonNode normalize(JsonNode tree, List<String> locations) {
    Objects.requireNonNull(tree, "tree");
    JsonNode copy = tree.deepCopy();
    List<String> outOfLimits = new ArrayList<>();
    for (String location : locations) {
      String[] tokens = location.substring(1).split("/");
      visit(copy, tokens, 0, "", outOfLimits);
    }
    if (!outOfLimits.isEmpty()) {
      throw new NumberOutOfLimitsException(outOfLimits.stream().sorted().toList());
    }
    return copy;
  }

  /** Walks {@code tokens[i..]} below {@code parent}; absent or mistyped containers are skipped. */
  private static void visit(
      JsonNode parent, String[] tokens, int i, String pointer, List<String> outOfLimits) {
    String token = tokens[i];
    boolean last = i == tokens.length - 1;
    if (token.equals("*")) {
      if (parent instanceof ArrayNode array) {
        for (int k = 0; k < array.size(); k++) {
          String at = pointer + "/" + k;
          if (last) {
            JsonNode replacement = replacement(array.get(k), at, outOfLimits);
            if (replacement != null) {
              array.set(k, replacement);
            }
          } else {
            visit(array.get(k), tokens, i + 1, at, outOfLimits);
          }
        }
      }
      return;
    }
    if (!(parent instanceof ObjectNode object) || !object.has(token)) {
      return; // absent or wrong shape: schema conformance reports it
    }
    String at = pointer + "/" + token;
    if (last) {
      JsonNode replacement = replacement(object.get(token), at, outOfLimits);
      if (replacement != null) {
        object.set(token, replacement);
      }
    } else {
      visit(object.get(token), tokens, i + 1, at, outOfLimits);
    }
  }

  /** Exact integer node for an integral decimal; {@code null} to leave the node unchanged. */
  private static JsonNode replacement(JsonNode node, String pointer, List<String> outOfLimits) {
    if (node == null || !node.isBigDecimal()) {
      return null;
    }
    BigDecimal value = node.decimalValue();
    if (!JsonIntegers.withinLimits(value)) {
      outOfLimits.add(pointer);
      return null;
    }
    BigInteger integral = JsonIntegers.integralValue(value);
    return integral == null ? null : JsonIntegers.node(integral);
  }
}
