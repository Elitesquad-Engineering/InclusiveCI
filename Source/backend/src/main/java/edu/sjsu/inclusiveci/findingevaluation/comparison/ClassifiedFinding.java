package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * One classified fingerprint group ({@code DECLARED}) or one individual {@code UNMAPPED} finding.
 *
 * @param fingerprint nullable; {@code fp1:...} for {@code DECLARED} groups only
 * @param ruleId nullable; {@code AXE_RULE} only
 * @param scenarioId nullable; {@code KEYBOARD_SCENARIO} only
 * @param stableTargetId nullable; {@code DECLARED} only
 * @param side nullable; per-finding entries for {@code UNMAPPED} findings only
 * @param occurrence nullable; per-finding entries for {@code UNMAPPED} findings only
 * @param selector nullable; per-finding entries for {@code UNMAPPED} findings only
 * @param baseImpact nullable; {@code EXISTING} and {@code RESOLVED} only
 * @param headImpact nullable; {@code EXISTING} and {@code NEW} only
 * @param impactChange nullable; {@code EXISTING} only
 */
public record ClassifiedFinding(
    Classification classification,
    String fingerprint,
    FindingType findingType,
    String componentId,
    String stateId,
    String ruleId,
    String scenarioId,
    TargetMapping targetMapping,
    String stableTargetId,
    Side side,
    Integer occurrence,
    String selector,
    int baseCount,
    int headCount,
    Impact baseImpact,
    Impact headImpact,
    ImpactChange impactChange,
    List<String> baseEvidenceRefs,
    List<String> headEvidenceRefs) {

  public ClassifiedFinding {
    Objects.requireNonNull(classification, "classification");
    Objects.requireNonNull(findingType, "findingType");
    Objects.requireNonNull(componentId, "componentId");
    Objects.requireNonNull(stateId, "stateId");
    Objects.requireNonNull(targetMapping, "targetMapping");
    baseEvidenceRefs = List.copyOf(Objects.requireNonNull(baseEvidenceRefs, "baseEvidenceRefs"));
    headEvidenceRefs = List.copyOf(Objects.requireNonNull(headEvidenceRefs, "headEvidenceRefs"));
  }
}
