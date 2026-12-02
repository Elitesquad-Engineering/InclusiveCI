package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import java.util.Objects;

/**
 * A scan result tree has a shape the mapper cannot represent: a missing required member, a wrong JSON
 * type, an unknown member, an unknown enum spelling, or an integer out of range. The mapper expects
 * schema conformance to have passed already, so this signals a conformance gap or a programming
 * error. The message names the JSON Pointer and never echoes document content.
 */
public final class ScanResultMappingException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String pointer;

  public ScanResultMappingException(String pointer, String reason) {
    super(Objects.requireNonNull(reason, "reason") + " at " + (pointer.isEmpty() ? "/" : pointer));
    this.pointer = pointer;
  }

  /** JSON Pointer of the offending location ({@code ""} for the document root). */
  public String pointer() {
    return pointer;
  }
}
