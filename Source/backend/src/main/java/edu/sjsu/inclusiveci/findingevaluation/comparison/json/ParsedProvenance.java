package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import java.util.Objects;

/**
 * A mapped provenance sidecar: the typed fields the comparator reads, plus the complete document
 * tree, so every field the scanner writes (for example {@code configuration}, {@code
 * dependencies.installedTreeVerified}, {@code build.treeId}, {@code build.commands}, {@code
 * npmVersion}, {@code axeCoreVersionSource}, the non-evidenceRefs members of {@code
 * withheldDiagnoses}, and any field a later 1.1.0-compatible scanner adds) is preserved without
 * interpretation (Req 3.6).
 *
 * @param domain typed view
 * @param raw deep copy of the full parsed document; {@link #raw()} returns a fresh copy each call
 */
public record ParsedProvenance(Provenance domain, JsonNode raw) {
  public ParsedProvenance {
    Objects.requireNonNull(domain, "domain");
    raw = Objects.requireNonNull(raw, "raw").deepCopy();
  }

  @Override
  public JsonNode raw() {
    return raw.deepCopy();
  }
}
