package edu.sjsu.inclusiveci.findingevaluation.policy;

import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.EXPECTED;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.axe;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.comparable;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.complete;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.evaluate;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.fp;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.gap;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.newAxe;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.newKeyboard;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.result;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.severityCounts;
import static edu.sjsu.inclusiveci.findingevaluation.policy.PolicyTestResults.unmapped;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ImpactChange;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test;
import edu.sjsu.inclusiveci.findingevaluation.comparison.json.SideDocuments;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Tests for {@link CheckPresenter}: PT12 (presentation), PT14 (presentation), PT15, PT16, PT17. */
class CheckPresenterTest {

  private static final String MARKER = "MARKER-7c41a9";
  private static final Set<String> FORBIDDEN_CONCLUSIONS =
      Set.of("neutral", "skipped", "cancelled", "timed_out", "action_required");
  private static final String REASON_TABLE_HEADER =
      "| Severity | Code | Component / state | Rule or scenario | Stable target"
          + " | Problem (code, field, side) |";

  // ------------------------------------------------------------------ PT15

  @Test
  void pt15_passPresentation() {
    CheckPresentation p = CheckPresenter.present(evaluate(complete()));
    assertEquals("completed", p.status());
    assertEquals("success", p.conclusion());
    assertEquals("InclusiveCI: no new blocking accessibility findings", p.title());
    assertTrue(p.summary().contains("**Outcome: PASS.**"), p.summary());
    assertFalse(p.summary().contains(CheckPresenter.NOT_A_PASS_SENTENCE));
    assertTrue(p.summary().contains("No reasons."));
    assertTrue(p.summary().endsWith(CheckPresenter.LIMITATION_SENTENCE));
  }

  @Test
  void pt15_blockPresentation() {
    CheckPresentation p =
        CheckPresenter.present(
            evaluate(
                complete(
                    newAxe("button-name", 'a', Impact.CRITICAL),
                    newAxe("aria-allowed-attr", 'b', Impact.SERIOUS))));
    assertEquals("completed", p.status());
    assertEquals("failure", p.conclusion());
    assertEquals("InclusiveCI: 2 new blocking accessibility finding(s)", p.title());
    assertTrue(p.summary().contains("**Outcome: BLOCK.**"));
    assertFalse(p.summary().contains(CheckPresenter.NOT_A_PASS_SENTENCE));
    assertTrue(p.summary().contains("| BLOCKING | 2 |"));
    assertTrue(p.summary().endsWith(CheckPresenter.LIMITATION_SENTENCE));
  }

  @Test
  void pt15_inconclusivePresentationWithoutBlocking() {
    ComparisonResult r =
        result(
            ComparisonStatus.COMPARABLE_INCOMPLETE,
            List.of(),
            List.of(
                comparable("payment-button", "default"),
                gap("payment-button", "loading", TargetStatus.COMPLETED, TargetStatus.NOT_RUN,
                    null, null)),
            List.of());
    CheckPresentation p = CheckPresenter.present(evaluate(r));
    assertEquals("completed", p.status());
    assertEquals("failure", p.conclusion());
    assertEquals(
        "InclusiveCI: inconclusive — evidence incomplete or invalid (not a pass)", p.title());
    assertTrue(p.summary().contains("**Outcome: INCONCLUSIVE.**"));
    assertTrue(
        p.summary()
            .contains(
                "This is not a pass: the accessibility evidence was incomplete, invalid, or"
                    + " ambiguous."));
    assertFalse(p.summary().contains("confirmed blocking finding"));
    assertTrue(p.summary().contains("| INCONCLUSIVE | COVERAGE\\_NOT\\_RUN | payment-button / loading |"));
    assertTrue(p.summary().endsWith(CheckPresenter.LIMITATION_SENTENCE));
  }

