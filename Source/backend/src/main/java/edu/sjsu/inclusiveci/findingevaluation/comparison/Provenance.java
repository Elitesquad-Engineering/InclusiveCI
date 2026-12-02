package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * Provenance sidecar {@code 1.1.0}: only the fields the comparator reads. All other fields are kept
 * uninterpreted by the JSON adapter. Provenance is self-reported: it is checked for canonical
 * consistency, which does not prove authentic execution or authenticate the uploader (open decision
 * 10.2).
 *
 * @param dependenciesLockfileSha256 nullable; {@code dependencies.lockfileSha256} when present
 * @param evidenceFiles order as in the document
 * @param evidenceDigests order as in the document (sorted order is a validity rule, Req 4.20)
 */
public record Provenance(
    String provenanceVersion,
    String mode,
    List<String> relaxedCanonicalPreconditions,
    ProvenanceScanner scanner,
    String dependenciesLockfileSha256,
    BuildProvenance build,
    String configurationHash,
    List<WithheldDiagnosis> withheldDiagnoses,
    List<String> evidenceFiles,
    List<EvidenceDigest> evidenceDigests) {

  public Provenance {
    Objects.requireNonNull(provenanceVersion, "provenanceVersion");
    Objects.requireNonNull(mode, "mode");
    relaxedCanonicalPreconditions =
        List.copyOf(
            Objects.requireNonNull(relaxedCanonicalPreconditions, "relaxedCanonicalPreconditions"));
    Objects.requireNonNull(scanner, "scanner");
    Objects.requireNonNull(build, "build");
    Objects.requireNonNull(configurationHash, "configurationHash");
    withheldDiagnoses = List.copyOf(Objects.requireNonNull(withheldDiagnoses, "withheldDiagnoses"));
    evidenceFiles = List.copyOf(Objects.requireNonNull(evidenceFiles, "evidenceFiles"));
    evidenceDigests = List.copyOf(Objects.requireNonNull(evidenceDigests, "evidenceDigests"));
  }
}
