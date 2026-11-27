package edu.sjsu.inclusiveci.findingevaluation.policy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** PT19 and domain-type invariants of the policy package (Req 2.1, 2.2, 2.3, 7.1). */
class PolicyDomainTypesTest {

  private static ExpectedComparison expected() {
    return new ExpectedComparison(
        1L,
        1,
        "123e4567-e89b-42d3-a456-426614174000",
        1,
        BaseSelection.MERGE_BASE,
        "a".repeat(40),
        "b".repeat(40),
        "c".repeat(64),
        "d".repeat(64),
        "e".repeat(40));
  }

  private static PolicyReason reason(String code, ReasonSeverity severity) {
    return new PolicyReason(
        code, severity, null, null, null, null, null, null, null, null, null, null, null, null, null,
        null, null, null, null);
  }

  private static SortedMap<ReasonSeverity, Integer> zeroCounts() {
    SortedMap<ReasonSeverity, Integer> m = new TreeMap<>();
    for (ReasonSeverity s : ReasonSeverity.values()) m.put(s, 0);
    return m;
  }

  private static PolicyDecision decision(
      List<PolicyReason> reasons, SortedMap<ReasonSeverity, Integer> counts) {
    return new PolicyDecision(
        PolicyOutcome.PASS,
        "inclusiveci-default",
        "0.1.0",
        "0.1.0",
        "fp1",
        ComparisonStatus.COMPARABLE_COMPLETE,
        expected(),
        reasons,
        counts);
  }

  // ---- PolicySnapshot (PT19) ----

