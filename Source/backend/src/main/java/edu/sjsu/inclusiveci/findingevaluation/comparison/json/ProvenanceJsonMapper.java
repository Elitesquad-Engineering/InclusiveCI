package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.BuildProvenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceDigest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ProvenanceScanner;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.WithheldDiagnosis;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * Maps a provenance sidecar ({@code provenanceVersion} {@code 1.1.0}, written by {@code
 * Source/scanner/src/provenance.ts}) to {@link ParsedProvenance} (Req 3.6, 3.7).
 *
 * <p>Provenance has no contract JSON schema, so the required fields and their types are checked by
 * hand. Field handling:
 *
 * <ul>
 *   <li><b>Typed and required</b> (missing, JSON {@code null}, or wrong type throws {@link
 *       ProvenanceInvalidException} with the JSON Pointer): {@code provenanceVersion} (must equal
 *       {@code 1.1.0}), {@code mode}, {@code relaxedCanonicalPreconditions} (string array), {@code
 *       scanner} ({@code name}, {@code version}, {@code revision}, {@code trustedTreeClean}, {@code
 *       trustedTreeProblems}), {@code dependencies} (object), {@code build} ({@code kind}, {@code
 *       commitSha}, {@code applicationPath}; plus {@code distTreeHashBefore} and {@code
 *       distTreeHashAfter} when {@code kind} is {@code scanner-build}), {@code configurationHash},
 *       {@code withheldDiagnoses} (array of objects, each with an {@code evidenceRefs} string
 *       array), {@code evidenceFiles} (string array), {@code evidenceDigests} (array of objects with
 *       {@code path} and {@code sha256} strings).
 *   <li><b>Typed and optional</b>: {@code dependencies.lockfileSha256} (string when present, Req
 *       7.7); {@code build.distTreeHashBefore} and {@code build.distTreeHashAfter} for kinds other
 *       than {@code scanner-build} (string when present; the scanner writes {@code distTreeHash}
 *       {@code unverified} instead).
 *   <li><b>Preserved, not interpreted</b>: every other member at any level, for example {@code
 *       configuration}, {@code npmVersion}, {@code axeCoreVersionSource}, {@code
 *       dependencies.installedTreeVerified}, {@code dependencies.requirement}, {@code build.treeId},
 *       {@code build.commands}, {@code build.distTreeHash}, and the identity members of {@code
 *       withheldDiagnoses}. They stay in {@link ParsedProvenance#raw()} and are never rejected, so
 *       legitimate scanner fields are not lost.
 * </ul>
 *
 * Values are not checked for format or canonical content here: {@code mode}, {@code build.kind},
 * hashes, and evidence metadata consistency are judged later by the compatibility checks (Req 7)
 * and the evidence validator (Req 4.18 to 4.21), so they can be reported as problems.
 */
public final class ProvenanceJsonMapper {

  /** The only supported provenance version. */
  public static final String SUPPORTED_VERSION = "1.1.0";

  private static final String SCANNER_BUILD = "scanner-build";

  private ProvenanceJsonMapper() {}

  /**
   * Maps a parsed provenance document of the given side.
   *
   * @throws ProvenanceInvalidException on another version or a missing or mistyped required field
   */
  public static ParsedProvenance fromTree(JsonNode tree, Side side) {
    Objects.requireNonNull(tree, "tree");
    Objects.requireNonNull(side, "side");
    Reader r = new Reader(side);
    JsonNode root = r.object(tree, "");

    String version = r.requiredString(root, "", "provenanceVersion");
    if (!SUPPORTED_VERSION.equals(version)) {
      throw new ProvenanceInvalidException(
          side, "/provenanceVersion", "unsupported provenanceVersion (expected 1.1.0)");
    }
    String mode = r.requiredString(root, "", "mode");
    List<String> relaxed = r.requiredStringArray(root, "", "relaxedCanonicalPreconditions");
    ProvenanceScanner scanner = scanner(r, r.requiredObject(root, "", "scanner"));
    JsonNode dependencies = r.requiredObject(root, "", "dependencies");
    String lockfile = r.optionalString(dependencies, "/dependencies", "lockfileSha256");
    BuildProvenance build = build(r, r.requiredObject(root, "", "build"));
    String configurationHash = r.requiredString(root, "", "configurationHash");
    List<WithheldDiagnosis> withheld =
        r.requiredArray(
            root,
            "",
            "withheldDiagnoses",
            (node, pointer) ->
                new WithheldDiagnosis(
                    r.requiredStringArray(r.object(node, pointer), pointer, "evidenceRefs")));
    List<String> evidenceFiles = r.requiredStringArray(root, "", "evidenceFiles");
    List<EvidenceDigest> evidenceDigests =
        r.requiredArray(
            root,
            "",
            "evidenceDigests",
            (node, pointer) -> {
              JsonNode digest = r.object(node, pointer);
              return new EvidenceDigest(
                  r.requiredString(digest, pointer, "path"),
                  r.requiredString(digest, pointer, "sha256"));
            });

    Provenance domain =
        new Provenance(
            version,
            mode,
            relaxed,
            scanner,
            lockfile,
            build,
            configurationHash,
            withheld,
            evidenceFiles,
            evidenceDigests);
    return new ParsedProvenance(domain, tree);
  }

  private static ProvenanceScanner scanner(Reader r, JsonNode node) {
    String p = "/scanner";
    return new ProvenanceScanner(
        r.requiredString(node, p, "name"),
        r.requiredString(node, p, "version"),
        r.requiredString(node, p, "revision"),
        r.requiredBoolean(node, p, "trustedTreeClean"),
        r.requiredStringArray(node, p, "trustedTreeProblems"));
  }

  private static BuildProvenance build(Reader r, JsonNode node) {
    String p = "/build";
    String kind = r.requiredString(node, p, "kind");
    String commitSha = r.requiredString(node, p, "commitSha");
    String applicationPath = r.requiredString(node, p, "applicationPath");
    boolean scannerBuild = SCANNER_BUILD.equals(kind);
    String before =
        scannerBuild
            ? r.requiredString(node, p, "distTreeHashBefore")
            : r.optionalString(node, p, "distTreeHashBefore");
    String after =
        scannerBuild
            ? r.requiredString(node, p, "distTreeHashAfter")
            : r.optionalString(node, p, "distTreeHashAfter");
    return new BuildProvenance(kind, commitSha, applicationPath, before, after);
  }

  /** Shape checks with JSON Pointers; unknown members are ignored (they stay in the raw tree). */
  private record Reader(Side side) {

    JsonNode object(JsonNode node, String pointer) {
      if (node == null || !node.isObject()) {
        throw fail(pointer, "expected an object");
      }
      return node;
    }

    private JsonNode required(JsonNode parent, String parentPointer, String name) {
      JsonNode value = parent.get(name);
      if (value == null) {
        throw fail(at(parentPointer, name), "missing required field");
      }
      return value;
    }

    String requiredString(JsonNode parent, String parentPointer, String name) {
      return string(required(parent, parentPointer, name), at(parentPointer, name));
    }

    String optionalString(JsonNode parent, String parentPointer, String name) {
      JsonNode value = parent.get(name);
      return value == null ? null : string(value, at(parentPointer, name));
    }

    boolean requiredBoolean(JsonNode parent, String parentPointer, String name) {
      JsonNode value = required(parent, parentPointer, name);
      if (!value.isBoolean()) {
        throw fail(at(parentPointer, name), "expected a boolean");
      }
      return value.booleanValue();
    }

    JsonNode requiredObject(JsonNode parent, String parentPointer, String name) {
      return object(required(parent, parentPointer, name), at(parentPointer, name));
    }

    List<String> requiredStringArray(JsonNode parent, String parentPointer, String name) {
      return requiredArray(parent, parentPointer, name, this::string);
    }

    <T> List<T> requiredArray(
        JsonNode parent,
        String parentPointer,
        String name,
        BiFunction<JsonNode, String, T> element) {
      String pointer = at(parentPointer, name);
      JsonNode value = required(parent, parentPointer, name);
      if (!value.isArray()) {
        throw fail(pointer, "expected an array");
      }
      List<T> items = new ArrayList<>(value.size());
      for (int i = 0; i < value.size(); i++) {
        items.add(element.apply(value.get(i), pointer + "/" + i));
      }
      return items;
    }

    private String string(JsonNode value, String pointer) {
      if (!value.isTextual()) {
        throw fail(pointer, "expected a string");
      }
      return value.textValue();
    }

    private ProvenanceInvalidException fail(String pointer, String reason) {
      return new ProvenanceInvalidException(side, pointer, reason);
    }

    /** Appends one RFC 6901-escaped reference token. */
    private static String at(String parentPointer, String name) {
      return parentPointer + "/" + name.replace("~", "~0").replace("/", "~1");
    }
  }
}
