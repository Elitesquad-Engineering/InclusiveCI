package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * T-FP: the fp1 fingerprint (Req 9.1, 9.2, 9.3).
 *
 * <p>Every expected digest below was computed outside Java, never with the code under test. Each
 * value was produced by both commands shown and the two agreed:
 *
 * <pre>
 * printf '%s' '&lt;canonical&gt;' | shasum -a 256
 * python3: s = json.dumps(arr, separators=(',', ':'), ensure_ascii=False)
 *          hashlib.sha256(s.encode('utf-8')).hexdigest()
 * </pre>
 *
 * For non-ASCII input, shasum was fed explicit UTF-8 bytes with {@code printf '...\xc3\xa9...'}.
 */
class FingerprinterTest {

  private static final Pattern FORMAT = Pattern.compile("^fp1:[0-9a-f]{64}$");

  /**
   * {@code printf '%s' '["fp1","AXE_RULE","payment-button","default","button-name","payment-button"]'
   * | shasum -a 256}
   */
  static final String BUTTON_NAME_FP =
      "fp1:220be5f653a45adeb455b834091c2baa9a3b5314b7e15b0614ded5a936c16e42";

  /**
   * {@code printf '%s'
   * '["fp1","KEYBOARD_SCENARIO","help-tooltip","tooltip-open","tooltip-keyboard-open","tooltip-trigger"]'
   * | shasum -a 256}
   */
  static final String TOOLTIP_FP =
      "fp1:7435a0be3a2b336ad28ee93f7a60f25c1a4351adb9d5213046ef0585cc96c1bb";

  /**
   * {@code printf
   * '["fp1","AXE_RULE","caf\xc3\xa9-card","d\xc3\xa9faut","image-alt","\xf0\x9f\x98\x80-target"]'
   * | shasum -a 256}
   */
  static final String UTF8_FP =
      "fp1:79da9c3b2fd23f12847d02e36f5c7f2f5126a9fa6b7a9aba33e9074c4319b49d";

  /**
   * The canonical text is the literal asserted in {@link #jsonEscapingOfQuoteBackslashAndControlCharacters}
   * (JSON escapes for quote, backslash, newline, U+0001, U+001F, tab). Computed by passing that
   * exact text, single-quoted, to {@code printf '%s' '...' | shasum -a 256} (the escapes are
   * literal backslash sequences in the shell), and cross-checked with python3 json.dumps.
   */
  static final String ESCAPE_FP =
      "fp1:7844830c4667f2e894298a62480ed61d954e826aec505fd990e112611915b4ec";

  static Finding axe(String componentId, String stateId, String ruleId, String stableTargetId) {
    return new Finding(
        FindingType.AXE_RULE,
        componentId,
        stateId,
        ruleId,
        null,
        TargetMapping.DECLARED,
        stableTargetId,
        1,
        Impact.CRITICAL,
        "Buttons must have discernible text",
        "https://dequeuniversity.com/rules/axe/4.14/button-name",
        "[data-testid=\"payment-button\"]",
        null,
        null,
        List.of("artifacts/head/payment-button/default/axe.json"));
  }

  static Finding buttonName() {
    return axe("payment-button", "default", "button-name", "payment-button");
  }

  static Finding tooltip() {
    return new Finding(
        FindingType.KEYBOARD_SCENARIO,
        "help-tooltip",
        "tooltip-open",
        null,
        "tooltip-keyboard-open",
        TargetMapping.DECLARED,
        "tooltip-trigger",
        1,
        Impact.SERIOUS,
        "Tooltip did not open on focus",
        null,
        "[data-testid=\"tooltip-trigger\"]",
        "tooltip visible",
        "tooltip hidden",
        List.of("artifacts/head/help-tooltip/tooltip-open/keyboard.json"));
  }

  /** Rebuilds {@code f} with one component replaced via a field name. */
  static Finding with(Finding f, String field, Object v) {
    return new Finding(
        field.equals("findingType") ? (FindingType) v : f.findingType(),
        field.equals("componentId") ? (String) v : f.componentId(),
        field.equals("stateId") ? (String) v : f.stateId(),
        field.equals("ruleId") ? (String) v : f.ruleId(),
        field.equals("scenarioId") ? (String) v : f.scenarioId(),
        field.equals("targetMapping") ? (TargetMapping) v : f.targetMapping(),
        field.equals("stableTargetId") ? (String) v : f.stableTargetId(),
        field.equals("occurrence") ? (Integer) v : f.occurrence(),
        field.equals("impact") ? (Impact) v : f.impact(),
        field.equals("message") ? (String) v : f.message(),
        field.equals("helpUrl") ? (String) v : f.helpUrl(),
        field.equals("selector") ? (String) v : f.selector(),
        field.equals("expected") ? (String) v : f.expected(),
        field.equals("observed") ? (String) v : f.observed(),
        field.equals("evidenceRefs") ? castList(v) : f.evidenceRefs());
  }