  @Test
  void defaultPolicyValues() {
    PolicySnapshot d = PolicySnapshot.DEFAULT;
    assertEquals("inclusiveci-default", d.policyId());
    assertEquals("0.1.0", d.policyVersion());
    assertEquals(Set.of(Impact.CRITICAL, Impact.SERIOUS, Impact.UNKNOWN), d.blockingAxeImpacts());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "Inclusive", "a_b", "-a", "a-", "a--b", "a b", "a.b"})
  void rejectsNonKebabPolicyId(String id) {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> new PolicySnapshot(id, "0.1.0", Set.of(Impact.CRITICAL)));
    assertTrue(e.getMessage().startsWith("policyId"), e.getMessage());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "1", "1.0", "01.0.0", "1.0.0.0", "v1.0.0", "1.0.0-", "1.0.0 "})
  void rejectsNonSemverPolicyVersion(String version) {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> new PolicySnapshot("p", version, Set.of(Impact.CRITICAL)));
    assertTrue(e.getMessage().startsWith("policyVersion"), e.getMessage());
  }

  @Test
  void acceptsSemverWithPreReleaseAndBuild() {
    assertEquals("1.2.3-rc.1+b5", new PolicySnapshot("p-1", "1.2.3-rc.1+b5", Set.of(Impact.MINOR)).policyVersion());
  }

  @Test
  void rejectsEmptyBlockingSet() {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> new PolicySnapshot("p", "0.1.0", Set.of()));
    assertTrue(e.getMessage().startsWith("blockingAxeImpacts"), e.getMessage());
  }

  @Test
  void rejectsNullSnapshotComponentsNamingThem() {
    Set<Impact> s = Set.of(Impact.CRITICAL);
    assertEquals(
        "policyId",
        assertThrows(NullPointerException.class, () -> new PolicySnapshot(null, "0.1.0", s)).getMessage());
    assertEquals(
        "policyVersion",
        assertThrows(NullPointerException.class, () -> new PolicySnapshot("p", null, s)).getMessage());
    assertEquals(
        "blockingAxeImpacts",
        assertThrows(NullPointerException.class, () -> new PolicySnapshot("p", "0.1.0", null))
            .getMessage());
    Set<Impact> withNull = new HashSet<>(Arrays.asList(Impact.CRITICAL, null));
    assertThrows(NullPointerException.class, () -> new PolicySnapshot("p", "0.1.0", withNull));
  }

  @Test
  void blockingSetIsCopiedAndImmutable() {
    Set<Impact> source = EnumSet.of(Impact.CRITICAL);
    PolicySnapshot p = new PolicySnapshot("p", "0.1.0", source);
    source.add(Impact.MINOR);
    assertEquals(Set.of(Impact.CRITICAL), p.blockingAxeImpacts());
    assertThrows(UnsupportedOperationException.class, () -> p.blockingAxeImpacts().add(Impact.MINOR));
    assertThrows(
        UnsupportedOperationException.class,
        () -> PolicySnapshot.DEFAULT.blockingAxeImpacts().remove(Impact.CRITICAL));
  }

  // ---- ReasonSeverity / PolicyOutcome / ReasonCode ----

  @Test
  void severityDeclarationOrderIsSortRank() {
    assertArrayEquals(
        new ReasonSeverity[] {
          ReasonSeverity.INCONCLUSIVE, ReasonSeverity.BLOCKING, ReasonSeverity.WARNING, ReasonSeverity.INFO
        },
        ReasonSeverity.values());
  }

  @Test
  void outcomeValues() {
    assertArrayEquals(
        new PolicyOutcome[] {PolicyOutcome.PASS, PolicyOutcome.BLOCK, PolicyOutcome.INCONCLUSIVE},
        PolicyOutcome.values());
  }

  @Test
  void reasonCodesEqualTheirNames() {
    List<String> codes =
        List.of(
            ReasonCode.RESULT_UNSUPPORTED_VERSION, ReasonCode.RESULT_INCONSISTENT,
            ReasonCode.COMPARISON_INVALID_INPUT, ReasonCode.COMPARISON_INCOMPATIBLE,
            ReasonCode.COVERAGE_EXECUTION_ERROR, ReasonCode.COVERAGE_TARGET_MISSING,
            ReasonCode.COVERAGE_NOT_RUN, ReasonCode.COVERAGE_GAP,
            ReasonCode.FINDING_UNVERIFIED, ReasonCode.FINDING_AMBIGUOUS, ReasonCode.FINDING_UNMAPPED,
            ReasonCode.NEW_AXE_BLOCKING_IMPACT, ReasonCode.NEW_KEYBOARD_FAILURE,
            ReasonCode.NEW_AXE_NON_BLOCKING_IMPACT, ReasonCode.EXISTING_IMPACT_WORSENED,
            ReasonCode.EXISTING_FINDING, ReasonCode.RESOLVED_FINDING);
    List<String> expectedNames =
        List.of(
            "RESULT_UNSUPPORTED_VERSION", "RESULT_INCONSISTENT",
            "COMPARISON_INVALID_INPUT", "COMPARISON_INCOMPATIBLE",
            "COVERAGE_EXECUTION_ERROR", "COVERAGE_TARGET_MISSING", "COVERAGE_NOT_RUN", "COVERAGE_GAP",
            "FINDING_UNVERIFIED", "FINDING_AMBIGUOUS", "FINDING_UNMAPPED",
            "NEW_AXE_BLOCKING_IMPACT", "NEW_KEYBOARD_FAILURE", "NEW_AXE_NON_BLOCKING_IMPACT",
            "EXISTING_IMPACT_WORSENED", "EXISTING_FINDING", "RESOLVED_FINDING");
    assertEquals(expectedNames, codes);
    long declared =
        Arrays.stream(ReasonCode.class.getDeclaredFields())
            .filter(f -> java.lang.reflect.Modifier.isStatic(f.getModifiers()))
            .count();
    assertEquals(expectedNames.size(), declared);
  }

  // ---- PolicyReason ----

  @Test
  void reasonRequiresCodeAndSeverityOnly() {
    assertEquals(
        "code",
        assertThrows(NullPointerException.class, () -> reason(null, ReasonSeverity.INFO)).getMessage());
    assertEquals(
        "severity",
        assertThrows(NullPointerException.class, () -> reason(ReasonCode.RESOLVED_FINDING, null))
            .getMessage());
    PolicyReason r = reason(ReasonCode.RESULT_INCONSISTENT, ReasonSeverity.INCONCLUSIVE);
    assertEquals(ReasonCode.RESULT_INCONSISTENT, r.code());
  }

  // ---- PolicyDecision ----

  @Test
  void decisionRejectsNullComponentsNamingThem() {
    List<PolicyReason> rs = List.of();
    SortedMap<ReasonSeverity, Integer> c = zeroCounts();
    ExpectedComparison e = expected();
    ComparisonStatus st = ComparisonStatus.COMPARABLE_COMPLETE;
    PolicyOutcome o = PolicyOutcome.PASS;
    Map<String, Runnable> cases =
        Map.of(
            "outcome", () -> new PolicyDecision(null, "p", "0.1.0", "0.1.0", "fp1", st, e, rs, c),
            "policyId", () -> new PolicyDecision(o, null, "0.1.0", "0.1.0", "fp1", st, e, rs, c),
            "policyVersion", () -> new PolicyDecision(o, "p", null, "0.1.0", "fp1", st, e, rs, c),
            "comparatorVersion", () -> new PolicyDecision(o, "p", "0.1.0", null, "fp1", st, e, rs, c),
            "fingerprintVersion", () -> new PolicyDecision(o, "p", "0.1.0", "0.1.0", null, st, e, rs, c),
            "comparisonStatus", () -> new PolicyDecision(o, "p", "0.1.0", "0.1.0", "fp1", null, e, rs, c),
            "expected", () -> new PolicyDecision(o, "p", "0.1.0", "0.1.0", "fp1", st, null, rs, c),
            "reasons", () -> new PolicyDecision(o, "p", "0.1.0", "0.1.0", "fp1", st, e, null, c),
            "severityCounts", () -> new PolicyDecision(o, "p", "0.1.0", "0.1.0", "fp1", st, e, rs, null));
    cases.forEach(
        (name, r) -> assertEquals(name, assertThrows(NullPointerException.class, r::run).getMessage()));
  }

  @Test
  void decisionCopiesReasonsAndCountsImmutably() {
    List<PolicyReason> reasons = new ArrayList<>(List.of(reason(ReasonCode.EXISTING_FINDING, ReasonSeverity.INFO)));
    SortedMap<ReasonSeverity, Integer> counts = zeroCounts();
    counts.put(ReasonSeverity.INFO, 1);
    PolicyDecision d = decision(reasons, counts);

    reasons.add(reason(ReasonCode.RESOLVED_FINDING, ReasonSeverity.INFO));
    counts.put(ReasonSeverity.INFO, 99);
    assertEquals(1, d.reasons().size());
    assertEquals(1, d.severityCounts().get(ReasonSeverity.INFO));

    assertThrows(UnsupportedOperationException.class, () -> d.reasons().add(reason("X", ReasonSeverity.INFO)));
    assertThrows(UnsupportedOperationException.class, () -> d.severityCounts().put(ReasonSeverity.INFO, 2));
    assertThrows(UnsupportedOperationException.class, () -> d.severityCounts().clear());
    assertEquals(List.of(ReasonSeverity.values()), List.copyOf(d.severityCounts().keySet()));
  }

  @Test
  void decisionRejectsNullReasonElementAndNullCount() {
    List<PolicyReason> withNull = new ArrayList<>();
    withNull.add(null);
    assertThrows(NullPointerException.class, () -> decision(withNull, zeroCounts()));
    SortedMap<ReasonSeverity, Integer> badCounts = zeroCounts();
    badCounts.put(ReasonSeverity.INFO, null);
    assertThrows(NullPointerException.class, () -> decision(List.of(), badCounts));
  }

  @Test
  void equalInputsGiveEqualDecisions() {
    assertEquals(decision(List.of(), zeroCounts()), decision(List.of(), zeroCounts()));
  }

  // ---- CheckPresentation ----

  @Test
  void checkPresentationRequiresAllComponents() {
    assertEquals("status", assertThrows(NullPointerException.class, () -> new CheckPresentation(null, "success", "t", "s")).getMessage());
    assertEquals("conclusion", assertThrows(NullPointerException.class, () -> new CheckPresentation("completed", null, "t", "s")).getMessage());
    assertEquals("title", assertThrows(NullPointerException.class, () -> new CheckPresentation("completed", "success", null, "s")).getMessage());
    assertEquals("summary", assertThrows(NullPointerException.class, () -> new CheckPresentation("completed", "success", "t", null)).getMessage());
  }
}
