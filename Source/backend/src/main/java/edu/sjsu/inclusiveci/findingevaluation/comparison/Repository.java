package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Scan result {@code repository}: immutable GitHub ID (stable key) and informational fullName. */
public record Repository(long id, String fullName) {

  public Repository {
    Objects.requireNonNull(fullName, "fullName");
  }
}
