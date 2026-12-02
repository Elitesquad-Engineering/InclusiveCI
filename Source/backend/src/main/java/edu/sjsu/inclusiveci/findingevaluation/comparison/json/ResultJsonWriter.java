package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.AffectedCheck;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Classification;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ClassifiedFinding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CoverageEntry;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * Canonical JSON writer for {@link ComparisonResult} (Req 15.2, 15.4).
 *
 * <ul>
 *   <li>UTF-8 bytes, no byte order mark, no insignificant whitespace, no trailing newline.
 *   <li>Object keys sorted lexicographically ({@link String#compareTo}, UTF-16 code units) at every
 *       level. The key order is produced by this writer and never depends on record component
 *       order, Jackson configuration defaults, or the JVM.
 *   <li>Field names equal the record component names in {@code design.md}. Every field is written
 *       explicitly; nothing is serialized by reflection.
 *   <li>{@code null} components are omitted. Required lists are always written, empty as {@code []}.
 *   <li>Enums are written as their constant names (design "Canonical JSON"), including {@code
 *       Impact} ({@code SERIOUS}, not the contract's lowercase {@code serious}).
 *   <li>{@code counts} is an object keyed by classification name with all six classifications; a
 *       classification absent from the map is written as {@code 0}.
 *   <li>Integers are written as JSON integer literals.
 * </ul>
 *
 * The output contains only {@link ComparisonResult} content; it never includes raw input payloads.
 * The writer is stateless and thread-safe.
 */
public final class ResultJsonWriter {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final ObjectMapper MAPPER =
      new ObjectMapper().disable(SerializationFeature.INDENT_OUTPUT);

  private ResultJsonWriter() {}

  /** Writes {@code result} as canonical JSON bytes. */
  public static byte[] write(ComparisonResult result) {
    Objects.requireNonNull(result, "result");
    JsonNode canonical = sortKeys(toTree(result));
    try {
      return MAPPER.writeValueAsBytes(canonical);
    } catch (JsonProcessingException e) {
      // Not reachable for an in-memory tree of strings, numbers, booleans, arrays, and objects.
      throw new IllegalStateException("cannot serialize comparison result", e);
    }
  }

  /** The result as a JSON tree; key order is not canonical until {@link #sortKeys(JsonNode)}. */
  static ObjectNode toTree(ComparisonResult r) {
    ObjectNode o = NODES.objectNode();
    o.put("comparatorVersion", r.comparatorVersion());
    o.put("fingerprintVersion", r.fingerprintVersion());
    o.put("status", r.status().name());
    o.set("expected", expected(r.expected()));
    ArrayNode problems = o.putArray("problems");
    r.problems().forEach(p -> problems.add(problem(p)));
    ArrayNode coverage = o.putArray("coverage");
    r.coverage().forEach(c -> coverage.add(coverageEntry(c)));
    ArrayNode findings = o.putArray("findings");
    r.findings().forEach(f -> findings.add(finding(f)));
    ObjectNode counts = o.putObject("counts");
    for (Classification c : Classification.values()) {
      Integer n = r.counts().get(c);
      counts.put(c.name(), n == null ? 0 : n);
    }
    o.put("decisionInputsComplete", r.decisionInputsComplete());
    return o;
  }

  private static ObjectNode expected(ExpectedComparison e) {
    ObjectNode o = NODES.objectNode();
    o.put("repositoryId", e.repositoryId());
    o.put("pullRequestNumber", e.pullRequestNumber());
    o.put("runId", e.runId());
    o.put("attempt", e.attempt());
    o.put("baseSelection", e.baseSelection().name());
    o.put("baseSha", e.baseSha());
    o.put("headSha", e.headSha());
    o.put("manifestSha256", e.manifestSha256());
    o.put("configurationHash", e.configurationHash());
    o.put("scannerRevision", e.scannerRevision());
    return o;
  }

  private static ObjectNode problem(Problem p) {
    ObjectNode o = NODES.objectNode();
    o.put("code", p.code());
    o.put("field", p.field());
    putEnum(o, "side", p.side());
    putString(o, "baseValue", p.baseValue());
    putString(o, "headValue", p.headValue());
    putString(o, "expectedValue", p.expectedValue());
    return o;
  }

  private static ObjectNode coverageEntry(CoverageEntry c) {
    ObjectNode o = NODES.objectNode();
    o.put("componentId", c.componentId());
    o.put("stateId", c.stateId());
    o.put("comparable", c.comparable());
    o.put("baseStatus", c.baseStatus().name());
    o.put("headStatus", c.headStatus().name());
    putString(o, "baseErrorCode", c.baseErrorCode());
    putString(o, "headErrorCode", c.headErrorCode());
    ArrayNode checks = o.putArray("affectedChecks");
    c.affectedChecks().forEach(a -> checks.add(affectedCheck(a)));
    return o;
  }

  private static ObjectNode affectedCheck(AffectedCheck a) {
    ObjectNode o = NODES.objectNode();
    o.put("side", a.side().name());
    o.put("checkType", a.checkType().name());
    putString(o, "scenarioId", a.scenarioId());
    o.put("status", a.status());
    putString(o, "errorCode", a.errorCode());
    return o;
  }

  private static ObjectNode finding(ClassifiedFinding f) {
    ObjectNode o = NODES.objectNode();
    o.put("classification", f.classification().name());
    putString(o, "fingerprint", f.fingerprint());
    o.put("findingType", f.findingType().name());
    o.put("componentId", f.componentId());
    o.put("stateId", f.stateId());
    putString(o, "ruleId", f.ruleId());
    putString(o, "scenarioId", f.scenarioId());
    o.put("targetMapping", f.targetMapping().name());
    putString(o, "stableTargetId", f.stableTargetId());
    putEnum(o, "side", f.side());
    if (f.occurrence() != null) {
      o.put("occurrence", f.occurrence().intValue());
    }
    putString(o, "selector", f.selector());
    o.put("baseCount", f.baseCount());
    o.put("headCount", f.headCount());
    putEnum(o, "baseImpact", f.baseImpact());
    putEnum(o, "headImpact", f.headImpact());
    putEnum(o, "impactChange", f.impactChange());
    ArrayNode baseRefs = o.putArray("baseEvidenceRefs");
    f.baseEvidenceRefs().forEach(baseRefs::add);
    ArrayNode headRefs = o.putArray("headEvidenceRefs");
    f.headEvidenceRefs().forEach(headRefs::add);
    return o;
  }

  private static void putString(ObjectNode o, String name, String value) {
    if (value != null) {
      o.put(name, value);
    }
  }

  private static void putEnum(ObjectNode o, String name, Enum<?> value) {
    if (value != null) {
      o.put(name, value.name());
    }
  }

  /** Returns a deep copy whose object keys are in ascending {@link String#compareTo} order. */
  static JsonNode sortKeys(JsonNode node) {
    if (node.isObject()) {
      List<String> names = new ArrayList<>();
      node.fieldNames().forEachRemaining(names::add);
      names.sort(String::compareTo);
      ObjectNode sorted = NODES.objectNode();
      for (String name : names) {
        sorted.set(name, sortKeys(node.get(name)));
      }
      return sorted;
    }
    if (node.isArray()) {
      ArrayNode sorted = NODES.arrayNode();
      for (Iterator<JsonNode> it = node.elements(); it.hasNext(); ) {
        sorted.add(sortKeys(it.next()));
      }
      return sorted;
    }
    return node;
  }
}
