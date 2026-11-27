package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import java.util.Arrays;

/**
 * The untrusted uploaded documents of one side: scan result bytes and provenance sidecar bytes.
 * Either array may be {@code null}; the adapter reports an absent document as {@code
 * INPUT_UNPARSABLE} rather than throwing, because absence is a property of the evidence. Arrays are
 * copied on construction and on access.
 *
 * @param result scan result JSON bytes (nullable)
 * @param provenance provenance sidecar JSON bytes (nullable)
 */
public record SideDocuments(byte[] result, byte[] provenance) {

  public SideDocuments {
    result = result == null ? null : result.clone();
    provenance = provenance == null ? null : provenance.clone();
  }

  @Override
  public byte[] result() {
    return result == null ? null : result.clone();
  }

  @Override
  public byte[] provenance() {
    return provenance == null ? null : provenance.clone();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof SideDocuments other
        && Arrays.equals(result, other.result)
        && Arrays.equals(provenance, other.provenance);
  }

  @Override
  public int hashCode() {
    return 31 * Arrays.hashCode(result) + Arrays.hashCode(provenance);
  }

  /** Sizes only; never the document content. */
  @Override
  public String toString() {
    return "SideDocuments[result="
        + (result == null ? "absent" : result.length + " bytes")
        + ", provenance="
        + (provenance == null ? "absent" : provenance.length + " bytes")
        + "]";
  }
}
