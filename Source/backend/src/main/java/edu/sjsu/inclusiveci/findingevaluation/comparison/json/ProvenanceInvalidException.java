package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import java.util.Objects;

/**
 * A provenance sidecar has another {@code provenanceVersion}, or lacks or mistypes a field the
 * comparator reads (Req 3.6, 3.7). The adapter turns it into a {@code PROVENANCE_INVALID} {@link
 * Problem} and returns {@code INVALID_INPUT}. The message names the JSON Pointer and never echoes
 * document content.
 */
public final class ProvenanceInvalidException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /** Problem code for an invalid provenance sidecar. */
  public static final String PROVENANCE_INVALID = "PROVENANCE_INVALID";

  private final Side side;
  private final String pointer;

  public ProvenanceInvalidException(Side side, String pointer, String reason) {
    super(
        Objects.requireNonNull(reason, "reason")
            + " at "
            + (Objects.requireNonNull(pointer, "pointer").isEmpty() ? "/" : pointer)
            + " ("
            + Objects.requireNonNull(side, "side")
            + " provenance)");
    this.side = side;
    this.pointer = pointer;
  }

  public Side side() {
    return side;
  }

  /** JSON Pointer into the provenance document ({@code ""} for the document root). */
  public String pointer() {
    return pointer;
  }

  /**
   * The {@code PROVENANCE_INVALID} problem for this failure. Its {@code field} is {@link #pointer()}
   * prefixed with {@code /provenance}, the convention the design uses for problem fields that point
   * into a provenance document (for example {@code /provenance/build/distTreeHashAfter}).
   */
  public Problem problem() {
    return new Problem(PROVENANCE_INVALID, "/provenance" + pointer, side, null, null, null);
  }
}
