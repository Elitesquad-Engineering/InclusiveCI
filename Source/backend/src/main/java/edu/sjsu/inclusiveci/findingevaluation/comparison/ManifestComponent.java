package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/** One manifest component with its declared stable targets and states. */
public record ManifestComponent(
    String componentId, List<String> stableTargets, List<ManifestState> states) {

  public ManifestComponent {
    Objects.requireNonNull(componentId, "componentId");
    stableTargets = List.copyOf(Objects.requireNonNull(stableTargets, "stableTargets"));
    states = List.copyOf(Objects.requireNonNull(states, "states"));
  }
}
