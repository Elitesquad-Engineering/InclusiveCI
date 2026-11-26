package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * One normalized finding. Nullable components follow the schema's conditional rules; the record does
 * not re-check them (schema conformance does).
 *
 * @param ruleId nullable; present exactly for {@code AXE_RULE}
 * @param scenarioId nullable; present exactly for {@code KEYBOARD_SCENARIO}
 * @param stableTargetId nullable; present exactly when targetMapping is {@code DECLARED}
 * @param helpUrl nullable; optional, {@code AXE_RULE} only
 * @param selector nullable; optional for {@code DECLARED}, required for {@code UNMAPPED}
 * @param expected nullable; present exactly for {@code KEYBOARD_SCENARIO}
 * @param observed nullable; present exactly for {@code KEYBOARD_SCENARIO}
 * @param evidenceRefs required, possibly empty; order as in the document
 */
public record Finding(
    FindingType findingType,
    String componentId,
    String stateId,
    String ruleId,
    String scenarioId,
    TargetMapping targetMapping,
    String stableTargetId,
    int occurrence,
    Impact impact,
    String message,
    String helpUrl,
    String selector,
    String expected,
    String observed,
    List<String> evidenceRefs) {

  public Finding {
    Objects.requireNonNull(findingType, "findingType");
    Objects.requireNonNull(componentId, "componentId");
    Objects.requireNonNull(stateId, "stateId");
    Objects.requireNonNull(targetMapping, "targetMapping");
    Objects.requireNonNull(impact, "impact");
    Objects.requireNonNull(message, "message");
    evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
  }
}
