package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Execution error of a target or check: a stable code and a short message. */
public record ExecutionError(String code, String message) {

  public ExecutionError {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(message, "message");
  }
}
