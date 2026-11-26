package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The integer locations normalized by {@link IntegerNormalization} are exactly the {@code "type":
 * "integer"} instance locations of the contract schemas, derived here by walking each schema
 * ({@code properties}, {@code items}, {@code contains}, local {@code $ref}, and the applicators).
 * A schema change that adds, moves, or removes an integer field fails this test.
 */
class IntegerLocationsMatchSchemasTest {

  private static final int MAX_DEPTH = 64;

  @Test
  void scanResultLocationsMatchSchema() {
    assertEquals(
        integerLocations(ContractFiles.tree("scan-result.schema.json")),
        new TreeSet<>(IntegerNormalization.SCAN_RESULT_INTEGER_LOCATIONS));
  }

  @Test
  void manifestLocationsMatchSchema() {
    assertEquals(
        integerLocations(ContractFiles.tree("target-manifest.schema.json")),
        new TreeSet<>(IntegerNormalization.MANIFEST_INTEGER_LOCATIONS));
  }

  private static Set<String> integerLocations(JsonNode root) {
    Set<String> out = new TreeSet<>();
    walk(root, root, "", out, 0);
    return out;
  }

  private static void walk(JsonNode root, JsonNode schema, String path, Set<String> out, int depth) {
    if (schema == null || !schema.isObject()) {
      return;
    }
    if (depth > MAX_DEPTH) {
      fail("schema recursion too deep at " + path);
    }
    JsonNode type = schema.get("type");
    if (type != null
        && (type.asText().equals("integer")
            || (type.isArray() && type.toString().contains("\"integer\"")))) {
      out.add(path);
    }
    for (String unsupported :
        new String[] {"patternProperties", "prefixItems", "dependentSchemas", "unevaluatedItems"}) {
      if (schema.has(unsupported)) {
        fail("walker does not handle " + unsupported + " at " + path);
      }
    }
    for (String unsupported : new String[] {"additionalProperties", "unevaluatedProperties"}) {
      if (schema.has(unsupported) && schema.get(unsupported).isObject()) {
        fail("walker does not handle schema-valued " + unsupported + " at " + path);
      }
    }
    JsonNode ref = schema.get("$ref");
    if (ref != null) {
      String target = ref.asText();
      if (!target.startsWith("#/")) {
        fail("non-local $ref " + target);
      }
      walk(root, root.at(target.substring(1)), path, out, depth + 1);
    }
    JsonNode properties = schema.get("properties");
    if (properties != null) {
      Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> f = fields.next();
        walk(root, f.getValue(), path + "/" + f.getKey(), out, depth + 1);
      }
    }
    walk(root, schema.get("items"), path + "/*", out, depth + 1);
    walk(root, schema.get("contains"), path + "/*", out, depth + 1);
    for (String key : new String[] {"allOf", "anyOf", "oneOf"}) {
      JsonNode list = schema.get(key);
      if (list != null) {
        list.forEach(s -> walk(root, s, path, out, depth + 1));
      }
    }
    for (String key : new String[] {"if", "then", "else", "not"}) {
      walk(root, schema.get(key), path, out, depth + 1);
    }
  }
}
