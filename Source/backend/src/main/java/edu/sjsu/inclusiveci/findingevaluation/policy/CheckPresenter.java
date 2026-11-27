package edu.sjsu.inclusiveci.findingevaluation.policy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure mapping of a {@link PolicyDecision} to the status, conclusion, title and summary a future
 * GitHub Checks adapter will publish (design, "Check presentation"; Req 8). No network call.
 *
 * <p><b>Conclusions.</b> Status is always {@code completed}. {@code PASS} maps to {@code success};
 * {@code BLOCK} and {@code INCONCLUSIVE} map to {@code failure} (decision P6). No other conclusion
 * is ever produced, because required checks may treat {@code neutral} or {@code skipped} as passing.
 *
 * <p><b>Untrusted values.</b> Every string value taken from the decision (IDs, fingerprints, reason
 * codes, problem codes/fields, enum names) passes through {@link #cell(String)} and is rendered only
 * inside a Markdown table cell. {@code cell} first replaces every control character (C0, DEL, C1)
 * and the Unicode line/paragraph separators with a space, then bounds the value to {@value
 * #MAX_VALUE_CHARS} UTF-16 characters measured <em>before</em> escaping (a longer value keeps its
 * first {@code MAX_VALUE_CHARS - 1} characters, never splitting a surrogate pair, followed by
 * {@code …}), then backslash-escapes {@code \ ` * _ [ ] < > # |}. A rendered cell value is therefore
 * at most {@code 2 * MAX_VALUE_CHARS} characters. Only reason fields listed in the reason table are
 * rendered; fingerprints are not shown in the table.
 *
 * <p><b>Limits.</b> The title is at most {@value #MAX_TITLE_CHARS} characters. The summary lists at
 * most {@value #MAX_LISTED_REASONS} reasons, ordered BLOCKING, INCONCLUSIVE, WARNING, INFO (stable:
 * decision order within a severity), and is at most {@value #MAX_SUMMARY_CHARS} characters. The
 * summary cap is enforced by whole table rows: a row is added only if the summary, including the
 * omitted-reasons line and the trailing limitation sentence, still fits; rows that do not fit are
 * counted as omitted. The summary is never cut inside a line or an escape sequence.
 */
public final class CheckPresenter {

  public static final String STATUS_COMPLETED = "completed";
  public static final String CONCLUSION_SUCCESS = "success";
  public static final String CONCLUSION_FAILURE = "failure";

  static final int MAX_TITLE_CHARS = 255;
  static final int MAX_SUMMARY_CHARS = 65535;
  static final int MAX_LISTED_REASONS = 50;
  static final int MAX_VALUE_CHARS = 120;

  static final String PASS_TITLE = "InclusiveCI: no new blocking accessibility findings";
  static final String INCONCLUSIVE_TITLE =
      "InclusiveCI: inconclusive — evidence incomplete or invalid (not a pass)";
  static final String NOT_A_PASS_SENTENCE =
      "This is not a pass: the accessibility evidence was incomplete, invalid, or ambiguous.";
  static final String LIMITATION_SENTENCE =
      "Limitation: a pass covers only the selected, completed test states under the recorded"
          + " configuration and is not a WCAG conformance claim.";

  /** Display rank: confirmed blocking findings first (Req 8.8). */
  private static final List<ReasonSeverity> DISPLAY_ORDER =
      List.of(
          ReasonSeverity.BLOCKING,
          ReasonSeverity.INCONCLUSIVE,
          ReasonSeverity.WARNING,
          ReasonSeverity.INFO);

  private static final String ABSENT = "-";

  private CheckPresenter() {}

  /**
   * Builds the presentation for one decision. Deterministic: equal decisions give equal
   * presentations (Req 8.7).
   *
   * @throws NullPointerException if {@code decision} is null
   */
  public static CheckPresentation present(PolicyDecision decision) {
    Objects.requireNonNull(decision, "decision");
    Map<ReasonSeverity, Integer> counts = new EnumMap<>(ReasonSeverity.class);
    for (ReasonSeverity s : ReasonSeverity.values()) {
      counts.put(s, decision.severityCounts().getOrDefault(s, 0));
    }
    int blocking = counts.get(ReasonSeverity.BLOCKING);
    return new CheckPresentation(
        STATUS_COMPLETED,
        conclusion(decision.outcome()),
        bound(title(decision.outcome(), blocking), MAX_TITLE_CHARS),
        summary(decision, counts, blocking));
  }

  // ------------------------------------------------------------------ conclusion and title

  static String conclusion(PolicyOutcome outcome) {
    return switch (outcome) {
      case PASS -> CONCLUSION_SUCCESS;
      case BLOCK, INCONCLUSIVE -> CONCLUSION_FAILURE;
    };
  }

  private static String title(PolicyOutcome outcome, int blocking) {
    return switch (outcome) {
      case PASS -> PASS_TITLE;
      case BLOCK -> "InclusiveCI: " + blocking + " new blocking accessibility finding(s)";
      case INCONCLUSIVE ->
          blocking > 0
              ? INCONCLUSIVE_TITLE + "; " + blocking + " confirmed blocking finding(s)"
              : INCONCLUSIVE_TITLE;
    };
  }

  // ------------------------------------------------------------------ summary

  private static String summary(
      PolicyDecision decision, Map<ReasonSeverity, Integer> counts, int blocking) {
    StringBuilder head = new StringBuilder();
    head.append("## InclusiveCI accessibility check\n\n");
    head.append(outcomeLine(decision.outcome())).append("\n\n");
    if (decision.outcome() == PolicyOutcome.INCONCLUSIVE) {
      head.append(NOT_A_PASS_SENTENCE).append('\n');
      if (blocking > 0) {
        head.append(blocking).append(" confirmed blocking finding(s) were also found.\n");
      }
      head.append('\n');
    }

    head.append("| Field | Value |\n|---|---|\n");
    head.append("| Outcome | ").append(cell(decision.outcome().name())).append(" |\n");
    head.append("| Policy ID | ").append(cell(decision.policyId())).append(" |\n");
    head.append("| Policy version | ").append(cell(decision.policyVersion())).append(" |\n");
    head.append("| Comparison status | ")
        .append(cell(decision.comparisonStatus().name()))
        .append(" |\n\n");

    int total = 0;
    head.append("| Severity | Reasons |\n|---|---|\n");
    for (ReasonSeverity s : DISPLAY_ORDER) {
      head.append("| ").append(cell(s.name())).append(" | ").append(counts.get(s)).append(" |\n");
      total += counts.get(s);
    }
    head.append("| Total | ").append(total).append(" |\n\n");

    head.append("### Reasons\n\n");

    List<PolicyReason> display = new ArrayList<>(decision.reasons());
    // List.sort is stable: decision order is kept within a severity.
    display.sort(Comparator.comparingInt(r -> DISPLAY_ORDER.indexOf(r.severity())));

    String limitation = "\n" + LIMITATION_SENTENCE;
    if (display.isEmpty()) {
      return head + "No reasons.\n" + limitation;
    }

    String tableHeader =
        "| Severity | Code | Component / state | Rule or scenario | Stable target"
            + " | Problem (code, field, side) |\n|---|---|---|---|---|---|\n";
    StringBuilder body = new StringBuilder(tableHeader);
    int listed = 0;
    for (PolicyReason r : display) {
      if (listed == MAX_LISTED_REASONS) {
        break;
      }
      String row = row(r);
      String omittedIfStopped = omittedLine(display, listed + 1);
      if (head.length() + body.length() + row.length() + omittedIfStopped.length()
              + limitation.length()
          > MAX_SUMMARY_CHARS) {
        break;
      }
      body.append(row);
      listed++;
    }
    if (listed == 0) {
      body.setLength(0);
    }
    return head.toString() + body + omittedLine(display, listed) + limitation;
  }

  private static String outcomeLine(PolicyOutcome outcome) {
    return switch (outcome) {
      case PASS ->
          "**Outcome: PASS.** No new blocking accessibility finding was detected in the selected,"
              + " completed test states.";
      case BLOCK -> "**Outcome: BLOCK.** New blocking accessibility findings were detected.";
      case INCONCLUSIVE -> "**Outcome: INCONCLUSIVE.**";
    };
  }

  /** Empty when nothing is omitted; otherwise the per-severity omitted line (Req 8.8). */
  private static String omittedLine(List<PolicyReason> display, int listed) {
    int omitted = display.size() - listed;
    if (omitted <= 0) {
      return "";
    }
    Map<ReasonSeverity, Integer> bySeverity = new EnumMap<>(ReasonSeverity.class);
    for (ReasonSeverity s : ReasonSeverity.values()) {
      bySeverity.put(s, 0);
    }
    for (PolicyReason r : display.subList(listed, display.size())) {
      bySeverity.merge(r.severity(), 1, Integer::sum);
    }
    StringBuilder sb = new StringBuilder("\n").append(omitted).append(" reasons omitted (");
    for (int i = 0; i < DISPLAY_ORDER.size(); i++) {
      ReasonSeverity s = DISPLAY_ORDER.get(i);
      sb.append(i == 0 ? "" : ", ").append(bySeverity.get(s)).append(' ').append(s.name());
    }
    return sb.append(")\n").toString();
  }

  private static String row(PolicyReason r) {
    String ruleOrScenario = r.ruleId() != null ? r.ruleId() : r.scenarioId();
    return "| "
        + cell(r.severity().name())
        + " | "
        + cell(r.code())
        + " | "
        + cell(r.componentId())
        + " / "
        + cell(r.stateId())
        + " | "
        + cell(ruleOrScenario)
        + " | "
        + cell(r.stableTargetId())
        + " | "
        + cell(r.problemCode())
        + ", "
        + cell(r.problemField())
        + ", "
        + cell(r.side() == null ? null : r.side().name())
        + " |\n";
  }

  // ------------------------------------------------------------------ untrusted values

  /**
   * Renders one untrusted value for a table cell: control characters to spaces, bounded to {@value
   * #MAX_VALUE_CHARS} characters, Markdown-escaped. {@code null} renders as {@code -}.
   */
  static String cell(String value) {
    if (value == null) {
      return ABSENT;
    }
    StringBuilder clean = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      boolean lineBreakLike =
          Character.isISOControl(c) || c == '\u2028' || c == '\u2029' || c == '\u0085';
      clean.append(lineBreakLike ? ' ' : c);
    }
    String bounded = bound(clean.toString(), MAX_VALUE_CHARS);
    StringBuilder out = new StringBuilder(bounded.length() + 8);
    for (int i = 0; i < bounded.length(); i++) {
      char c = bounded.charAt(i);
      if ("\\`*_[]<>#|".indexOf(c) >= 0) {
        out.append('\\');
      }
      out.append(c);
    }
    return out.toString();
  }

  /**
   * Bounds {@code s} to {@code max} UTF-16 characters: a longer value keeps its first {@code max -
   * 1} characters (one fewer if that would split a surrogate pair) followed by {@code …}.
   */
  static String bound(String s, int max) {
    if (s.length() <= max) {
      return s;
    }
    int end = max - 1;
    if (Character.isHighSurrogate(s.charAt(end - 1))) {
      end--;
    }
    return s.substring(0, end) + "…";
  }
}
