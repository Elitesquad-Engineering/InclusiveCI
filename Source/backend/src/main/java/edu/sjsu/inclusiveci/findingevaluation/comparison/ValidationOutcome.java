package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of {@link EvidenceValidator#validate}: either the validated evidence of one side, or
 * every detected input-invariant problem (Req 4.23).
 */
public sealed interface ValidationOutcome {

  /** The side satisfied every input invariant of Req 4. */
  record Valid(ValidatedSideEvidence evidence) implements ValidationOutcome {
    public Valid {
      Objects.requireNonNull(evidence, "evidence");
    }
  }

  /** The side violated at least one input invariant; {@code problems} is never empty. */
  record Invalid(List<Problem> problems) implements ValidationOutcome {
    public Invalid {
      problems = List.copyOf(Objects.requireNonNull(problems, "problems"));
      if (problems.isEmpty()) {
        throw new IllegalArgumentException("problems must not be empty");
      }
    }
  }
}
