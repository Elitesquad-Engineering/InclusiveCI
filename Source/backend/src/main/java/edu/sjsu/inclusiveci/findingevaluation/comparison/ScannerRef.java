package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Scan result {@code scanner}: trusted scanner name, version, and source revision. */
public record ScannerRef(String name, String version, String revision) {

  public ScannerRef {
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(revision, "revision");
  }
}
