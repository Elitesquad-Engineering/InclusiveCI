package edu.sjsu.inclusiveci.findingevaluation.policy;

/**
 * Stable reason codes of the policy decision table (design, "Proposed decision table"). The string
 * values are stable API: stored decisions and published Checks refer to them.
 */
public final class ReasonCode {

  /** Unsupported {@code comparatorVersion} or {@code fingerprintVersion} (Req 3.1). INCONCLUSIVE. */
  public static final String RESULT_UNSUPPORTED_VERSION = "RESULT_UNSUPPORTED_VERSION";

  /** Internally inconsistent comparison result (Req 3.2). INCONCLUSIVE, sole reason. */
  public static final String RESULT_INCONSISTENT = "RESULT_INCONSISTENT";

  /** One per problem of an {@code INVALID_INPUT} result (Req 5.1). INCONCLUSIVE. */
  public static final String COMPARISON_INVALID_INPUT = "COMPARISON_INVALID_INPUT";

  /** One per problem of an {@code INCOMPATIBLE} result (Req 5.2). INCONCLUSIVE. */
  public static final String COMPARISON_INCOMPATIBLE = "COMPARISON_INCOMPATIBLE";

  /** Non-comparable coverage entry caused by an execution error (Req 5.3). INCONCLUSIVE. */
  public static final String COVERAGE_EXECUTION_ERROR = "COVERAGE_EXECUTION_ERROR";

  /** Non-comparable coverage entry caused by a missing target (Req 5.3). INCONCLUSIVE. */
  public static final String COVERAGE_TARGET_MISSING = "COVERAGE_TARGET_MISSING";

  /** Non-comparable coverage entry caused by a target that was not run (Req 5.3). INCONCLUSIVE. */
  public static final String COVERAGE_NOT_RUN = "COVERAGE_NOT_RUN";

  /** Any other non-comparable coverage entry (Req 5.3). INCONCLUSIVE. */
  public static final String COVERAGE_GAP = "COVERAGE_GAP";

  /** {@code UNVERIFIED} finding (Req 4.7). INCONCLUSIVE. */
  public static final String FINDING_UNVERIFIED = "FINDING_UNVERIFIED";

  /** {@code AMBIGUOUS} finding (Req 4.7). INCONCLUSIVE. */
  public static final String FINDING_AMBIGUOUS = "FINDING_AMBIGUOUS";

  /** {@code UNMAPPED} finding (Req 4.7). INCONCLUSIVE. */
  public static final String FINDING_UNMAPPED = "FINDING_UNMAPPED";

  /** {@code NEW} axe finding whose head impact is in the blocking set (Req 4.1). BLOCKING. */
  public static final String NEW_AXE_BLOCKING_IMPACT = "NEW_AXE_BLOCKING_IMPACT";

  /** {@code NEW} keyboard scenario failure, any impact (Req 4.2). BLOCKING. */
  public static final String NEW_KEYBOARD_FAILURE = "NEW_KEYBOARD_FAILURE";

  /** {@code NEW} axe finding whose head impact is not in the blocking set (Req 4.3). WARNING. */
  public static final String NEW_AXE_NON_BLOCKING_IMPACT = "NEW_AXE_NON_BLOCKING_IMPACT";

  /** {@code EXISTING} finding whose impact worsened (Req 4.5). WARNING. */
  public static final String EXISTING_IMPACT_WORSENED = "EXISTING_IMPACT_WORSENED";

  /** {@code EXISTING} finding (Req 4.4). INFO. */
  public static final String EXISTING_FINDING = "EXISTING_FINDING";

  /** {@code RESOLVED} finding (Req 4.6). INFO. */
  public static final String RESOLVED_FINDING = "RESOLVED_FINDING";

  private ReasonCode() {}
}