  @Test
  void pt15_everyOutcomeMapsToSuccessOrFailureOnlyAndBlockTitleDiffersFromInconclusive() {
    for (int blocking : new int[] {0, 1}) {
      CheckPresentation block = null;
      CheckPresentation inconclusive = null;
      for (PolicyOutcome outcome : PolicyOutcome.values()) {
        PolicyDecision d =
            new PolicyDecision(
                outcome, "inclusiveci-default", "0.1.0", "0.1.0", "fp1",
                ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED, List.of(),
                severityCounts(0, blocking, 0, 0));
        CheckPresentation p = CheckPresenter.present(d);
        assertEquals("completed", p.status());
        assertFalse(FORBIDDEN_CONCLUSIONS.contains(p.conclusion()), p.conclusion());
        assertEquals(outcome == PolicyOutcome.PASS ? "success" : "failure", p.conclusion());
        assertTrue(p.summary().contains(CheckPresenter.LIMITATION_SENTENCE), outcome.name());
        assertTrue(p.title().length() <= 255);
        if (outcome == PolicyOutcome.BLOCK) {
          block = p;
        } else if (outcome == PolicyOutcome.INCONCLUSIVE) {
          inconclusive = p;
        }
      }
      assertNotEquals(block.title(), inconclusive.title());
    }
  }

  @Test
  void nullDecisionIsRejected() {
    NullPointerException e =
        assertThrows(NullPointerException.class, () -> CheckPresenter.present(null));
    assertEquals("decision", e.getMessage());
  }

  // ------------------------------------------------------------------ PT12 presentation part

  @Test
  void pt12_inconclusiveWithConfirmedBlockingStatesTheCount() {
    ComparisonResult r =
        result(
            ComparisonStatus.COMPARABLE_INCOMPLETE,
            List.of(),
            List.of(
                comparable("payment-button", "default"),
                gap("payment-button", "loading", TargetStatus.COMPLETED,
                    TargetStatus.EXECUTION_ERROR, null, "BROWSER_CRASH")),
            List.of(newAxe("button-name", 'a', Impact.CRITICAL)));
    PolicyDecision d = evaluate(r);
    assertEquals(PolicyOutcome.INCONCLUSIVE, d.outcome());

    CheckPresentation p = CheckPresenter.present(d);
    assertEquals("failure", p.conclusion());
    assertEquals(
        "InclusiveCI: inconclusive — evidence incomplete or invalid (not a pass);"
            + " 1 confirmed blocking finding(s)",
        p.title());
    assertTrue(p.summary().contains(CheckPresenter.NOT_A_PASS_SENTENCE));
    assertTrue(p.summary().contains("1 confirmed blocking finding(s) were also found."));
    // The BLOCKING reason is listed before the INCONCLUSIVE one (display order).
    List<String> rows = reasonRows(p.summary());
    assertEquals(2, rows.size());
    assertTrue(rows.get(0).startsWith("| BLOCKING | NEW\\_AXE\\_BLOCKING\\_IMPACT |"), rows.get(0));
    assertTrue(rows.get(1).startsWith("| INCONCLUSIVE | COVERAGE\\_EXECUTION\\_ERROR |"));
  }

  // ------------------------------------------------------------------ PT16 presentation part

  @Test
  void pt16_markerInRealFindingMessageSelectorAndHelpUrlNeverAppears() {
    byte[] headScan = JsonComparisonRealEvidenceT14Test.side("A-head").result();
    String planted =
        new String(headScan, StandardCharsets.UTF_8)
            .replace(
                "\"Buttons must have discernible text\"",
                "\"Buttons must have discernible text " + MARKER + "\"")
            .replace(
                "\"https://dequeuniversity.com/rules/axe/4.14/button-name?application=playwright\"",
                "\"https://example.invalid/" + MARKER + "\"")
            .replace(
                "\"button[data-testid=\\\"payment-button\\\"]\"",
                "\"button[data-" + MARKER + "]\"");
    assertEquals(3, planted.split(MARKER, -1).length - 1, "marker planted three times");
    ComparisonResult result =
        JsonComparisonRealEvidenceT14Test.compare(
            JsonComparisonRealEvidenceT14Test.expected(
                JsonComparisonRealEvidenceT14Test.RUN_A,
                JsonComparisonRealEvidenceT14Test.R0,
                JsonComparisonRealEvidenceT14Test.R1,
                JsonComparisonRealEvidenceT14Test.SCANNER_REVISION),
            JsonComparisonRealEvidenceT14Test.side("A-base"),
            new SideDocuments(
                planted.getBytes(StandardCharsets.UTF_8),
                JsonComparisonRealEvidenceT14Test.side("A-head").provenance()));
    assertEquals(ComparisonStatus.COMPARABLE_COMPLETE, result.status());
    PolicyDecision d = evaluate(result);
    assertEquals(PolicyOutcome.BLOCK, d.outcome());

    assertNoMarker(CheckPresenter.present(d));
  }

