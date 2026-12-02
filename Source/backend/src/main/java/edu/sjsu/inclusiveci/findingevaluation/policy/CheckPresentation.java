package edu.sjsu.inclusiveci.findingevaluation.policy;

import java.util.Objects;

/**
 * Text and conclusion a future GitHub Checks adapter will publish for one decision (Req 8). Pure
 * data; no network call. All components are required ({@link NullPointerException} naming the
 * component).
 *
 * @param status Check status, always {@code completed}
 * @param conclusion {@code success} or {@code failure}
 * @param title Check output title
 * @param summary Check output summary (Markdown)
 */
public record CheckPresentation(String status, String conclusion, String title, String summary) {

  public CheckPresentation {
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(conclusion, "conclusion");
    Objects.requireNonNull(title, "title");
    Objects.requireNonNull(summary, "summary");
  }
}
