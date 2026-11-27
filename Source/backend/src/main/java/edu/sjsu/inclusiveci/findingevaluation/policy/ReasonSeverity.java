package edu.sjsu.inclusiveci.findingevaluation.policy;

/**
 * Severity of one {@link PolicyReason}. Declaration order is the sort rank of reasons (Req 7.2):
 * {@code INCONCLUSIVE} first, then {@code BLOCKING}, {@code WARNING}, {@code INFO}. Do not reorder.
 */
public enum ReasonSeverity {
  INCONCLUSIVE,
  BLOCKING,
  WARNING,
  INFO
}
