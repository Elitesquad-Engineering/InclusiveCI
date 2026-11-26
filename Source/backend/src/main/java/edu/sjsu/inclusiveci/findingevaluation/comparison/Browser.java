package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Scan result {@code toolchain.browser}: the browser actually launched. */
public record Browser(String name, String version) {

  public Browser {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(version, "version");
  }
}
