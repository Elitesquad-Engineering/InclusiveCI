package edu.sjsu.inclusiveci.findingevaluation.policy.json;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyDecision;
import edu.sjsu.inclusiveci.findingevaluation.policy.PolicyReason;
import edu.sjsu.inclusiveci.findingevaluation.policy.ReasonSeverity;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * Canonical JSON writer for {@link PolicyDecision} (Req 1.5, 7.4, 7.5). Same rules as the
 * comparator's {@code ResultJsonWriter}:
 *
 * <ul>
 *   <li>UTF-8 bytes, no byte order mark, no insignificant whitespace, no trailing newline.
 *   <li>Object keys sorted lexicographically ({@link String#compareTo}) at every level, produced by
 *       this writer independently of record component order or Jackson defaults.
 *   <li>Field names equal the record component names in {@code design.md}; every field is written
 *       explicitly, nothing by reflection. {@code expected} uses the same field names and form as
 *       {@code ResultJsonWriter}.
 *   <li>{@code null} components are omitted; {@code reasons} is always written, empty as {@code []}.
 *   <li>Enums are written as their constant names, including {@code Impact} ({@code SERIOUS}).
 *   <li>{@code severityCounts} always has all four severities; a missing one is written as {@code 0}.
 * </ul>
 *
 * The output contains only {@link PolicyDecision} content, which by construction holds no problem
 * values, messages, selectors, help URLs, evidence references or timestamps. Stateless and
 * thread-safe.
 */
public final class PolicyDecisionJsonWriter {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
  private static final ObjectMapper MAPPER =
      new ObjectMapper().disable(SerializationFeature.INDENT_OUTPUT);

  private PolicyDecisionJsonWriter() {}

  /** Writes {@code decision} as canonical JSON bytes. */
  public static byte[] write(PolicyDecision decision) {
    Objects.requireNonNull(decision, "decision");
    JsonNode canonical = sortKeys(toTree(decision));
    try {
      return MAPPER.writeValueAsBytes(canonical);
    } catch (JsonProcessingException e) {
      // Not reachable for an in-memory tree of strings, numbers, arrays, and objects.
      throw new IllegalStateException("cannot serialize policy decision", e);
    }
  }

  private static ObjectNode toTree(PolicyDecision d) {
    ObjectNode o = NODES.objectNode();
    o.put("outcome", d.outcome().name());
    o.put("policyId", d.policyId());
    o.put("policyVersion", d.policyVersion());
    o.put("comparatorVersion", d.comparatorVersion());
    o.put("fingerprintVersion", d.fingerprintVersion());
    o.put("comparisonStatus", d.comparisonStatus().name());
    o.set("expected", expected(d.expected()));
    ArrayNode reasons = o.putArray("reasons");
    d.reasons().forEach(r -> reasons.add(reason(r)));
    ObjectNode counts = o.putObject("severityCounts");
    for (ReasonSeverity s : ReasonSeverity.values()) {
      Integer n = d.severityCounts().get(s);
      counts.put(s.name(), n == null ? 0 : n);
    }
    return o;
  }

  /** Same field names and form as {@code ResultJsonWriter}'s {@code expected} object. */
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

  private static ObjectNode reason(PolicyReason r) {
    ObjectNode o = NODES.objectNode();
    o.put("code", r.code());
    o.put("severity", r.severity().name());
    putEnum(o, "classification", r.classification());
    putEnum(o, "findingType", r.findingType());
    putString(o, "componentId", r.componentId());
    putString(o, "stateId", r.stateId());
    putString(o, "ruleId", r.ruleId());
    putString(o, "scenarioId", r.scenarioId());
    putString(o, "stableTargetId", r.stableTargetId());
    putString(o, "fingerprint", r.fingerprint());
    putEnum(o, "impact", r.impact());
    putEnum(o, "impactChange", r.impactChange());
    putString(o, "problemCode", r.problemCode());
    putString(o, "problemField", r.problemField());
    putEnum(o, "side", r.side());
    putEnum(o, "baseStatus", r.baseStatus());
    putEnum(o, "headStatus", r.headStatus());
    putString(o, "baseErrorCode", r.baseErrorCode());
    putString(o, "headErrorCode", r.headErrorCode());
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
  private static JsonNode sortKeys(JsonNode node) {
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