  @Test
  void pt16_markerInProblemValuesSelectorAndEvidenceRefsNeverAppears() {
    ComparisonResult incompatible =
        result(
            ComparisonStatus.INCOMPATIBLE,
            List.of(
                new Problem(
                    "PROVENANCE_RELAXED_PRECONDITIONS", "/provenance/relaxed", Side.HEAD,
                    MARKER + "-base", MARKER + "-head", MARKER + "-expected")),
            List.of(),
            List.of());
    ClassifiedFinding unmapped =
        new ClassifiedFinding(
            Classification.UNMAPPED, null, FindingType.AXE_RULE, "payment-button", "default",
            "color-contrast", null, TargetMapping.UNMAPPED, null, Side.HEAD, 0,
            "div." + MARKER, 0, 1, null, Impact.SERIOUS, null, List.of(),
            List.of("evidence/" + MARKER + ".json"));
    ComparisonResult withUnmapped =
        result(
            ComparisonStatus.COMPARABLE_COMPLETE,
            List.of(),
            List.of(comparable("payment-button", "default")),
            List.of(unmapped));

    for (ComparisonResult r : List.of(incompatible, withUnmapped)) {
      PolicyDecision d = evaluate(r);
      assertEquals(PolicyOutcome.INCONCLUSIVE, d.outcome());
      CheckPresentation p = CheckPresenter.present(d);
      assertNoMarker(p);
      assertEquals(1, reasonRows(p.summary()).size());
    }
  }

  @Test
  void pt16_untrustedIdentifiersAreEscapedNewlinesReplacedAndBounded() {
    String hostile = "a|b*c_d<e>f\ng`h" + "x".repeat(500);
    String hostileField = "/x|*_<>\r\n`" + "y".repeat(500);
    PolicyReason reason =
        new PolicyReason(
            ReasonCode.COMPARISON_INCOMPATIBLE, ReasonSeverity.INCONCLUSIVE, null, null, hostile,
            "st#[ate]\\", null, null, null, null, null, null, "SIDE_MISMATCH", hostileField,
            Side.HEAD, null, null, null, null);
    PolicyDecision d =
        new PolicyDecision(
            PolicyOutcome.INCONCLUSIVE, "inclusiveci-default", "0.1.0", "0.1.0", "fp1",
            ComparisonStatus.INCOMPATIBLE, EXPECTED, List.of(reason), severityCounts(1, 0, 0, 0));
    CheckPresentation p = CheckPresenter.present(d);
    String summary = p.summary();

    List<String> rows = reasonRows(summary);
    assertEquals(1, rows.size());
    String row = rows.get(0);
    // Sanitized value is "a|b*c_d<e>f g`h" (15 chars) + 500 x; bounded to 119 chars + "…".
    assertTrue(
        row.contains("a\\|b\\*c\\_d\\<e\\>f g\\`h" + "x".repeat(104) + "…"), row);
    assertFalse(summary.contains("x".repeat(105)));
    assertTrue(row.contains("st\\#\\[ate\\]\\\\"), row);
    // "/x|*_<>  `" (10 chars) + 109 y + "…".
    assertTrue(row.contains("/x\\|\\*\\_\\<\\>  \\`" + "y".repeat(109) + "…"), row);
    assertFalse(summary.contains("y".repeat(110)));
    assertFalse(summary.contains("\r"));
    assertFalse(summary.contains("a|b"));
    assertFalse(summary.contains("f\ng"));
    // Row still has exactly the 6 columns (7 unescaped pipes).
    assertEquals(7, unescapedPipes(row));
  }

