package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Schema conformance of one parsed document against a compiled contract schema (Req 3.1, 3.5,
 * 3.14). Each library error becomes one {@code INPUT_SCHEMA_INVALID} {@link Problem} whose {@code
 * field} is the JSON Pointer of the failing instance location ({@code ""} for the document root).
 * Problems carry no library message, so payload content never leaks into results.
 */
public final class SchemaConformance {

  /** Problem code for any schema non-conformance, including unsupported {@code schemaVersion}. */
  public static final String INPUT_SCHEMA_INVALID = "INPUT_SCHEMA_INVALID";

  private static final Comparator<SchemaViolation> ORDER =
      Comparator.comparing(SchemaViolation::pointer)
          .thenComparing(SchemaViolation::keyword)
          .thenComparing(SchemaViolation::schemaLocation);

  private SchemaConformance() {}

  /**
   * One library error.
   *
   * @param pointer JSON Pointer of the failing instance location
   * @param keyword failing schema keyword, for example {@code format}, {@code required}
   * @param schemaLocation location of the failing keyword in the schema
   */
  public record SchemaViolation(String pointer, String keyword, String schemaLocation) {
    public SchemaViolation {
      Objects.requireNonNull(pointer, "pointer");
      Objects.requireNonNull(keyword, "keyword");
      Objects.requireNonNull(schemaLocation, "schemaLocation");
    }
  }

  /** Distinct problems, sorted by field, for a document of the given side. */
  public static List<Problem> check(JsonNode document, Schema schema, Side side) {
    Objects.requireNonNull(side, "side");
    return violations(document, schema).stream()
        .map(v -> new Problem(INPUT_SCHEMA_INVALID, v.pointer(), side, null, null, null))
        .distinct()
        .toList();
  }

  /** Every library error with its keyword, sorted by pointer, keyword, and schema location. */
  public static List<SchemaViolation> violations(JsonNode document, Schema schema) {
    Objects.requireNonNull(document, "document");
    Objects.requireNonNull(schema, "schema");
    List<Error> errors = schema.validate(document);
    return errors.stream()
        .map(
            e ->
                new SchemaViolation(
                    pointerOf(e),
                    Objects.toString(e.getKeyword(), ""),
                    Objects.toString(e.getSchemaLocation(), "")))
        .distinct()
        .sorted(ORDER)
        .toList();
  }

  private static String pointerOf(Error error) {
    // Registry is configured with PathType.JSON_POINTER, whose root renders as "".
    return error.getInstanceLocation() == null ? "" : error.getInstanceLocation().toString();
  }
}
