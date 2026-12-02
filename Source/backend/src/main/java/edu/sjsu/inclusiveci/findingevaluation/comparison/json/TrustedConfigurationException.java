package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import java.util.Objects;

/**
 * A trusted configuration input (contract schema or trusted target manifest) is invalid. This is a
 * configuration error, not evidence, so no comparison result is produced (Req 3.10).
 */
public final class TrustedConfigurationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Rule code for contract schema bytes that are unparsable, not Draft 2020-12, or uncompilable. */
  public static final String CONTRACT_SCHEMA_INVALID = "CONTRACT_SCHEMA_INVALID";

  private final String code;
  private final String pointer;

  /**
   * @param code failing rule code, for example {@code DUPLICATE_ID}
   * @param pointer JSON Pointer of the failing location ({@code ""} for the document root)
   * @param message short human-readable detail
   */
  public TrustedConfigurationException(String code, String pointer, String message) {
    this(code, pointer, message, null);
  }

  public TrustedConfigurationException(
      String code, String pointer, String message, Throwable cause) {
    super(
        Objects.requireNonNull(code, "code")
            + " at '"
            + Objects.requireNonNull(pointer, "pointer")
            + "': "
            + message,
        cause);
    this.code = code;
    this.pointer = pointer;
  }

  public String code() {
    return code;
  }

  public String pointer() {
    return pointer;
  }
}