  @SuppressWarnings("unchecked")
  private static List<String> castList(Object v) {
    return (List<String>) v;
  }

  // ---- 1, 2: known answers and canonical strings ----

  @Test
  void axeButtonNameKnownAnswer() {
    assertEquals(
        "[\"fp1\",\"AXE_RULE\",\"payment-button\",\"default\",\"button-name\",\"payment-button\"]",
        Fingerprinter.canonicalArray(buttonName()));
    assertEquals(BUTTON_NAME_FP, Fingerprinter.fp1(buttonName()));
  }

  @Test
  void keyboardScenarioKnownAnswerUsesScenarioId() {
    assertEquals(
        "[\"fp1\",\"KEYBOARD_SCENARIO\",\"help-tooltip\",\"tooltip-open\","
            + "\"tooltip-keyboard-open\",\"tooltip-trigger\"]",
        Fingerprinter.canonicalArray(tooltip()));
    assertEquals(TOOLTIP_FP, Fingerprinter.fp1(tooltip()));
  }

  @Test
  void nonAsciiIsHashedAsUtf8() {
    Finding f = axe("caf\u00e9-card", "d\u00e9faut", "image-alt", "\uD83D\uDE00-target");
    assertEquals(
        "[\"fp1\",\"AXE_RULE\",\"caf\u00e9-card\",\"d\u00e9faut\",\"image-alt\",\"\uD83D\uDE00-target\"]",
        Fingerprinter.canonicalArray(f));
    assertEquals(UTF8_FP, Fingerprinter.fp1(f));
  }

  @Test
  void jsonEscapingOfQuoteBackslashAndControlCharacters() {
    Finding f = axe("comp\"q", "state\\b", "rule\nx", "t\u0001\u001f\tz");
    assertEquals(
        "[\"fp1\",\"AXE_RULE\",\"comp\\\"q\",\"state\\\\b\",\"rule\\nx\",\"t\\u0001\\u001f\\tz\"]",
        Fingerprinter.canonicalArray(f));
    assertEquals(ESCAPE_FP, Fingerprinter.fp1(f));
  }

  @Test
  void shortEscapesForBackspaceFormFeedCarriageReturn() {
    Finding f = axe("a\bb", "c\fd", "e\rf", "g\u0000h");
    assertEquals(
        "[\"fp1\",\"AXE_RULE\",\"a\\bb\",\"c\\fd\",\"e\\rf\",\"g\\u0000h\"]",
        Fingerprinter.canonicalArray(f));
  }

  // ---- 3: excluded attributes ----

  @Test
  void presentationAttributesDoNotAffectFingerprint() {
    Finding a = buttonName();
    List<Finding> variants =
        List.of(
            with(a, "occurrence", 7),
            with(a, "selector", "#other"),
            with(a, "selector", null),
            with(a, "message", "different message"),
            with(a, "helpUrl", "https://example.com/x"),
            with(a, "helpUrl", null),
            with(a, "impact", Impact.MINOR),
            with(a, "impact", Impact.UNKNOWN),
            with(a, "evidenceRefs", List.of()),
            with(a, "evidenceRefs", List.of("x.json", "y.json")));
    for (Finding v : variants) {
      assertEquals(BUTTON_NAME_FP, Fingerprinter.fp1(v), v.toString());
    }

    Finding k = tooltip();
    for (Finding v :
        List.of(
            with(k, "expected", "something else"),
            with(k, "observed", "something else"),
            with(k, "occurrence", 3),
            with(k, "evidenceRefs", List.of()))) {
      assertEquals(TOOLTIP_FP, Fingerprinter.fp1(v), v.toString());
    }
  }

  // ---- 4: identity sensitivity ----

