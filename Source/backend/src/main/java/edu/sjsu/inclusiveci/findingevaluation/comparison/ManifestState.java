package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/** One manifest state: whether axe runs and which keyboard scenarios are declared. */
public record ManifestState(
    String stateId, boolean axe, List<KeyboardScenarioDecl> keyboardScenarios) {

  public ManifestState {
    Objects.requireNonNull(stateId, "stateId");
    keyboardScenarios = List.copyOf(Objects.requireNonNull(keyboardScenarios, "keyboardScenarios"));
  }
}
