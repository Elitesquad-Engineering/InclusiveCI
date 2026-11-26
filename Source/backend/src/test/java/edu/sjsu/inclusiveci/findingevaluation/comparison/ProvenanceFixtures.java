package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeSet;

/**
 * Test helper that builds synthetic canonical provenance (1.1.0) consistent with a scan result
 * (design Testing Strategy, Req 17.2). The contract examples have no provenance sidecar, so tests
 * use these fixtures instead.
 *
 * <p>Canonical provenance for a result {@code r}:
 *
 * <ul>
 *   <li>{@code mode} {@code canonical}, {@code relaxedCanonicalPreconditions} empty;
 *   <li>{@code scanner} name, version, revision from {@code r.scanner()}, {@code trustedTreeClean}
 *       true, no tree problems;
 *   <li>{@code build.kind} {@code scanner-build}, {@code build.commitSha} = {@code r.commitSha()},
 *       {@code applicationPath} {@value #APPLICATION_PATH}, {@code distTreeHashBefore} = {@code
 *       distTreeHashAfter} = {@link #syntheticSha256}{@code ("dist:" + commitSha)};
 *   <li>{@code configurationHash} = {@code r.configurationHash()}, {@code
 *       dependencies.lockfileSha256} = {@code r.toolchain().lockfileSha256()};
 *   <li>{@code withheldDiagnoses} empty;
 *   <li>{@code evidenceFiles} = sorted, de-duplicated union of every finding's {@code
 *       evidenceRefs};
 *   <li>{@code evidenceDigests} = the same paths in the same order, each with digest {@link
 *       #syntheticSha256}{@code (path)}.
 * </ul>
 *
 * <p><b>Digest convention.</b> Synthetic digests are the lowercase hex sha256 of the UTF-8 bytes
 * of the given string (for evidence, the path itself). They are deterministic and match {@code
 * ^[0-9a-f]{64}$}; they are not digests of real evidence bytes, which the comparator never sees
 * (Req 4.22).
 *
 * <p>The {@code with*} mutators return a copy with one component replaced, for tests that break a
 * single provenance property on purpose.
 */
public final class ProvenanceFixtures {

  public static final String PROVENANCE_VERSION = "1.1.0";
  public static final String APPLICATION_PATH = "Source/examples/component-harness";

  private ProvenanceFixtures() {}

  /** Canonical provenance consistent with {@code result}; see the class comment. */
  public static Provenance canonicalFor(ScanResult result) {
    TreeSet<String> files = new TreeSet<>();
    for (Finding f : result.findings()) {
      files.addAll(f.evidenceRefs());
    }
    List<String> evidenceFiles = List.copyOf(files);
    String distHash = syntheticSha256("dist:" + result.commitSha());
    return new Provenance(
        PROVENANCE_VERSION,
        "canonical",
        List.of(),
        new ProvenanceScanner(
            result.scanner().name(),
            result.scanner().version(),
            result.scanner().revision(),
            true,
            List.of()),
        result.toolchain().lockfileSha256(),
        new BuildProvenance(
            "scanner-build", result.commitSha(), APPLICATION_PATH, distHash, distHash),
        result.configurationHash(),
        List.of(),
        evidenceFiles,
        digestsFor(evidenceFiles));
  }

  /** One {@link EvidenceDigest} per path, in the given order, using {@link #syntheticSha256}. */
  public static List<EvidenceDigest> digestsFor(List<String> paths) {
    return paths.stream().map(p -> new EvidenceDigest(p, syntheticSha256(p))).toList();
  }

  /** Lowercase hex sha256 of the UTF-8 bytes of {@code value}. */
  public static String syntheticSha256(String value) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static Provenance withMode(Provenance p, String mode) {
    return new Provenance(
        p.provenanceVersion(), mode, p.relaxedCanonicalPreconditions(), p.scanner(),
        p.dependenciesLockfileSha256(), p.build(), p.configurationHash(), p.withheldDiagnoses(),
        p.evidenceFiles(), p.evidenceDigests());
  }

  public static Provenance withRelaxedPreconditions(Provenance p, List<String> relaxed) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), relaxed, p.scanner(), p.dependenciesLockfileSha256(),
        p.build(), p.configurationHash(), p.withheldDiagnoses(), p.evidenceFiles(),
        p.evidenceDigests());
  }

  public static Provenance withScanner(Provenance p, ProvenanceScanner scanner) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), scanner,
        p.dependenciesLockfileSha256(), p.build(), p.configurationHash(), p.withheldDiagnoses(),
        p.evidenceFiles(), p.evidenceDigests());
  }

  /** Copy with {@code scanner.trustedTreeClean} replaced. */
  public static Provenance withTrustedTreeClean(Provenance p, boolean clean) {
    ProvenanceScanner s = p.scanner();
    return withScanner(
        p,
        new ProvenanceScanner(s.name(), s.version(), s.revision(), clean, s.trustedTreeProblems()));
  }

  /** Copy with {@code scanner.revision} replaced. */
  public static Provenance withScannerRevision(Provenance p, String revision) {
    ProvenanceScanner s = p.scanner();
    return withScanner(
        p,
        new ProvenanceScanner(
            s.name(), s.version(), revision, s.trustedTreeClean(), s.trustedTreeProblems()));
  }

  /** Copy with {@code dependencies.lockfileSha256} replaced ({@code null} means absent). */
  public static Provenance withDependenciesLockfile(Provenance p, String lockfileSha256) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), p.scanner(),
        lockfileSha256, p.build(), p.configurationHash(), p.withheldDiagnoses(),
        p.evidenceFiles(), p.evidenceDigests());
  }

  public static Provenance withBuild(Provenance p, BuildProvenance build) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), p.scanner(),
        p.dependenciesLockfileSha256(), build, p.configurationHash(), p.withheldDiagnoses(),
        p.evidenceFiles(), p.evidenceDigests());
  }

  public static Provenance withConfigurationHash(Provenance p, String configurationHash) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), p.scanner(),
        p.dependenciesLockfileSha256(), p.build(), configurationHash, p.withheldDiagnoses(),
        p.evidenceFiles(), p.evidenceDigests());
  }

  public static Provenance withWithheldDiagnoses(Provenance p, List<WithheldDiagnosis> withheld) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), p.scanner(),
        p.dependenciesLockfileSha256(), p.build(), p.configurationHash(), withheld,
        p.evidenceFiles(), p.evidenceDigests());
  }

  /** Copy with {@code evidenceFiles} replaced; {@code evidenceDigests} is left unchanged. */
  public static Provenance withEvidenceFiles(Provenance p, List<String> evidenceFiles) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), p.scanner(),
        p.dependenciesLockfileSha256(), p.build(), p.configurationHash(), p.withheldDiagnoses(),
        evidenceFiles, p.evidenceDigests());
  }

  /** Copy with {@code evidenceDigests} replaced; {@code evidenceFiles} is left unchanged. */
  public static Provenance withEvidenceDigests(Provenance p, List<EvidenceDigest> digests) {
    return new Provenance(
        p.provenanceVersion(), p.mode(), p.relaxedCanonicalPreconditions(), p.scanner(),
        p.dependenciesLockfileSha256(), p.build(), p.configurationHash(), p.withheldDiagnoses(),
        p.evidenceFiles(), digests);
  }
}
