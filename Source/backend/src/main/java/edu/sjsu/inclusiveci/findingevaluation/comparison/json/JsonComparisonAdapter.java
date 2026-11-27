package edu.sjsu.inclusiveci.findingevaluation.comparison.json;

import com.fasterxml.jackson.databind.JsonNode;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonEngine;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonRequest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ComparisonResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.EvidenceValidator;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ExpectedComparison;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Problem;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Provenance;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ScanResult;
import edu.sjsu.inclusiveci.findingevaluation.comparison.Side;
import edu.sjsu.inclusiveci.findingevaluation.comparison.TrustedManifest;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidatedSideEvidence;
import edu.sjsu.inclusiveci.findingevaluation.comparison.ValidationOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Adapter facade: turns trusted configuration plus untrusted BASE and HEAD documents into a {@link
 * ComparisonResult} (Req 3, 4, 14.4).
 *
 * <p><b>Trusted inputs</b> ({@link ExpectedComparison}, manifest bytes, {@link ContractSchemas}) come
 * from run registration and deployment. A {@code null} trusted argument throws {@link
 * NullPointerException}; an invalid manifest throws {@link TrustedConfigurationException} (Req
 * 3.10). Neither ever becomes {@code INVALID_INPUT}.
 *
 * <p><b>Untrusted inputs</b> ({@link SideDocuments} per side) go through this pipeline, each side in
 * full regardless of the other side's outcome:
 *
 * <ol>
 *   <li>scan result: {@link StrictJson#parse} → {@link IntegerNormalization#scanResult} → {@link
 *       SchemaConformance#check} → {@link ScanResultJsonMapper#fromTree};
 *   <li>provenance: {@link StrictJson#parse} → {@link ProvenanceJsonMapper#fromTree};
 *   <li>if both mapped: {@link EvidenceValidator#validate(Side, ScanResult, Provenance,
 *       TrustedManifest)} with the slot side.
 * </ol>
 *
 * Failure to code mapping (every problem carries the slot side; no message, payload, or library text
 * is ever copied into a problem):
 *
 * <ul>
 *   <li>absent or unparsable scan result → {@value #INPUT_UNPARSABLE} at {@code ""};
 *   <li>absent or unparsable provenance → {@value #INPUT_UNPARSABLE} at {@code /provenance};
 *   <li>integer outside the numeric limits → {@code INPUT_NUMBER_OUT_OF_LIMITS} per pointer;
 *   <li>schema non-conformance → {@code INPUT_SCHEMA_INVALID} per pointer;
 *   <li>{@link ScanResultMappingException} (a conformant tree the mapper cannot represent) → {@value
 *       #INPUT_MAPPING_INVALID} at its pointer;
 *   <li>{@link ProvenanceInvalidException} → {@code PROVENANCE_INVALID} at {@code /provenance...};
 *   <li>evidence invariants → the {@link EvidenceValidator} codes.
 * </ul>
 *
 * Any problem on either side returns {@link ComparisonResult#invalidInput} with the problems of both
 * sides, and the engine is not invoked (Req 3.9). Only when both sides are valid is {@link
 * ComparisonEngine#compare} called.
 *
 * <p>Only the exception types above are caught. Any other runtime exception during untrusted
 * processing is a programming error, so it propagates and no result (comparable or otherwise) is
 * produced.
 */
public final class JsonComparisonAdapter {

  /** Problem code for an absent or unparsable uploaded document. */
  public static final String INPUT_UNPARSABLE = "INPUT_UNPARSABLE";

  /**
   * Problem code for a schema-conformant scan result tree that the mapper cannot represent; signals
   * a gap between the schema and the mapper and is never expected for real documents.
   */
  public static final String INPUT_MAPPING_INVALID = "INPUT_MAPPING_INVALID";

  private static final String PROVENANCE_POINTER = "/provenance";

  private final ComparisonEngine engine;

  /** Adapter with the default engine. */
  public JsonComparisonAdapter() {
    this(new ComparisonEngine());
  }

  /** Adapter with the given engine (tests inject a spy to prove it is not invoked). */
  public JsonComparisonAdapter(ComparisonEngine engine) {
    this.engine = Objects.requireNonNull(engine, "engine");
  }

  /**
   * Compares one BASE/HEAD pair.
   *
   * @throws NullPointerException if a trusted argument or a {@link SideDocuments} is {@code null}
   * @throws TrustedConfigurationException if the trusted manifest is invalid
   */
  public ComparisonResult compare(
      ExpectedComparison expected,
      SideDocuments base,
      SideDocuments head,
      byte[] manifestBytes,
      ContractSchemas schemas) {
    Objects.requireNonNull(expected, "expected");
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(head, "head");
    Objects.requireNonNull(manifestBytes, "manifestBytes");
    Objects.requireNonNull(schemas, "schemas");

    TrustedManifest manifest = ManifestJsonMapper.fromBytes(manifestBytes, schemas);

    List<Problem> problems = new ArrayList<>();
    ValidatedSideEvidence baseEvidence = side(Side.BASE, base, manifest, schemas, problems);
    ValidatedSideEvidence headEvidence = side(Side.HEAD, head, manifest, schemas, problems);
    if (!problems.isEmpty()) {
      return ComparisonResult.invalidInput(expected, problems);
    }
    return engine.compare(new ComparisonRequest(expected, baseEvidence, headEvidence, manifest));
  }

  /** Processes one side fully; returns its evidence, or {@code null} after adding its problems. */
  private static ValidatedSideEvidence side(
      Side slot,
      SideDocuments docs,
      TrustedManifest manifest,
      ContractSchemas schemas,
      List<Problem> problems) {
    List<Problem> sideProblems = new ArrayList<>();
    ScanResult result = scanResult(slot, docs.result(), schemas, sideProblems);
    Provenance provenance = provenance(slot, docs.provenance(), sideProblems);
    ValidatedSideEvidence evidence = null;
    if (result != null && provenance != null) {
      ValidationOutcome outcome = EvidenceValidator.validate(slot, result, provenance, manifest);
      switch (outcome) {
        case ValidationOutcome.Valid valid -> evidence = valid.evidence();
        case ValidationOutcome.Invalid invalid -> sideProblems.addAll(invalid.problems());
      }
    }
    problems.addAll(sideProblems);
    return sideProblems.isEmpty() ? evidence : null;
  }

  private static ScanResult scanResult(
      Side slot, byte[] bytes, ContractSchemas schemas, List<Problem> problems) {
    if (bytes == null) {
      problems.add(new Problem(INPUT_UNPARSABLE, "", slot, null, null, null));
      return null;
    }
    JsonNode tree;
    try {
      tree = IntegerNormalization.scanResult(StrictJson.parse(bytes));
    } catch (UnparsableJsonException e) {
      problems.add(new Problem(INPUT_UNPARSABLE, "", slot, null, null, null));
      return null;
    } catch (NumberOutOfLimitsException e) {
      problems.addAll(e.problems(slot));
      return null;
    }
    List<Problem> schemaProblems = SchemaConformance.check(tree, schemas.scanResult(), slot);
    if (!schemaProblems.isEmpty()) {
      problems.addAll(schemaProblems);
      return null;
    }
    try {
      return ScanResultJsonMapper.fromTree(tree);
    } catch (ScanResultMappingException e) {
      problems.add(new Problem(INPUT_MAPPING_INVALID, e.pointer(), slot, null, null, null));
      return null;
    }
  }

  private static Provenance provenance(Side slot, byte[] bytes, List<Problem> problems) {
    if (bytes == null) {
      problems.add(new Problem(INPUT_UNPARSABLE, PROVENANCE_POINTER, slot, null, null, null));
      return null;
    }
    JsonNode tree;
    try {
      tree = StrictJson.parse(bytes);
    } catch (UnparsableJsonException e) {
      problems.add(new Problem(INPUT_UNPARSABLE, PROVENANCE_POINTER, slot, null, null, null));
      return null;
    }
    try {
      return ProvenanceJsonMapper.fromTree(tree, slot).domain();
    } catch (ProvenanceInvalidException e) {
      problems.add(e.problem());
      return null;
    }
  }
}