  @Test
  void cellBoundsAndEscapesEveryListedCharacter() {
    assertEquals("-", CheckPresenter.cell(null));
    assertEquals("inclusiveci-default", CheckPresenter.cell("inclusiveci-default"));
    assertEquals("\\\\\\`\\*\\_\\[\\]\\<\\>\\#\\|", CheckPresenter.cell("\\`*_[]<>#|"));
    assertEquals("a b c d e", CheckPresenter.cell("a\nb\rc\td\u0000e"));
    String bounded = CheckPresenter.cell("z".repeat(121));
    assertEquals("z".repeat(119) + "…", bounded);
    assertEquals("z".repeat(120), CheckPresenter.cell("z".repeat(120)));
    // Worst case: every kept character escaped -> at most 2 * 120 characters.
    assertTrue(CheckPresenter.cell("|".repeat(1000)).length() <= 240);
    // A surrogate pair at the cut is not split.
    String emoji = "z".repeat(118) + "\uD83D\uDE00" + "zzz";
    String cut = CheckPresenter.cell(emoji);
    assertEquals("z".repeat(118) + "…", cut);
  }

  // ------------------------------------------------------------------ PT17

  @Test
  void pt17_sixtyReasonsListFiftyWithBlockingFirstAndOmittedBreakdown() {
    List<PolicyReason> reasons = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      reasons.add(reason(ReasonCode.COVERAGE_GAP, ReasonSeverity.INCONCLUSIVE, "inc", i));
    }
    for (int i = 0; i < 40; i++) {
      reasons.add(reason(ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, ReasonSeverity.WARNING, "warn", i));
    }
    for (int i = 0; i < 7; i++) {
      reasons.add(reason(ReasonCode.EXISTING_FINDING, ReasonSeverity.INFO, "info", i));
    }
    for (int i = 0; i < 3; i++) {
      reasons.add(reason(ReasonCode.NEW_AXE_BLOCKING_IMPACT, ReasonSeverity.BLOCKING, "block", i));
    }
    assertEquals(60, reasons.size());
    PolicyDecision d =
        new PolicyDecision(
            PolicyOutcome.INCONCLUSIVE, "inclusiveci-default", "0.1.0", "0.1.0", "fp1",
            ComparisonStatus.COMPARABLE_INCOMPLETE, EXPECTED, reasons,
            severityCounts(10, 3, 40, 7));
    CheckPresentation p = CheckPresenter.present(d);
    String summary = p.summary();

