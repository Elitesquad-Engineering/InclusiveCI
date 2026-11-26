package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

/** Req 2.3: ExpectedComparison rejects malformed values with an exception naming the field. */
class ExpectedComparisonTest {

  static final String SHA_A = "a".repeat(40);
  static final String SHA_B = "0123456789abcdef0123456789abcdef01234567";
  static final String SHA_C = "c".repeat(40);
  static final String SHA256_A = "0123456789abcdef".repeat(4);
  static final String SHA256_B = "f".repeat(64);
  static final String RUN_ID = "3f2b8c1e-7a4d-4e2f-9b6a-1c2d3e4f5a6b";

  static ExpectedComparison valid() {
    return new ExpectedComparison(
        123456789L,
        42,
        RUN_ID,
        1,
        BaseSelection.MERGE_BASE,
        SHA_A,
        SHA_B,
        SHA256_A,
        SHA256_B,
        SHA_C);
  }

  private static void assertRejected(String field, Object value) {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class, () -> RecordReflection.with(valid(), field, value));
    assertTrue(
        e.getMessage().startsWith(field + ":"),
        () -> "message should start with '" + field + ":' but was: " + e.getMessage());
  }

  @Test
  void validConstructionKeepsEveryField() {
    ExpectedComparison expected = valid();
    assertEquals(123456789L, expected.repositoryId());
    assertEquals(42, expected.pullRequestNumber());
    assertEquals(RUN_ID, expected.runId());
    assertEquals(1, expected.attempt());
    assertEquals(BaseSelection.MERGE_BASE, expected.baseSelection());
    assertEquals(SHA_A, expected.baseSha());
    assertEquals(SHA_B, expected.headSha());
    assertEquals(SHA256_A, expected.manifestSha256());
    assertEquals(SHA256_B, expected.configurationHash());
    assertEquals(SHA_C, expected.scannerRevision());
  }

  @ParameterizedTest
  @ValueSource(strings = {"baseSha", "headSha", "scannerRevision"})
  void commitShaFieldsRejectMalformedValues(String field) {
    assertRejected(field, "a".repeat(39));
    assertRejected(field, "a".repeat(41));
    assertRejected(field, "A".repeat(40));
    assertRejected(field, "0123456789ABCDEF0123456789abcdef01234567");
    assertRejected(field, "g".repeat(40));
    assertRejected(field, " " + "a".repeat(39));
    assertRejected(field, "");
    assertRejected(field, "a".repeat(64));
  }

  @ParameterizedTest
  @ValueSource(strings = {"manifestSha256", "configurationHash"})
  void sha256FieldsRejectMalformedValues(String field) {
    assertRejected(field, "a".repeat(63));
    assertRejected(field, "a".repeat(65));
    assertRejected(field, "A".repeat(64));
    assertRejected(field, "z".repeat(64));
    assertRejected(field, "a".repeat(40));
    assertRejected(field, "");
  }

  /**
   * Documented case rule: runId follows the contract's {@code format: uuid} (8-4-4-4-12 hex digits,
   * either case, no URN prefix or braces).
   */
  @Test
  void runIdAcceptsUuidInEitherCase() {
    assertDoesNotThrow(() -> RecordReflection.with(valid(), "runId", RUN_ID.toUpperCase()));
    assertDoesNotThrow(
        () -> RecordReflection.with(valid(), "runId", "00000000-0000-0000-0000-000000000000"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not-a-uuid",
        "3f2b8c1e7a4d4e2f9b6a1c2d3e4f5a6b",
        "3f2b8c1e-7a4d-4e2f-9b6a-1c2d3e4f5a6",
        "3f2b8c1e-7a4d-4e2f-9b6a-1c2d3e4f5a6bc",
        "3f2b8c1-e7a4d-4e2f-9b6a-1c2d3e4f5a6b",
        "3f2b8c1g-7a4d-4e2f-9b6a-1c2d3e4f5a6b",
        "{3f2b8c1e-7a4d-4e2f-9b6a-1c2d3e4f5a6b}",
        "urn:uuid:3f2b8c1e-7a4d-4e2f-9b6a-1c2d3e4f5a6b",
        " 3f2b8c1e-7a4d-4e2f-9b6a-1c2d3e4f5a6b"
      })
  void runIdRejectsMalformedUuids(String runId) {
    assertRejected("runId", runId);
  }

  @Test
  void attemptBounds() {
    assertRejected("attempt", 0);
    assertRejected("attempt", 101);
    assertRejected("attempt", -1);
    assertEquals(1, RecordReflection.with(valid(), "attempt", 1).attempt());
    assertEquals(100, RecordReflection.with(valid(), "attempt", 100).attempt());
  }

  @Test
  void positiveIdentifiers() {
    assertRejected("repositoryId", 0L);
    assertRejected("repositoryId", -1L);
    assertRejected("pullRequestNumber", 0);
    assertRejected("pullRequestNumber", -7);
    assertEquals(1L, RecordReflection.with(valid(), "repositoryId", 1L).repositoryId());
    assertEquals(1, RecordReflection.with(valid(), "pullRequestNumber", 1).pullRequestNumber());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "runId",
        "baseSelection",
        "baseSha",
        "headSha",
        "manifestSha256",
        "configurationHash",
        "scannerRevision"
      })
  void nullRequiredFieldThrowsNullPointerNamingTheField(String field) {
    NullPointerException e =
        assertThrows(NullPointerException.class, () -> RecordReflection.with(valid(), field, null));
    assertEquals(field, e.getMessage());
  }
}
