package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/**
 * Computes the versioned fp1 fingerprint of a {@code DECLARED} finding (Req 9).
 *
 * <p>The fingerprint is {@code "fp1:"} followed by the lowercase hex SHA-256 of the UTF-8 bytes of
 * the canonical JSON array
 *
 * <pre>["fp1",findingType,componentId,stateId,ruleId|scenarioId,stableTargetId]</pre>
 *
 * where the fifth element is {@code ruleId} for {@code AXE_RULE} and {@code scenarioId} for {@code
 * KEYBOARD_SCENARIO}, and {@code findingType} is the enum name. The array has no whitespace; each
 * element is a JSON string with RFC 8259 escaping of {@code "}, {@code \}, and the control
 * characters U+0000 to U+001F.
 *
 * <p>Only identity is hashed. Occurrence, selector, message, helpUrl, impact, expected, observed,
 * evidenceRefs, and every other presentation attribute are excluded (Req 9.2). {@code UNMAPPED}
 * findings have no fingerprint and are rejected (Req 9.3).
 */
public final class Fingerprinter {

  /** Fingerprint version, also the first array element and the output prefix. */
  public static final String VERSION = "fp1";

  private static final String PREFIX = VERSION + ":";
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private Fingerprinter() {}

  /**
   * Returns the fp1 fingerprint of {@code finding}.
   *
   * @throws NullPointerException if {@code finding} is {@code null}
   * @throws IllegalArgumentException if the finding is {@code UNMAPPED}, has no {@code
   *     stableTargetId}, or lacks the id its type requires ({@code ruleId} for {@code AXE_RULE},
   *     {@code scenarioId} for {@code KEYBOARD_SCENARIO})
   */
  public static String fp1(Finding finding) {
    Objects.requireNonNull(finding, "finding");
    String canonical = canonicalArray(finding);
    return PREFIX + sha256Hex(utf8(canonical));
  }

  /**
   * Encodes {@code s} as UTF-8. Hand-written so the core package needs no {@code java.nio} import.
   *
   * @throws IllegalArgumentException if {@code s} contains an unpaired surrogate, which has no UTF-8
   *     encoding
   */
  static byte[] utf8(String s) {
    byte[] buf = new byte[s.length() * 3];
    int n = 0;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c < 0x80) {
        buf[n++] = (byte) c;
      } else if (c < 0x800) {
        buf[n++] = (byte) (0xC0 | (c >> 6));
        buf[n++] = (byte) (0x80 | (c & 0x3F));
      } else if (Character.isSurrogate(c)) {
        if (!Character.isHighSurrogate(c)
            || i + 1 >= s.length()
            || !Character.isLowSurrogate(s.charAt(i + 1))) {
          throw new IllegalArgumentException("fp1 input contains an unpaired surrogate at index " + i);
        }
        int cp = Character.toCodePoint(c, s.charAt(++i));
        buf[n++] = (byte) (0xF0 | (cp >> 18));
        buf[n++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
        buf[n++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
        buf[n++] = (byte) (0x80 | (cp & 0x3F));
      } else {
        buf[n++] = (byte) (0xE0 | (c >> 12));
        buf[n++] = (byte) (0x80 | ((c >> 6) & 0x3F));
        buf[n++] = (byte) (0x80 | (c & 0x3F));
      }
    }
    byte[] out = new byte[n];
    System.arraycopy(buf, 0, out, 0, n);
    return out;
  }

  /** The canonical JSON array string that {@link #fp1} hashes. Package-private for tests. */
  static String canonicalArray(Finding finding) {
    if (finding.targetMapping() != TargetMapping.DECLARED) {
      throw new IllegalArgumentException(
          "targetMapping: fp1 is defined only for DECLARED findings, was "
              + finding.targetMapping());
    }
    String typeId =
        switch (finding.findingType()) {
          case AXE_RULE -> requirePresent("ruleId", finding.ruleId(), finding.findingType());
          case KEYBOARD_SCENARIO ->
              requirePresent("scenarioId", finding.scenarioId(), finding.findingType());
        };
    String stableTargetId =
        requirePresent("stableTargetId", finding.stableTargetId(), finding.findingType());

    StringBuilder out = new StringBuilder(128);
    out.append('[');
    appendString(out, VERSION);
    out.append(',');
    appendString(out, finding.findingType().name());
    out.append(',');
    appendString(out, finding.componentId());
    out.append(',');
    appendString(out, finding.stateId());
    out.append(',');
    appendString(out, typeId);
    out.append(',');
    appendString(out, stableTargetId);
    out.append(']');
    return out.toString();
  }

  private static String requirePresent(String field, String value, FindingType type) {
    if (value == null) {
      throw new IllegalArgumentException(field + ": required for fp1 of a DECLARED " + type + " finding");
    }
    return value;
  }

  /** Appends {@code value} as a JSON string with RFC 8259 escaping. */
  private static void appendString(StringBuilder out, String value) {
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append("\\u00").append(HEX[c >> 4]).append(HEX[c & 0xF]);
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }

  private static String sha256Hex(byte[] bytes) {
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform is required to support SHA-256.
      throw new IllegalStateException("SHA-256 not available", e);
    }
    byte[] hash = digest.digest(bytes);
    char[] hex = new char[hash.length * 2];
    for (int i = 0; i < hash.length; i++) {
      hex[2 * i] = HEX[(hash[i] >> 4) & 0xF];
      hex[2 * i + 1] = HEX[hash[i] & 0xF];
    }
    return new String(hex);
  }
}