    List<String> rows = reasonRows(summary);
    assertEquals(50, rows.size());
    for (int i = 0; i < 3; i++) {
      assertTrue(rows.get(i).startsWith("| BLOCKING |"), rows.get(i));
      assertTrue(rows.get(i).contains("| block-" + i + " / default |"), rows.get(i));
    }
    for (int i = 3; i < 13; i++) {
      assertTrue(rows.get(i).startsWith("| INCONCLUSIVE |"), rows.get(i));
    }
    for (int i = 13; i < 50; i++) {
      assertTrue(rows.get(i).startsWith("| WARNING |"), rows.get(i));
    }
    // Decision order is kept within a severity.
    assertTrue(rows.get(13).contains("| warn-0 / default |"));
    assertTrue(rows.get(49).contains("| warn-36 / default |"));
    assertTrue(
        summary.contains("10 reasons omitted (0 BLOCKING, 0 INCONCLUSIVE, 3 WARNING, 7 INFO)"),
        summary);
    // Severity counts cover all 60 reasons, not only the listed ones.
    assertTrue(summary.contains("| BLOCKING | 3 |"));
    assertTrue(summary.contains("| INCONCLUSIVE | 10 |"));
    assertTrue(summary.contains("| WARNING | 40 |"));
    assertTrue(summary.contains("| INFO | 7 |"));
    assertTrue(summary.contains("| Total | 60 |"));
    assertTrue(summary.contains("3 confirmed blocking finding(s) were also found."));
    assertTrue(summary.length() <= 65535);
    assertTrue(p.title().length() <= 255);
    assertTrue(p.title().endsWith("; 3 confirmed blocking finding(s)"));
    assertTrue(summary.endsWith(CheckPresenter.LIMITATION_SENTENCE));
  }

  @Test
  void pt17_summaryHardCapDropsWholeRowsAndCountsThemAsOmitted() {
    String big = "|".repeat(500);
    List<PolicyReason> reasons = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      reasons.add(
          new PolicyReason(
              big + i, ReasonSeverity.WARNING, null, null, big, big, big, null, big, null, null,
              null, big, big, Side.BASE, null, null, null, null));
    }
    PolicyDecision d =
        new PolicyDecision(
            PolicyOutcome.PASS, "inclusiveci-default", "0.1.0", "0.1.0", "fp1",
            ComparisonStatus.COMPARABLE_COMPLETE, EXPECTED, reasons, severityCounts(0, 0, 60, 0));
    String summary = CheckPresenter.present(d).summary();
    assertTrue(summary.length() <= 65535, "length " + summary.length());
    int listed = reasonRows(summary).size();
    assertTrue(listed > 0 && listed < 50, "listed " + listed);
    int omitted = 60 - listed;
    assertTrue(
        summary.contains(
            omitted + " reasons omitted (0 BLOCKING, 0 INCONCLUSIVE, " + omitted + " WARNING, 0 INFO)"));
    assertTrue(summary.endsWith(CheckPresenter.LIMITATION_SENTENCE));
  }

  // ------------------------------------------------------------------ PT14 presentation part

  @Test
  void pt14_presentationsAreEqualAcrossShuffles() {
    for (ComparisonResult r :
        List.of(
            JsonComparisonRealEvidenceT14Test.runA(),
            JsonComparisonRealEvidenceT14Test.runB(),
            constructedMixed())) {
      CheckPresentation reference = CheckPresenter.present(evaluate(r));
      assertEquals(reference, CheckPresenter.present(evaluate(r)), "same result twice");
      boolean anyOrderChanged = false;
      for (long seed = 1; seed <= 20; seed++) {
        ComparisonResult s = shuffle(r, new Random(seed));
        anyOrderChanged |=
            !s.findings().equals(r.findings()) || !s.coverage().equals(r.coverage());
        assertEquals(reference, CheckPresenter.present(evaluate(s)), "seed " + seed);
      }
      assertTrue(anyOrderChanged, "no seed changed the input order");
    }
  }

  // ------------------------------------------------------------------ real T14 examples

  @Test
  void realT14RunAIsABlockPresentation() {
    CheckPresentation p = CheckPresenter.present(evaluate(JsonComparisonRealEvidenceT14Test.runA()));
    print("T14 run A", p);
    assertEquals("failure", p.conclusion());
    assertEquals("InclusiveCI: 1 new blocking accessibility finding(s)", p.title());
    List<String> rows = reasonRows(p.summary());
    assertTrue(rows.get(0).startsWith("| BLOCKING | NEW\\_AXE\\_BLOCKING\\_IMPACT |"), rows.get(0));
    assertTrue(rows.get(0).contains("| button-name |"), rows.get(0));
    assertTrue(
        rows.stream().anyMatch(r -> r.startsWith("| INFO | EXISTING\\_FINDING |") && r.contains("| label |")));
  }

  @Test
  void realT14RunBIsAnInconclusivePresentation() {
    CheckPresentation p = CheckPresenter.present(evaluate(JsonComparisonRealEvidenceT14Test.runB()));
    print("T14 run B", p);
    assertEquals("failure", p.conclusion());
    assertTrue(p.title().startsWith(CheckPresenter.INCONCLUSIVE_TITLE), p.title());
    assertTrue(p.summary().contains(CheckPresenter.NOT_A_PASS_SENTENCE));
    assertTrue(p.summary().contains("COVERAGE\\_TARGET\\_MISSING"));
    assertTrue(p.summary().contains("FINDING\\_UNVERIFIED"));
  }

  @Test
  void cleanConstructedResultIsAPassPresentation() {
    CheckPresentation p = CheckPresenter.present(evaluate(complete()));
    print("clean constructed result", p);
    assertEquals("success", p.conclusion());
    assertEquals(CheckPresenter.PASS_TITLE, p.title());
  }

  // ------------------------------------------------------------------ helpers

  private static void print(String label, CheckPresentation p) {
    System.out.println(
        "===== CheckPresentation: " + label + " =====\n"
            + "status: " + p.status() + "\n"
            + "conclusion: " + p.conclusion() + "\n"
            + "title: " + p.title() + "\n"
            + "summary:\n" + p.summary() + "\n"
            + "===== end " + label + " =====");
  }

  private static void assertNoMarker(CheckPresentation p) {
    assertFalse(p.title().contains(MARKER), p.title());
    assertFalse(p.summary().contains(MARKER), p.summary());
    // Escaped form would contain "MARKER-7c41a9" unchanged (no escapable characters), so the
    // plain check above also covers escaped rendering.
  }

  /** Rows of the reason table (between its header separator and the first non-row line). */
  private static List<String> reasonRows(String summary) {
    List<String> lines = List.of(summary.split("\n", -1));
    int header = lines.indexOf(REASON_TABLE_HEADER);
    if (header < 0) {
      return List.of();
    }
    List<String> rows = new ArrayList<>();
    for (int i = header + 2; i < lines.size() && lines.get(i).startsWith("| "); i++) {
      rows.add(lines.get(i));
    }
    return rows;
  }

  private static int unescapedPipes(String row) {
    int n = 0;
    for (int i = 0; i < row.length(); i++) {
      char c = row.charAt(i);
      if (c == '\\') {
        i++;
      } else if (c == '|') {
        n++;
      }
    }
    return n;
  }

  private static PolicyReason reason(String code, ReasonSeverity severity, String prefix, int i) {
    return new PolicyReason(
        code, severity, null, null, prefix + "-" + i, "default", "rule-" + i, null, "target",
        fp('a'), null, null, null, null, null, null, null, null, null);
  }

  private static ComparisonResult constructedMixed() {
    return result(
        ComparisonStatus.COMPARABLE_INCOMPLETE,
        List.of(),
        List.of(
            comparable("payment-button", "default"),
            comparable("tooltip", "default"),
            comparable("legacy-debt", "default"),
            gap("tooltip", "open", TargetStatus.TARGET_MISSING, TargetStatus.COMPLETED,
                "TARGET_MISSING", null),
            gap("tooltip", "hover", TargetStatus.COMPLETED, TargetStatus.NOT_RUN, null, null)),
        List.of(
            newAxe("button-name", 'a', Impact.CRITICAL),
            newAxe("color-contrast", 'b', Impact.MINOR),
            newKeyboard("tooltip-keyboard-open", '1', Impact.UNKNOWN),
            axe(Classification.EXISTING, "legacy-debt", "default", "label", "legacy-input",
                fp('g'), Impact.MODERATE, Impact.SERIOUS, ImpactChange.WORSENED),
            axe(Classification.RESOLVED, "legacy-debt", "default", "image-alt", "logo", fp('i'),
                Impact.SERIOUS, null, null),
            unmapped(Side.HEAD, ".b", Impact.SERIOUS)));
  }

  private static ComparisonResult shuffle(ComparisonResult r, Random random) {
    return new ComparisonResult(
        r.comparatorVersion(), r.fingerprintVersion(), r.status(), r.expected(),
        shuffled(r.problems(), random), shuffled(r.coverage(), random),
        shuffled(r.findings(), random), r.counts(), r.decisionInputsComplete());
  }

  private static <T> List<T> shuffled(List<T> list, Random random) {
    List<T> copy = new ArrayList<>(list);
    Collections.shuffle(copy, random);
    return copy;
  }
}