  @Test
  void eachIdentityFieldChangesFingerprint() {
    Finding a = buttonName();
    List<Finding> changed =
        List.of(
            with(a, "componentId", "payment-button-2"),
            with(a, "stateId", "disabled"),
            with(a, "ruleId", "color-contrast"),
            with(a, "stableTargetId", "other-target"));
    for (Finding c : changed) {
      assertNotEquals(BUTTON_NAME_FP, Fingerprinter.fp1(c), c.toString());
    }

    Finding k = tooltip();
    assertNotEquals(TOOLTIP_FP, Fingerprinter.fp1(with(k, "scenarioId", "other-scenario")));
    assertNotEquals(TOOLTIP_FP, Fingerprinter.fp1(with(k, "stableTargetId", "other")));
  }

  @Test
  void findingTypeIsPartOfIdentity() {
    // Same strings in every slot; only findingType differs.
    Finding asAxe = axe("c", "s", "id", "t");
    Finding asKeyboard =
        with(with(with(asAxe, "findingType", FindingType.KEYBOARD_SCENARIO), "ruleId", null),
            "scenarioId", "id");
    assertNotEquals(Fingerprinter.fp1(asAxe), Fingerprinter.fp1(asKeyboard));
  }

  @Test
  void typeSelectsRuleIdOrScenarioIdSlot() {
    // AXE_RULE ignores a stray scenarioId; KEYBOARD_SCENARIO ignores a stray ruleId.
    assertEquals(BUTTON_NAME_FP, Fingerprinter.fp1(with(buttonName(), "scenarioId", "zzz")));
    assertEquals(TOOLTIP_FP, Fingerprinter.fp1(with(tooltip(), "ruleId", "zzz")));
  }

  // ---- 5, 7: format and determinism ----

  @Test
  void formatAndDeterminism() {
    for (Finding f : List.of(buttonName(), tooltip())) {
      String first = Fingerprinter.fp1(f);
      assertTrue(FORMAT.matcher(first).matches(), first);
      for (int i = 0; i < 5; i++) {
        assertEquals(first, Fingerprinter.fp1(f));
        assertEquals(first, Fingerprinter.fp1(with(f, "message", f.message())));
      }
    }
  }

  // ---- 6: rejections ----

  @Test
  void unmappedIsRejected() {
    Finding withSelectorOnly =
        with(with(buttonName(), "targetMapping", TargetMapping.UNMAPPED), "stableTargetId", null);
    Finding withStableId = with(buttonName(), "targetMapping", TargetMapping.UNMAPPED);
    assertThrows(IllegalArgumentException.class, () -> Fingerprinter.fp1(withSelectorOnly));
    assertThrows(IllegalArgumentException.class, () -> Fingerprinter.fp1(withStableId));
  }

  @Test
  void missingTypeIdOrStableTargetIdIsRejected() {
    IllegalArgumentException e1 =
        assertThrows(
            IllegalArgumentException.class,
            () -> Fingerprinter.fp1(with(buttonName(), "ruleId", null)));
    assertTrue(e1.getMessage().contains("ruleId"), e1.getMessage());
    IllegalArgumentException e2 =
        assertThrows(
            IllegalArgumentException.class,
            () -> Fingerprinter.fp1(with(tooltip(), "scenarioId", null)));
    assertTrue(e2.getMessage().contains("scenarioId"), e2.getMessage());
    IllegalArgumentException e3 =
        assertThrows(
            IllegalArgumentException.class,
            () -> Fingerprinter.fp1(with(buttonName(), "stableTargetId", null)));
    assertTrue(e3.getMessage().contains("stableTargetId"), e3.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\uD800", "a\uD800b", "\uDC00", "x\uDC00\uD800"})
  void unpairedSurrogateIsRejected(String bad) {
    assertThrows(
        IllegalArgumentException.class, () -> Fingerprinter.fp1(with(buttonName(), "stateId", bad)));
    assertThrows(IllegalArgumentException.class, () -> Fingerprinter.utf8(bad));
  }

  @Test
  void nullFindingIsRejected() {
    assertThrows(NullPointerException.class, () -> Fingerprinter.fp1(null));
  }

  // ---- 8: utf8 matches the JDK encoder ----

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "ascii",
        "\u0000\u007f",
        "\u0080\u07ff",
        "caf\u00e9",
        "\u0800\uffff\u20ac",
        "\uD83D\uDE00",
        "\uDBFF\uDFFF",
        "\uD800\uDC00",
        "mix \u00e9 \u4e2d \uD83C\uDF89 end"
      })
  void utf8MatchesJdkEncoder(String s) {
    assertArrayEquals(s.getBytes(StandardCharsets.UTF_8), Fingerprinter.utf8(s));
  }
}
