package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Trusted manifest environment: browser name, viewport, and locale. */
public record ManifestEnvironment(
    String browserName, int viewportWidth, int viewportHeight, String locale) {

  public ManifestEnvironment {
    Objects.requireNonNull(browserName, "browserName");
    Objects.requireNonNull(locale, "locale");
  }
}
