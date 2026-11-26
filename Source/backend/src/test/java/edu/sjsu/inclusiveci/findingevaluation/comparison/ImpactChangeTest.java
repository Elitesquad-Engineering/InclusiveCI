package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Task 8.2: {@link ImpactChange#of} (Req 13.2, 13.3). */
class ImpactChangeTest {

  private static final List<Impact> ORDER =
      List.of(Impact.MINOR, Impact.MODERATE, Impact.SERIOUS, Impact.CRITICAL);

  @Test
  void followsSeverityOrderForEveryKnownPair() {
    for (int i = 0; i < ORDER.size(); i++) {
      for (int j = 0; j < ORDER.size(); j++) {
        ImpactChange expected =
            j > i ? ImpactChange.WORSENED : j < i ? ImpactChange.IMPROVED : ImpactChange.UNCHANGED;
        assertEquals(expected, ImpactChange.of(ORDER.get(i), ORDER.get(j)), ORDER.get(i) + "->" + ORDER.get(j));
      }
    }
  }

  @Test
  void namedExamples() {
    assertEquals(ImpactChange.WORSENED, ImpactChange.of(Impact.SERIOUS, Impact.CRITICAL));
    assertEquals(ImpactChange.IMPROVED, ImpactChange.of(Impact.CRITICAL, Impact.SERIOUS));
    assertEquals(ImpactChange.UNCHANGED, ImpactChange.of(Impact.MINOR, Impact.MINOR));
  }

  @Test
  void unknownOnEitherSideIsUnknown() {
    for (Impact i : Impact.values()) {
      assertEquals(ImpactChange.UNKNOWN, ImpactChange.of(Impact.UNKNOWN, i));
      assertEquals(ImpactChange.UNKNOWN, ImpactChange.of(i, Impact.UNKNOWN));
    }
  }

  @Test
  void rejectsNull() {
    assertThrows(NullPointerException.class, () -> ImpactChange.of(null, Impact.MINOR));
    assertThrows(NullPointerException.class, () -> ImpactChange.of(Impact.MINOR, null));
  }
}
