package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.BaseSelection;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Browser;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Check;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.CheckType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonRef;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Environment;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExecutionError;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Finding;
import edu.sjsu.inclusiveci.findingevaluation.comparison.FindingType;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ManifestRef;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Repository;
import edu.sjsu.inclusiveci.findingevaluation.comparison.RunStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScannerRef;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetExecution;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetMapping;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TargetStatus;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Toolchain;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Lossless mapping between a scan result tree (contract schema {@code 2.0.0}) and {@link ScanResult}
 * (Req 3.2 to 3.4).
 *
 * <p>Input pipeline: {@link StrictJson#parse}, then {@link IntegerNormalization#scanResult} (which
 * makes schema {@code minimum} and {@code maximum} exact on integer fields and rejects numbers
 * outside the limits with {@value IntegerNormalization#INPUT_NUMBER_OUT_OF_LIMITS}), then schema
 * conformance, then {@link #fromTree}.
 *
 * <p>{@link #fromTree} expects schema conformance to have passed. It still checks every shape it
 * reads and throws {@link ScanResultMappingException} naming the JSON Pointer for a missing required
 * member, a wrong JSON type (including JSON {@code null}), an unknown member, an unknown enum spelling,
 * or a non-integral or out-of-range integer, so no member is ever silently dropped or defaulted.
 * Integer members follow {@link JsonIntegers}: integral literals such as {@code 1.0} or {@code 1e0}
 * are accepted exactly.
 *
 * <p>Optional members map to {@code null} when absent and are omitted by {@link #toTree} when
 * {@code null}. Array order is preserved. Timestamps stay the original strings. Integers are written
 * as Jackson int nodes when they fit in an {@code int}, otherwise as long nodes, matching what the
 * parser produces for integer literals. So {@code fromTree(toTree(x))} equals {@code x} for every
 * record, and {@code toTree(fromTree(tree))} equals {@code tree} when every integer member is an
 * integer literal; an integral non-integer literal such as {@code 1.0} is normalized to {@code 1}.
 */
public final class ScanResultJsonMapper {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private ScanResultJsonMapper() {}

  // ---------------------------------------------------------------- fromTree

  /**
   * Maps a schema-conformant scan result tree to the domain record.
   *
   * @throws ScanResultMappingException if the tree has a shape the record cannot represent
   */
  public static ScanResult fromTree(JsonNode tree) {
    Objects.requireNonNull(tree, "tree");
    Obj root = Obj.of(tree, "");
    ScanResult result =
        new ScanResult(
            root.requiredString("schemaVersion"),
            root.requiredString("runId"),
            root.requiredInt("attempt"),
            root.requiredObject("repository", ScanResultJsonMapper::repository),
            root.requiredInt("pullRequestNumber"),
            root.requiredEnum("side", Side.class),
            root.requiredString("commitSha"),
            root.requiredObject("comparison", ScanResultJsonMapper::comparison),
            root.requiredObject("scanner", ScanResultJsonMapper::scanner),
            root.requiredObject("manifest", ScanResultJsonMapper::manifest),
            root.requiredString("configurationHash"),
            root.requiredObject("toolchain", ScanResultJsonMapper::toolchain),
            root.requiredObject("environment", ScanResultJsonMapper::environment),
            root.requiredString("startedAt"),
            root.requiredString("completedAt"),
            root.requiredEnum("runStatus", RunStatus.class),
            root.requiredArray("targets", ScanResultJsonMapper::target),
            root.requiredArray("findings", ScanResultJsonMapper::finding));
    root.rejectUnknown();
    return result;
  }

  private static Repository repository(Obj o) {
    return o.done(new Repository(o.requiredLong("id"), o.requiredString("fullName")));
  }

  private static ComparisonRef comparison(Obj o) {
    return o.done(
        new ComparisonRef(
            o.requiredEnum("baseSelection", BaseSelection.class),
            o.requiredString("baseSha"),
            o.requiredString("headSha")));
  }

  private static ScannerRef scanner(Obj o) {
    return o.done(
        new ScannerRef(
            o.requiredString("name"), o.requiredString("version"), o.requiredString("revision")));
  }

  private static ManifestRef manifest(Obj o) {
    return o.done(
        new ManifestRef(
            o.requiredString("manifestId"),
            o.requiredString("manifestVersion"),
            o.requiredString("sha256")));
  }

  private static Toolchain toolchain(Obj o) {
    return o.done(
        new Toolchain(
            o.requiredString("node"),
            o.requiredString("playwright"),
            o.requiredString("axeCore"),
            o.requiredObject("browser", ScanResultJsonMapper::browser),
            o.requiredString("lockfileSha256"),
            o.requiredBoolean("executableOverride")));
  }

  private static Browser browser(Obj o) {
    return o.done(new Browser(o.requiredString("name"), o.requiredString("version")));
  }

  private static Environment environment(Obj o) {
    int[] viewport =
        o.requiredObject(
            "viewport",
            v -> v.done(new int[] {v.requiredInt("width"), v.requiredInt("height")}));
    return o.done(new Environment(viewport[0], viewport[1], o.requiredString("locale")));
  }

  private static TargetExecution target(Obj o) {
    return o.done(
        new TargetExecution(
            o.requiredString("componentId"),
            o.requiredString("stateId"),
            o.requiredEnum("status", TargetStatus.class),
            o.optionalObject("error", ScanResultJsonMapper::error),
            o.optionalString("startedAt"),
            o.optionalString("completedAt"),
            o.requiredArray("checks", ScanResultJsonMapper::check)));
  }

  private static Check check(Obj o) {
    return o.done(
        new Check(
            o.requiredEnum("checkType", CheckType.class),
            o.optionalString("scenarioId"),
            o.requiredEnum("status", CheckStatus.class),
            o.optionalObject("error", ScanResultJsonMapper::error)));
  }

  private static ExecutionError error(Obj o) {
    return o.done(new ExecutionError(o.requiredString("code"), o.requiredString("message")));
  }

  private static Finding finding(Obj o) {
    return o.done(
        new Finding(
            o.requiredEnum("findingType", FindingType.class),
            o.requiredString("componentId"),
            o.requiredString("stateId"),
            o.optionalString("ruleId"),
            o.optionalString("scenarioId"),
            o.requiredEnum("targetMapping", TargetMapping.class),
            o.optionalString("stableTargetId"),
            o.requiredInt("occurrence"),
            o.requiredImpact("impact"),
            o.requiredString("message"),
            o.optionalString("helpUrl"),
            o.optionalString("selector"),
            o.optionalString("expected"),
            o.optionalString("observed"),
            o.requiredStringArray("evidenceRefs")));
  }

  // ---------------------------------------------------------------- toTree

  /** Maps the domain record to a scan result tree; {@code null} optional components are omitted. */
  public static ObjectNode toTree(ScanResult r) {
    Objects.requireNonNull(r, "result");
    ObjectNode n = NODES.objectNode();
    n.put("schemaVersion", r.schemaVersion());
    n.put("runId", r.runId());
    n.set("attempt", integer(r.attempt()));
    ObjectNode repository = n.putObject("repository");
    repository.set("id", integer(r.repository().id()));
    repository.put("fullName", r.repository().fullName());
    n.set("pullRequestNumber", integer(r.pullRequestNumber()));
    n.put("side", r.side().name());
    n.put("commitSha", r.commitSha());
    ObjectNode comparison = n.putObject("comparison");
    comparison.put("baseSelection", r.comparison().baseSelection().name());
    comparison.put("baseSha", r.comparison().baseSha());
    comparison.put("headSha", r.comparison().headSha());
    ObjectNode scanner = n.putObject("scanner");
    scanner.put("name", r.scanner().name());
    scanner.put("version", r.scanner().version());
    scanner.put("revision", r.scanner().revision());
    ObjectNode manifest = n.putObject("manifest");
    manifest.put("manifestId", r.manifest().manifestId());
    manifest.put("manifestVersion", r.manifest().manifestVersion());
    manifest.put("sha256", r.manifest().sha256());
    n.put("configurationHash", r.configurationHash());
    ObjectNode toolchain = n.putObject("toolchain");
    toolchain.put("node", r.toolchain().node());
    toolchain.put("playwright", r.toolchain().playwright());
    toolchain.put("axeCore", r.toolchain().axeCore());
    ObjectNode browser = toolchain.putObject("browser");
    browser.put("name", r.toolchain().browser().name());
    browser.put("version", r.toolchain().browser().version());
    toolchain.put("lockfileSha256", r.toolchain().lockfileSha256());
    toolchain.put("executableOverride", r.toolchain().executableOverride());
    ObjectNode environment = n.putObject("environment");
    ObjectNode viewport = environment.putObject("viewport");
    viewport.set("width", integer(r.environment().viewportWidth()));
    viewport.set("height", integer(r.environment().viewportHeight()));
    environment.put("locale", r.environment().locale());
    n.put("startedAt", r.startedAt());
    n.put("completedAt", r.completedAt());
    n.put("runStatus", r.runStatus().name());
    ArrayNode targets = n.putArray("targets");
    for (TargetExecution t : r.targets()) {
      targets.add(target(t));
    }
    ArrayNode findings = n.putArray("findings");
    for (Finding f : r.findings()) {
      findings.add(finding(f));
    }
    return n;
  }

  private static ObjectNode target(TargetExecution t) {
    ObjectNode n = NODES.objectNode();
    n.put("componentId", t.componentId());
    n.put("stateId", t.stateId());
    n.put("status", t.status().name());
    putError(n, t.error());
    putOptional(n, "startedAt", t.startedAt());
    putOptional(n, "completedAt", t.completedAt());
    ArrayNode checks = n.putArray("checks");
    for (Check c : t.checks()) {
      ObjectNode cn = checks.addObject();
      cn.put("checkType", c.checkType().name());
      putOptional(cn, "scenarioId", c.scenarioId());
      cn.put("status", c.status().name());
      putError(cn, c.error());
    }
    return n;
  }

  private static ObjectNode finding(Finding f) {
    ObjectNode n = NODES.objectNode();
    n.put("findingType", f.findingType().name());
    n.put("componentId", f.componentId());
    n.put("stateId", f.stateId());
    putOptional(n, "ruleId", f.ruleId());
    putOptional(n, "scenarioId", f.scenarioId());
    n.put("targetMapping", f.targetMapping().name());
    putOptional(n, "stableTargetId", f.stableTargetId());
    n.set("occurrence", integer(f.occurrence()));
    n.put("impact", f.impact().jsonValue());
    n.put("message", f.message());
    putOptional(n, "helpUrl", f.helpUrl());
    putOptional(n, "selector", f.selector());
    putOptional(n, "expected", f.expected());
    putOptional(n, "observed", f.observed());
    ArrayNode refs = n.putArray("evidenceRefs");
    for (String ref : f.evidenceRefs()) {
      refs.add(ref);
    }
    return n;
  }

  private static void putError(ObjectNode n, ExecutionError e) {
    if (e != null) {
      ObjectNode en = n.putObject("error");
      en.put("code", e.code());
      en.put("message", e.message());
    }
  }

  private static void putOptional(ObjectNode n, String name, String value) {
    if (value != null) {
      n.put(name, value);
    }
  }

  /** Canonical integer node ({@link JsonIntegers#node}). */
  private static JsonNode integer(long value) {
    return JsonIntegers.node(value);
  }

  // ---------------------------------------------------------------- reading helper

  /** One JSON object being read; tracks consumed members so unknown members are rejected. */
  private static final class Obj {
    private final JsonNode node;
    private final String pointer;
    private final Set<String> consumed = new HashSet<>();

    private Obj(JsonNode node, String pointer) {
      this.node = node;
      this.pointer = pointer;
    }

    static Obj of(JsonNode node, String pointer) {
      if (node == null || !node.isObject()) {
        throw new ScanResultMappingException(pointer, "expected an object");
      }
      return new Obj(node, pointer);
    }

    private String at(String name) {
      return pointer + "/" + escape(name);
    }

    private JsonNode required(String name) {
      consumed.add(name);
      JsonNode value = node.get(name);
      if (value == null) {
        throw new ScanResultMappingException(at(name), "missing required member");
      }
      return value;
    }

    private JsonNode optional(String name) {
      consumed.add(name);
      return node.get(name);
    }

    String requiredString(String name) {
      return string(required(name), at(name));
    }

    String optionalString(String name) {
      JsonNode value = optional(name);
      return value == null ? null : string(value, at(name));
    }

    boolean requiredBoolean(String name) {
      JsonNode value = required(name);
      if (!value.isBoolean()) {
        throw new ScanResultMappingException(at(name), "expected a boolean");
      }
      return value.booleanValue();
    }

    int requiredInt(String name) {
      Integer value = JsonIntegers.toInt(required(name));
      if (value == null) {
        throw new ScanResultMappingException(at(name), "expected an integer in int range");
      }
      return value;
    }

    long requiredLong(String name) {
      Long value = JsonIntegers.toLong(required(name));
      if (value == null) {
        throw new ScanResultMappingException(at(name), "expected an integer in long range");
      }
      return value;
    }

    <E extends Enum<E>> E requiredEnum(String name, Class<E> type) {
      String value = requiredString(name);
      for (E constant : type.getEnumConstants()) {
        if (constant.name().equals(value)) {
          return constant;
        }
      }
      throw new ScanResultMappingException(at(name), "unknown " + type.getSimpleName() + " value");
    }

    Impact requiredImpact(String name) {
      String value = requiredString(name);
      try {
        return Impact.fromJsonValue(value);
      } catch (IllegalArgumentException e) {
        throw new ScanResultMappingException(at(name), "unknown Impact value");
      }
    }

    <T> T requiredObject(String name, java.util.function.Function<Obj, T> reader) {
      return reader.apply(Obj.of(required(name), at(name)));
    }

    <T> T optionalObject(String name, java.util.function.Function<Obj, T> reader) {
      JsonNode value = optional(name);
      return value == null ? null : reader.apply(Obj.of(value, at(name)));
    }

    <T> List<T> requiredArray(String name, java.util.function.Function<Obj, T> reader) {
      return array(name, (element, elementPointer) -> reader.apply(Obj.of(element, elementPointer)));
    }

    List<String> requiredStringArray(String name) {
      return array(name, ScanResultJsonMapper.Obj::string);
    }

    private <T> List<T> array(String name, BiFunction<JsonNode, String, T> reader) {
      JsonNode value = required(name);
      String arrayPointer = at(name);
      if (!value.isArray()) {
        throw new ScanResultMappingException(arrayPointer, "expected an array");
      }
      List<T> items = new ArrayList<>(value.size());
      for (int i = 0; i < value.size(); i++) {
        items.add(reader.apply(value.get(i), arrayPointer + "/" + i));
      }
      return items;
    }

    /** Rejects members not consumed, then returns {@code mapped}. */
    <T> T done(T mapped) {
      rejectUnknown();
      return mapped;
    }

    void rejectUnknown() {
      Iterator<String> names = node.fieldNames();
      while (names.hasNext()) {
        String name = names.next();
        if (!consumed.contains(name)) {
          throw new ScanResultMappingException(at(name), "unknown member");
        }
      }
    }

    private static String string(JsonNode value, String pointer) {
      if (!value.isTextual()) {
        throw new ScanResultMappingException(pointer, "expected a string");
      }
      return value.textValue();
    }

    /** RFC 6901 escaping of one reference token. */
    private static String escape(String token) {
      return token.replace("~", "~0").replace("/", "~1");
    }
  }
}
