package edu.sjsu.inclusiveci.findingevaluation.policy;

/**
 * Outcome of one policy evaluation (Req 6). {@code PASS} means no new blocking finding was detected
 * in the selected, completed test states; it is not a WCAG conformance claim.
 */
public enum PolicyOutcome {
  PASS,
  BLOCK,
  INCONCLUSIVE
}
