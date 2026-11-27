package edu.sjsu.inclusiveci.findingevaluation.policy;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import java.util.Objects;

/**
 * One explanation entry of a {@link PolicyDecision}. Carries only enum values, manifest-declared
 * IDs, fingerprints and problem {@code code}/{@code field}/{@code side}; never problem values,
 * messages, selectors, help URLs or evidence references (Req 5.4, 7.5).
 *
 * <p>{@code code} and {@code severity} are required ({@link NullPointerException} naming the
 * component). Every other component is nullable and is set only where it applies:
 *
 * <ul>
 *   <li>finding reasons: {@code classification}, {@code findingType}, {@code componentId}, {@code
 *       stateId}, {@code ruleId} or {@code scenarioId}, {@code stableTargetId}, {@code fingerprint},
 *       {@code impact} (head impact for NEW and EXISTING, base impact for RESOLVED, otherwise null)
 *       and {@code impactChange} (EXISTING only);
 *   <li>comparison problem reasons: {@code problemCode}, {@code problemField}, {@code side};
 *   <li>coverage reasons: {@code componentId}, {@code stateId}, {@code baseStatus}, {@code
 *       headStatus}, {@code baseErrorCode}, {@code headErrorCode};
 *   <li>{@code RESULT_UNSUPPORTED_VERSION} and {@code RESULT_INCONSISTENT}: none.
 * </ul>
 */
public record PolicyReason(
    String code,
    ReasonSeverity severity,
    Classification classification,
    FindingType findingType,
    String componentId,
    String stateId,
    String ruleId,
    String scenarioId,
    String stableTargetId,
    String fingerprint,
    Impact impact,
    ImpactChange impactChange,
    String problemCode,
    String problemField,
    Side side,
    TargetStatus baseStatus,
    TargetStatus headStatus,
    String baseErrorCode,
    String headErrorCode) {

  public PolicyReason {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(severity, "severity");
  }
}
