package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** A keyboard scenario declared for a manifest state and the stable target it drives. */
public record KeyboardScenarioDecl(String scenarioId, String stableTargetId) {

  public KeyboardScenarioDecl {
    Objects.requireNonNull(scenarioId, "scenarioId");
    Objects.requireNonNull(stableTargetId, "stableTargetId");
  }
}
