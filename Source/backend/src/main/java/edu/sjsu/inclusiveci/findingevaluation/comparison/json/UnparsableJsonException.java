package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

/**
 * Bytes are not one strict JSON document: not valid UTF-8, a byte order mark, a syntax error, a
 * duplicate object key, trailing tokens, or no content (Req 3.11). The adapter maps this to an
 * {@code INPUT_UNPARSABLE} problem for evidence, or to a {@link TrustedConfigurationException} for
 * trusted inputs.
 */
public final class UnparsableJsonException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public UnparsableJsonException(String message) {
    super(message);
  }

  public UnparsableJsonException(String message, Throwable cause) {
    super(message, cause);
  }
}
