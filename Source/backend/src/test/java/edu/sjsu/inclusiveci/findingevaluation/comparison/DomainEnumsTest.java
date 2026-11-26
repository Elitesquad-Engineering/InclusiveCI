package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Enum constants use the exact spellings of scan-result schema 2.0.0 and the design's output model. */
class DomainEnumsTest {

  static Stream<Arguments> enums() {
    return Stream.of(
        // Contract enums (Source/contracts/scan-result.schema.json)
        Arguments.of(Side.class, List.of("BASE", "HEAD")),
        Arguments.of(BaseSelection.class, List.of("TARGET_BRANCH_TIP", "MERGE_BASE", "ACCEPTED_BASELINE")),
        Arguments.of(RunStatus.class, List.of("COMPLETE", "INCOMPLETE", "ERROR")),
        Arguments.of(TargetStatus.class, List.of("COMPLETED", "TARGET_MISSING", "EXECUTION_ERROR", "NOT_RUN")),
        Arguments.of(CheckType.class, List.of("AXE", "KEYBOARD_SCENARIO")),
        Arguments.of(CheckStatus.class, List.of("PASSED", "FAILED", "ERROR", "NOT_RUN")),
        Arguments.of(FindingType.class, List.of("AXE_RULE", "KEYBOARD_SCENARIO")),
        Arguments.of(TargetMapping.class, List.of("DECLARED", "UNMAPPED")),
        Arguments.of(Impact.class, List.of("CRITICAL", "SERIOUS", "MODERATE", "MINOR", "UNKNOWN")),
        // Output enums (design Data Models)
        Arguments.of(ComparisonStatus.class,
            List.of("COMPARABLE_COMPLETE", "COMPARABLE_INCOMPLETE", "INCOMPATIBLE", "INVALID_INPUT")),
        Arguments.of(Classification.class,
            List.of("NEW", "EXISTING", "RESOLVED", "AMBIGUOUS", "UNMAPPED", "UNVERIFIED")),
        Arguments.of(ImpactChange.class, List.of("WORSENED", "IMPROVED", "UNCHANGED", "UNKNOWN")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("enums")
  void enumHasExactlyTheContractConstants(Class<? extends Enum<?>> type, List<String> expected) {
    assertEquals(
        expected, Arrays.stream(type.getEnumConstants()).map(Enum::name).toList());
  }

  @Test
  void impactJsonValuesAreTheContractSpellings() {
    assertEquals(
        List.of("critical", "serious", "moderate", "minor", "unknown"),
        Arrays.stream(Impact.values()).map(Impact::jsonValue).toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"critical", "serious", "moderate", "minor", "unknown"})
  void impactFromJsonValueRoundTrips(String spelling) {
    Impact impact = Impact.fromJsonValue(spelling);
    assertEquals(spelling, impact.jsonValue());
    assertSame(impact, Impact.fromJsonValue(impact.jsonValue()));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"Critical", "CRITICAL", "severe", " critical", "critical "})
  void impactFromJsonValueRejectsOtherStrings(String value) {
    assertThrows(IllegalArgumentException.class, () -> Impact.fromJsonValue(value));
  }
}
