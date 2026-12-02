package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pair compatibility checks (Req 5, 6, 7): BASE and HEAD must belong to the registered run, use the
 * trusted manifest, configuration, scanner, toolchain, and environment, and report canonical
 * provenance. Pure; every applicable problem is collected (no fail-fast). An empty list means the
 * pair is compatible.
 *
 * <p>Problem shape:
 *
 * <ul>
 *   <li>Cross-side fields (compared across sides and, where the design names one, against a
 *       reference such as {@link ExpectedComparison} or the {@link TrustedManifest}): {@code side}
 *       absent, {@code baseValue} and {@code headValue} the reported values, {@code expectedValue}
 *       the reference (absent when the field is compared across sides only). One problem per
 *       differing field and reference.
 *   <li>Per-side fields: {@code side} set, the observed value in {@code baseValue} (BASE) or {@code
 *       headValue} (HEAD), and the required value in {@code expectedValue}.
 * </ul>
 *
 * <p>{@code field} is a JSON Pointer into the scan result (for example {@code
 * /toolchain/browser/version}) or, prefixed with {@code /provenance}, into the provenance sidecar.
 * Problems are sorted with {@link EvidenceValidator#PROBLEM_ORDER} and de-duplicated.
 *
 * <p>Not compared: run and target timestamps (Req 5.5) and {@code repository.fullName}
 * (informational). Provenance is self-reported; these checks establish canonical consistency only
 * and neither prove authentic execution nor authenticate the uploader (Req 7.8, open decision
 * 10.2).
 */
final class CompatibilityChecker {

  static final String SIDE_MISMATCH = "SIDE_MISMATCH";
  static final String RUN_ID_MISMATCH = "RUN_ID_MISMATCH";
  static final String ATTEMPT_MISMATCH = "ATTEMPT_MISMATCH";
  static final String REPOSITORY_MISMATCH = "REPOSITORY_MISMATCH";
  static final String PULL_REQUEST_MISMATCH = "PULL_REQUEST_MISMATCH";
  static final String COMPARISON_MISMATCH = "COMPARISON_MISMATCH";
  static final String COMMIT_SHA_MISMATCH = "COMMIT_SHA_MISMATCH";
  static final String MANIFEST_MISMATCH = "MANIFEST_MISMATCH";
  static final String CONFIGURATION_HASH_MISMATCH = "CONFIGURATION_HASH_MISMATCH";
  static final String SCANNER_MISMATCH = "SCANNER_MISMATCH";
  static final String TOOLCHAIN_MISMATCH = "TOOLCHAIN_MISMATCH";
  static final String EXECUTABLE_OVERRIDE = "EXECUTABLE_OVERRIDE";
  static final String ENVIRONMENT_MISMATCH = "ENVIRONMENT_MISMATCH";
  static final String PROVENANCE_NOT_CANONICAL = "PROVENANCE_NOT_CANONICAL";
  static final String PROVENANCE_RELAXED_PRECONDITIONS = "PROVENANCE_RELAXED_PRECONDITIONS";
  static final String PROVENANCE_TREE_DIRTY = "PROVENANCE_TREE_DIRTY";
  static final String PROVENANCE_BUILD_UNVERIFIED = "PROVENANCE_BUILD_UNVERIFIED";
  static final String PROVENANCE_BUILD_COMMIT_MISMATCH = "PROVENANCE_BUILD_COMMIT_MISMATCH";
  static final String PROVENANCE_DIST_CHANGED = "PROVENANCE_DIST_CHANGED";
  static final String PROVENANCE_LOCKFILE_MISMATCH = "PROVENANCE_LOCKFILE_MISMATCH";

  static final String CANONICAL_MODE = "canonical";
  static final String SCANNER_BUILD = "scanner-build";

  private CompatibilityChecker() {}

  static List<Problem> check(
      ExpectedComparison expected,
      ValidatedSideEvidence base,
      ValidatedSideEvidence head,
      TrustedManifest manifest) {
    Objects.requireNonNull(expected, "expected");
    Objects.requireNonNull(base, "base");
    Objects.requireNonNull(head, "head");
    Objects.requireNonNull(manifest, "manifest");
    Collector c = new Collector();
    ScanResult b = base.result();
    ScanResult h = head.result();

    // Req 5.1: the BASE slot holds a BASE result and the HEAD slot a HEAD result.
    c.perSide(SIDE_MISMATCH, "/side", Side.BASE, b.side().name(), Side.BASE.name());
    c.perSide(SIDE_MISMATCH, "/side", Side.HEAD, h.side().name(), Side.HEAD.name());

    // Req 5.2: run identity, across sides and against the registered run.
    c.across(RUN_ID_MISMATCH, "/runId", b.runId(), h.runId(), expected.runId());
    c.across(ATTEMPT_MISMATCH, "/attempt", str(b.attempt()), str(h.attempt()),
        str(expected.attempt()));
    c.across(REPOSITORY_MISMATCH, "/repository/id", str(b.repository().id()),
        str(h.repository().id()), str(expected.repositoryId()));
    c.across(PULL_REQUEST_MISMATCH, "/pullRequestNumber", str(b.pullRequestNumber()),
        str(h.pullRequestNumber()), str(expected.pullRequestNumber()));
    c.across(COMPARISON_MISMATCH, "/comparison/baseSelection",
        b.comparison().baseSelection().name(), h.comparison().baseSelection().name(),
        expected.baseSelection().name());
    c.across(COMPARISON_MISMATCH, "/comparison/baseSha", b.comparison().baseSha(),
        h.comparison().baseSha(), expected.baseSha());
    c.across(COMPARISON_MISMATCH, "/comparison/headSha", b.comparison().headSha(),
        h.comparison().headSha(), expected.headSha());

    // Req 5.3: revisions.
    c.perSide(COMMIT_SHA_MISMATCH, "/commitSha", Side.BASE, b.commitSha(), expected.baseSha());
    c.perSide(COMMIT_SHA_MISMATCH, "/commitSha", Side.HEAD, h.commitSha(), expected.headSha());

    // Req 6.1: manifest, against the trusted manifest and the registered manifest hash.
    c.across(MANIFEST_MISMATCH, "/manifest/manifestId", b.manifest().manifestId(),
        h.manifest().manifestId(), manifest.manifestId());
    c.across(MANIFEST_MISMATCH, "/manifest/manifestVersion", b.manifest().manifestVersion(),
        h.manifest().manifestVersion(), manifest.manifestVersion());
    c.across(MANIFEST_MISMATCH, "/manifest/sha256", b.manifest().sha256(), h.manifest().sha256(),
        manifest.sha256());
    c.across(MANIFEST_MISMATCH, "/manifest/sha256", b.manifest().sha256(), h.manifest().sha256(),
        expected.manifestSha256());

    // Req 6.2: configuration hash, across sides, against expected, against own provenance.
    c.across(CONFIGURATION_HASH_MISMATCH, "/configurationHash", b.configurationHash(),
        h.configurationHash(), expected.configurationHash());
    c.perSide(CONFIGURATION_HASH_MISMATCH, "/provenance/configurationHash", Side.BASE,
        base.provenance().configurationHash(), b.configurationHash());
    c.perSide(CONFIGURATION_HASH_MISMATCH, "/provenance/configurationHash", Side.HEAD,
        head.provenance().configurationHash(), h.configurationHash());

    // Req 6.3: scanner identity.
    c.across(SCANNER_MISMATCH, "/scanner/name", b.scanner().name(), h.scanner().name(), null);
    c.across(SCANNER_MISMATCH, "/scanner/version", b.scanner().version(), h.scanner().version(),
        null);
    c.across(SCANNER_MISMATCH, "/scanner/revision", b.scanner().revision(),
        h.scanner().revision(), expected.scannerRevision());
    c.perSide(SCANNER_MISMATCH, "/provenance/scanner/revision", Side.BASE,
        base.provenance().scanner().revision(), b.scanner().revision());
    c.perSide(SCANNER_MISMATCH, "/provenance/scanner/revision", Side.HEAD,
        head.provenance().scanner().revision(), h.scanner().revision());

    // Req 6.4: toolchain, across sides.
    Toolchain bt = b.toolchain();
    Toolchain ht = h.toolchain();
    c.across(TOOLCHAIN_MISMATCH, "/toolchain/node", bt.node(), ht.node(), null);
    c.across(TOOLCHAIN_MISMATCH, "/toolchain/playwright", bt.playwright(), ht.playwright(), null);
    c.across(TOOLCHAIN_MISMATCH, "/toolchain/axeCore", bt.axeCore(), ht.axeCore(), null);
    c.across(TOOLCHAIN_MISMATCH, "/toolchain/browser/name", bt.browser().name(),
        ht.browser().name(), null);
    c.across(TOOLCHAIN_MISMATCH, "/toolchain/browser/version", bt.browser().version(),
        ht.browser().version(), null);
    c.across(TOOLCHAIN_MISMATCH, "/toolchain/lockfileSha256", bt.lockfileSha256(),
        ht.lockfileSha256(), null);

    // Req 6.5: executable override.
    c.perSide(EXECUTABLE_OVERRIDE, "/toolchain/executableOverride", Side.BASE,
        str(bt.executableOverride()), "false");
    c.perSide(EXECUTABLE_OVERRIDE, "/toolchain/executableOverride", Side.HEAD,
        str(ht.executableOverride()), "false");

    // Req 6.6: environment, across sides and against the trusted manifest environment.
    ManifestEnvironment me = manifest.environment();
    c.across(ENVIRONMENT_MISMATCH, "/environment/viewport/width",
        str(b.environment().viewportWidth()), str(h.environment().viewportWidth()),
        str(me.viewportWidth()));
    c.across(ENVIRONMENT_MISMATCH, "/environment/viewport/height",
        str(b.environment().viewportHeight()), str(h.environment().viewportHeight()),
        str(me.viewportHeight()));
    c.across(ENVIRONMENT_MISMATCH, "/environment/locale", b.environment().locale(),
        h.environment().locale(), me.locale());
    c.across(ENVIRONMENT_MISMATCH, "/toolchain/browser/name", bt.browser().name(),
        ht.browser().name(), me.browserName());

    // Req 7: canonical provenance per side.
    checkProvenance(c, Side.BASE, b, base.provenance());
    checkProvenance(c, Side.HEAD, h, head.provenance());

    return c.result();
  }

  private static void checkProvenance(Collector c, Side side, ScanResult r, Provenance p) {
    c.perSide(PROVENANCE_NOT_CANONICAL, "/provenance/mode", side, p.mode(), CANONICAL_MODE);
    if (!p.relaxedCanonicalPreconditions().isEmpty()) {
      c.add(new Problem(PROVENANCE_RELAXED_PRECONDITIONS,
          "/provenance/relaxedCanonicalPreconditions", side,
          observedFor(side, Side.BASE, String.join(",", p.relaxedCanonicalPreconditions())),
          observedFor(side, Side.HEAD, String.join(",", p.relaxedCanonicalPreconditions())),
          null));
    }
    c.perSide(PROVENANCE_TREE_DIRTY, "/provenance/scanner/trustedTreeClean", side,
        str(p.scanner().trustedTreeClean()), "true");
    BuildProvenance build = p.build();
    c.perSide(PROVENANCE_BUILD_UNVERIFIED, "/provenance/build/kind", side, build.kind(),
        SCANNER_BUILD);
    c.perSide(PROVENANCE_BUILD_COMMIT_MISMATCH, "/provenance/build/commitSha", side,
        build.commitSha(), r.commitSha());
    if (SCANNER_BUILD.equals(build.kind())) {
      if (build.distTreeHashBefore() == null) {
        c.perSide(PROVENANCE_DIST_CHANGED, "/provenance/build/distTreeHashBefore", side, null,
            build.distTreeHashAfter());
      } else {
        c.perSide(PROVENANCE_DIST_CHANGED, "/provenance/build/distTreeHashAfter", side,
            build.distTreeHashAfter(), build.distTreeHashBefore());
      }
    }
    if (p.dependenciesLockfileSha256() != null) {
      c.perSide(PROVENANCE_LOCKFILE_MISMATCH, "/provenance/dependencies/lockfileSha256", side,
          p.dependenciesLockfileSha256(), r.toolchain().lockfileSha256());
    }
  }

  private static String observedFor(Side side, Side slot, String value) {
    return side == slot ? value : null;
  }

  private static String str(Object value) {
    return String.valueOf(value);
  }

  private static final class Collector {
    private final List<Problem> problems = new ArrayList<>();

    void add(Problem p) {
      problems.add(p);
    }

    /**
     * Cross-side field: a problem when base ≠ head, or (with a reference) either side ≠ reference.
     */
    void across(String code, String field, String baseValue, String headValue, String reference) {
      boolean differs =
          !Objects.equals(baseValue, headValue)
              || (reference != null
                  && (!reference.equals(baseValue) || !reference.equals(headValue)));
      if (differs) {
        problems.add(new Problem(code, field, null, baseValue, headValue, reference));
      }
    }

    /** Per-side field: a problem when the observed value ≠ the required value. */
    void perSide(String code, String field, Side side, String observed, String required) {
      if (!Objects.equals(observed, required)) {
        problems.add(new Problem(code, field, side,
            observedFor(side, Side.BASE, observed), observedFor(side, Side.HEAD, observed),
            required));
      }
    }

    List<Problem> result() {
      return problems.stream().distinct().sorted(EvidenceValidator.PROBLEM_ORDER).toList();
    }
  }
}
