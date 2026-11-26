package edu.sjsu.inclusiveci.findingevaluation.comparison;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.CompatibilityChecker.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import edu.sjsu.inclusiveci.findingevaluation.comparison.json.ExampleDerivations;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * T6 (task 7.2): one-at-a-time mutation of every compatibility and provenance field on the T1 pair
 * ({@code valid-clean-base} as BASE, {@code valid-button-regression} as HEAD, canonical
 * provenance). Each test asserts the exact, sorted problem list returned by {@link
 * CompatibilityChecker#check}. Every mutated side is first passed through {@link
 * EvidenceValidator} and must be {@code Valid}, so the test isolates compatibility from Req 4.
 *
 * <p>The full {@code INCOMPATIBLE} result with zero classifications is asserted at engine level
 * (tasks 8 and 9).
 */
class CompatibilityCheckerTest {

  // Values of the T1 pair (contract examples) and the trusted manifest.
  private static final String RUN_ID = "3f1c2a4e-8b7d-4c6e-9a1b-2d3e4f5a6b7c";
  private static final String OTHER_RUN_ID = "11111111-2222-4333-8444-555555555555";
  private static final String BASE_SHA = "1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b";
  private static final String HEAD_SHA = "9f8e7d6c5b4a39281706f5e4d3c2b1a098765432";
  private static final String OTHER_SHA = "0123456789abcdef0123456789abcdef01234567";
  private static final String MANIFEST_SHA =
      "80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac";
  private static final String CONFIG_HASH =
      "efbdce93331ec4819242b77c651bafac63f9e29dcbd692c34defb5c4f8c70d09";
  private static final String SCANNER_REVISION = "5ca7e0000000000000000000000000000000c0de";
  private static final String LOCKFILE =
      "dd7dcc5ea84fe2acae969bafd058ffed5a44ccf427302d0806d02adb2222ee5a";
  private static final String OTHER_SHA256 = "a".repeat(64);
  private static final String OTHER_SHA256_2 = "b".repeat(64);

  // ---------------------------------------------------------------------------------------------
  // Test harness
  // ---------------------------------------------------------------------------------------------

  /** Mutable copy of a ScanResult's components, for one-field derivations. */
  private static final class R {
    String schemaVersion;
    String runId;
    int attempt;
    Repository repository;
    int pullRequestNumber;
    Side side;
    String commitSha;
    ComparisonRef comparison;
    ScannerRef scanner;
    ManifestRef manifest;
    String configurationHash;
    Toolchain toolchain;
    Environment environment;
    String startedAt;
    String completedAt;
    RunStatus runStatus;
    List<TargetExecution> targets;
    List<Finding> findings;

    R(ScanResult r) {
      schemaVersion = r.schemaVersion();
      runId = r.runId();
      attempt = r.attempt();
      repository = r.repository();
      pullRequestNumber = r.pullRequestNumber();
      side = r.side();
      commitSha = r.commitSha();
      comparison = r.comparison();
      scanner = r.scanner();
      manifest = r.manifest();
      configurationHash = r.configurationHash();
      toolchain = r.toolchain();
      environment = r.environment();
      startedAt = r.startedAt();
      completedAt = r.completedAt();
      runStatus = r.runStatus();
      targets = r.targets();
      findings = r.findings();
    }

    ScanResult build() {
      return new ScanResult(
          schemaVersion, runId, attempt, repository, pullRequestNumber, side, commitSha,
          comparison, scanner, manifest, configurationHash, toolchain, environment, startedAt,
          completedAt, runStatus, targets, findings);
    }
  }

  private static ScanResult mutate(ScanResult r, Consumer<R> change) {
    R b = new R(r);
    change.accept(b);
    return b.build();
  }

  /**
   * The T1 pair plus optional mutations. Provenance defaults to {@link
   * ProvenanceFixtures#canonicalFor} of the (possibly mutated) result; a provenance mutator is
   * applied on top of it.
   */
  private static final class Case {
    ScanResult base;
    ScanResult head;
    UnaryOperator<Provenance> baseProvenance = UnaryOperator.identity();
    UnaryOperator<Provenance> headProvenance = UnaryOperator.identity();
    ExpectedComparison expected;
    TrustedManifest manifest = ExampleDerivations.manifest();

    Case() {
      ExampleDerivations.Pair pair = ExampleDerivations.t1Pair();
      base = pair.base();
      head = pair.head();
      expected = pair.expected();
    }

    Case base(Consumer<R> change) {
      base = mutate(base, change);
      return this;
    }

    Case head(Consumer<R> change) {
      head = mutate(head, change);
      return this;
    }

    Case baseProvenance(UnaryOperator<Provenance> change) {
      baseProvenance = change;
      return this;
    }

    Case headProvenance(UnaryOperator<Provenance> change) {
      headProvenance = change;
      return this;
    }

    Case expected(Consumer<E> change) {
      E e = new E(expected);
      change.accept(e);
      expected = e.build();
      return this;
    }

    Case manifest(TrustedManifest m) {
      manifest = m;
      return this;
    }

    List<Problem> check() {
      TrustedManifest real = ExampleDerivations.manifest();
      ValidatedSideEvidence b = validated(
          Side.BASE, base, baseProvenance.apply(ProvenanceFixtures.canonicalFor(base)), real);
      ValidatedSideEvidence h = validated(
          Side.HEAD, head, headProvenance.apply(ProvenanceFixtures.canonicalFor(head)), real);
      return CompatibilityChecker.check(expected, b, h, manifest);
    }
  }

  /** Mutable copy of an ExpectedComparison. */
  private static final class E {
    long repositoryId;
    int pullRequestNumber;
    String runId;
    int attempt;
    BaseSelection baseSelection;
    String baseSha;
    String headSha;
    String manifestSha256;
    String configurationHash;
    String scannerRevision;

    E(ExpectedComparison e) {
      repositoryId = e.repositoryId();
      pullRequestNumber = e.pullRequestNumber();
      runId = e.runId();
      attempt = e.attempt();
      baseSelection = e.baseSelection();
      baseSha = e.baseSha();
      headSha = e.headSha();
      manifestSha256 = e.manifestSha256();
      configurationHash = e.configurationHash();
      scannerRevision = e.scannerRevision();
    }

    ExpectedComparison build() {
      return new ExpectedComparison(repositoryId, pullRequestNumber, runId, attempt,
          baseSelection, baseSha, headSha, manifestSha256, configurationHash, scannerRevision);
    }
  }

  /** Every side must pass the validator so the test isolates compatibility. */
  private static ValidatedSideEvidence validated(
      Side slot, ScanResult r, Provenance p, TrustedManifest manifest) {
    ValidationOutcome outcome = EvidenceValidator.validate(slot, r, p, manifest);
    return assertInstanceOf(ValidationOutcome.Valid.class, outcome, () -> outcome.toString())
        .evidence();
  }

  /** Cross-side problem (side absent). */
  private static Problem across(String code, String field, String base, String head,
      String expected) {
    return new Problem(code, field, null, base, head, expected);
  }

  /** Per-side problem: observed value in the slot of {@code side}. */
  private static Problem perSide(String code, String field, Side side, String observed,
      String required) {
    return new Problem(code, field, side, side == Side.BASE ? observed : null,
        side == Side.HEAD ? observed : null, required);
  }

  private static void assertProblems(List<Problem> actual, Problem... expected) {
    assertEquals(List.of(expected), actual);
  }

  private static BuildProvenance build(Provenance p, String kind, String commitSha,
      String before, String after) {
    return new BuildProvenance(kind, commitSha, p.build().applicationPath(), before, after);
  }

  private static TrustedManifest manifestWith(String sha256, ManifestEnvironment env) {
    TrustedManifest m = ExampleDerivations.manifest();
    return new TrustedManifest(m.manifestId(), m.manifestVersion(), sha256, env, m.components());
  }

  // ---------------------------------------------------------------------------------------------
  // Baseline and ignored fields
  // ---------------------------------------------------------------------------------------------

  @Test
  void t1PairIsCompatible() {
    assertProblems(new Case().check());
  }

  @Test
  void runAndTargetTimestampsAreIgnored() {
    Case c = new Case().head(r -> {
      r.startedAt = "2030-01-01T00:00:00Z";
      r.completedAt = "2030-01-01T00:10:00Z";
      r.targets = r.targets.stream()
          .map(t -> new TargetExecution(t.componentId(), t.stateId(), t.status(), t.error(),
              "2030-01-01T00:01:00Z", "2030-01-01T00:02:00Z", t.checks()))
          .toList();
    });
    assertProblems(c.check());
  }

  @Test
  void repositoryFullNameIsInformational() {
    Case c = new Case().head(r -> r.repository =
        new Repository(r.repository.id(), "someone-else/renamed-repo"));
    assertProblems(c.check());
  }

  // ---------------------------------------------------------------------------------------------
  // Req 5.1 side
  // ---------------------------------------------------------------------------------------------

  @Test
  void baseSlotDeclaringHeadIsSideMismatch() {
    Case c = new Case().base(r -> r.side = Side.HEAD);
    assertProblems(c.check(), perSide(SIDE_MISMATCH, "/side", Side.BASE, "HEAD", "BASE"));
  }

  @Test
  void headSlotDeclaringBaseIsSideMismatch() {
    Case c = new Case().head(r -> r.side = Side.BASE);
    assertProblems(c.check(), perSide(SIDE_MISMATCH, "/side", Side.HEAD, "BASE", "HEAD"));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 5.2 run identity: across sides
  // ---------------------------------------------------------------------------------------------

  @Test
  void runIdDiffersAcrossSides() {
    Case c = new Case().head(r -> r.runId = OTHER_RUN_ID);
    assertProblems(c.check(), across(RUN_ID_MISMATCH, "/runId", RUN_ID, OTHER_RUN_ID, RUN_ID));
  }

  @Test
  void attemptDiffersAcrossSides() {
    Case c = new Case().head(r -> r.attempt = 2);
    assertProblems(c.check(), across(ATTEMPT_MISMATCH, "/attempt", "1", "2", "1"));
  }

  @Test
  void repositoryIdDiffersAcrossSides() {
    Case c = new Case().head(r -> r.repository =
        new Repository(100000002L, r.repository.fullName()));
    assertProblems(c.check(),
        across(REPOSITORY_MISMATCH, "/repository/id", "100000001", "100000002", "100000001"));
  }

  @Test
  void pullRequestDiffersAcrossSides() {
    Case c = new Case().base(r -> r.pullRequestNumber = 43);
    assertProblems(c.check(),
        across(PULL_REQUEST_MISMATCH, "/pullRequestNumber", "43", "42", "42"));
  }

  @Test
  void baseSelectionDiffersAcrossSides() {
    Case c = new Case().head(r -> r.comparison = new ComparisonRef(
        BaseSelection.TARGET_BRANCH_TIP, r.comparison.baseSha(), r.comparison.headSha()));
    assertProblems(c.check(), across(COMPARISON_MISMATCH, "/comparison/baseSelection",
        "MERGE_BASE", "TARGET_BRANCH_TIP", "MERGE_BASE"));
  }

  @Test
  void comparisonBaseShaDiffersAcrossSides() {
    Case c = new Case().head(r -> r.comparison = new ComparisonRef(
        r.comparison.baseSelection(), OTHER_SHA, r.comparison.headSha()));
    assertProblems(c.check(),
        across(COMPARISON_MISMATCH, "/comparison/baseSha", BASE_SHA, OTHER_SHA, BASE_SHA));
  }

  @Test
  void comparisonHeadShaDiffersAcrossSides() {
    Case c = new Case().base(r -> r.comparison = new ComparisonRef(
        r.comparison.baseSelection(), r.comparison.baseSha(), OTHER_SHA));
    assertProblems(c.check(),
        across(COMPARISON_MISMATCH, "/comparison/headSha", OTHER_SHA, HEAD_SHA, HEAD_SHA));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 2.2, 5.2, 5.3: registered run identity (ExpectedComparison)
  // ---------------------------------------------------------------------------------------------

  @Test
  void wrongExpectedRunId() {
    Case c = new Case().expected(e -> e.runId = OTHER_RUN_ID);
    assertProblems(c.check(), across(RUN_ID_MISMATCH, "/runId", RUN_ID, RUN_ID, OTHER_RUN_ID));
  }

  @Test
  void wrongExpectedAttempt() {
    Case c = new Case().expected(e -> e.attempt = 3);
    assertProblems(c.check(), across(ATTEMPT_MISMATCH, "/attempt", "1", "1", "3"));
  }

  @Test
  void wrongExpectedRepositoryId() {
    Case c = new Case().expected(e -> e.repositoryId = 7L);
    assertProblems(c.check(),
        across(REPOSITORY_MISMATCH, "/repository/id", "100000001", "100000001", "7"));
  }

  @Test
  void wrongExpectedPullRequest() {
    Case c = new Case().expected(e -> e.pullRequestNumber = 99);
    assertProblems(c.check(),
        across(PULL_REQUEST_MISMATCH, "/pullRequestNumber", "42", "42", "99"));
  }

  @Test
  void wrongExpectedBaseSelection() {
    Case c = new Case().expected(e -> e.baseSelection = BaseSelection.ACCEPTED_BASELINE);
    assertProblems(c.check(), across(COMPARISON_MISMATCH, "/comparison/baseSelection",
        "MERGE_BASE", "MERGE_BASE", "ACCEPTED_BASELINE"));
  }

  @Test
  void wrongExpectedBaseShaAlsoFailsBaseCommit() {
    Case c = new Case().expected(e -> e.baseSha = OTHER_SHA);
    assertProblems(c.check(),
        perSide(COMMIT_SHA_MISMATCH, "/commitSha", Side.BASE, BASE_SHA, OTHER_SHA),
        across(COMPARISON_MISMATCH, "/comparison/baseSha", BASE_SHA, BASE_SHA, OTHER_SHA));
  }

  @Test
  void wrongExpectedHeadShaAlsoFailsHeadCommit() {
    Case c = new Case().expected(e -> e.headSha = OTHER_SHA);
    assertProblems(c.check(),
        perSide(COMMIT_SHA_MISMATCH, "/commitSha", Side.HEAD, HEAD_SHA, OTHER_SHA),
        across(COMPARISON_MISMATCH, "/comparison/headSha", HEAD_SHA, HEAD_SHA, OTHER_SHA));
  }

  @Test
  void wrongExpectedManifestSha256() {
    Case c = new Case().expected(e -> e.manifestSha256 = OTHER_SHA256);
    assertProblems(c.check(), across(MANIFEST_MISMATCH, "/manifest/sha256", MANIFEST_SHA,
        MANIFEST_SHA, OTHER_SHA256));
  }

  @Test
  void wrongExpectedConfigurationHash() {
    Case c = new Case().expected(e -> e.configurationHash = OTHER_SHA256);
    assertProblems(c.check(), across(CONFIGURATION_HASH_MISMATCH, "/configurationHash",
        CONFIG_HASH, CONFIG_HASH, OTHER_SHA256));
  }

  @Test
  void wrongExpectedScannerRevision() {
    Case c = new Case().expected(e -> e.scannerRevision = OTHER_SHA);
    assertProblems(c.check(), across(SCANNER_MISMATCH, "/scanner/revision", SCANNER_REVISION,
        SCANNER_REVISION, OTHER_SHA));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 5.3 commit SHA
  // ---------------------------------------------------------------------------------------------

  @Test
  void baseCommitShaDiffersFromExpectedBaseSha() {
    // Canonical provenance follows the result, so build.commitSha stays consistent.
    Case c = new Case().base(r -> r.commitSha = OTHER_SHA);
    assertProblems(c.check(),
        perSide(COMMIT_SHA_MISMATCH, "/commitSha", Side.BASE, OTHER_SHA, BASE_SHA));
  }

  @Test
  void headCommitShaDiffersFromExpectedHeadSha() {
    Case c = new Case().head(r -> r.commitSha = OTHER_SHA);
    assertProblems(c.check(),
        perSide(COMMIT_SHA_MISMATCH, "/commitSha", Side.HEAD, OTHER_SHA, HEAD_SHA));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 6.1 manifest
  // ---------------------------------------------------------------------------------------------

  @Test
  void manifestIdDiffers() {
    Case c = new Case().head(r -> r.manifest =
        new ManifestRef("other-manifest", r.manifest.manifestVersion(), r.manifest.sha256()));
    assertProblems(c.check(), across(MANIFEST_MISMATCH, "/manifest/manifestId",
        "component-harness", "other-manifest", "component-harness"));
  }

  @Test
  void manifestVersionDiffers() {
    Case c = new Case().base(r -> r.manifest =
        new ManifestRef(r.manifest.manifestId(), "1.0.1", r.manifest.sha256()));
    assertProblems(c.check(),
        across(MANIFEST_MISMATCH, "/manifest/manifestVersion", "1.0.1", "1.0.0", "1.0.0"));
  }

  @Test
  void wrongManifestSha256OnHeadIsReportedOnce() {
    // Compared against both the trusted manifest and the expected hash; identical problems
    // collapse to one.
    Case c = new Case().head(r -> r.manifest =
        new ManifestRef(r.manifest.manifestId(), r.manifest.manifestVersion(), OTHER_SHA256));
    assertProblems(c.check(), across(MANIFEST_MISMATCH, "/manifest/sha256", MANIFEST_SHA,
        OTHER_SHA256, MANIFEST_SHA));
  }

  @Test
  void trustedManifestHashDiffersFromBothSides() {
    TrustedManifest real = ExampleDerivations.manifest();
    Case c = new Case().manifest(manifestWith(OTHER_SHA256, real.environment()));
    assertProblems(c.check(), across(MANIFEST_MISMATCH, "/manifest/sha256", MANIFEST_SHA,
        MANIFEST_SHA, OTHER_SHA256));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 6.2 configuration hash
  // ---------------------------------------------------------------------------------------------

  @Test
  void configurationHashDiffersAcrossSides() {
    // Canonical provenance follows the HEAD result, so only the cross-side problem appears.
    Case c = new Case().head(r -> r.configurationHash = OTHER_SHA256);
    assertProblems(c.check(), across(CONFIGURATION_HASH_MISMATCH, "/configurationHash",
        CONFIG_HASH, OTHER_SHA256, CONFIG_HASH));
  }

  @Test
  void baseProvenanceConfigurationHashDiffersFromResult() {
    Case c = new Case().baseProvenance(
        p -> ProvenanceFixtures.withConfigurationHash(p, OTHER_SHA256));
    assertProblems(c.check(), perSide(CONFIGURATION_HASH_MISMATCH,
        "/provenance/configurationHash", Side.BASE, OTHER_SHA256, CONFIG_HASH));
  }

  @Test
  void headProvenanceConfigurationHashDiffersFromResult() {
    Case c = new Case().headProvenance(
        p -> ProvenanceFixtures.withConfigurationHash(p, OTHER_SHA256));
    assertProblems(c.check(), perSide(CONFIGURATION_HASH_MISMATCH,
        "/provenance/configurationHash", Side.HEAD, OTHER_SHA256, CONFIG_HASH));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 6.3 scanner
  // ---------------------------------------------------------------------------------------------

  @Test
  void scannerNameDiffers() {
    Case c = new Case().head(r -> r.scanner =
        new ScannerRef("other-scanner", r.scanner.version(), r.scanner.revision()));
    assertProblems(c.check(), across(SCANNER_MISMATCH, "/scanner/name", "inclusiveci-scanner",
        "other-scanner", null));
  }

  @Test
  void scannerVersionDiffers() {
    Case c = new Case().head(r -> r.scanner =
        new ScannerRef(r.scanner.name(), "0.2.0", r.scanner.revision()));
    assertProblems(c.check(),
        across(SCANNER_MISMATCH, "/scanner/version", "0.1.0", "0.2.0", null));
  }

  @Test
  void scannerRevisionDiffersAcrossSides() {
    Case c = new Case().head(r -> r.scanner =
        new ScannerRef(r.scanner.name(), r.scanner.version(), OTHER_SHA));
    assertProblems(c.check(), across(SCANNER_MISMATCH, "/scanner/revision", SCANNER_REVISION,
        OTHER_SHA, SCANNER_REVISION));
  }

  @Test
  void provenanceScannerRevisionDiffersFromResult() {
    Case c = new Case().headProvenance(
        p -> ProvenanceFixtures.withScannerRevision(p, OTHER_SHA));
    assertProblems(c.check(), perSide(SCANNER_MISMATCH, "/provenance/scanner/revision",
        Side.HEAD, OTHER_SHA, SCANNER_REVISION));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 6.4 toolchain, Req 6.5 executable override
  // ---------------------------------------------------------------------------------------------

  private static Consumer<R> toolchain(UnaryOperator<Toolchain> change) {
    return r -> r.toolchain = change.apply(r.toolchain);
  }

  @Test
  void nodeVersionDiffers() {
    Case c = new Case().head(toolchain(t -> new Toolchain("24.12.0", t.playwright(),
        t.axeCore(), t.browser(), t.lockfileSha256(), false)));
    assertProblems(c.check(),
        across(TOOLCHAIN_MISMATCH, "/toolchain/node", "24.11.1", "24.12.0", null));
  }

  @Test
  void playwrightVersionDiffers() {
    Case c = new Case().head(toolchain(t -> new Toolchain(t.node(), "1.66.0", t.axeCore(),
        t.browser(), t.lockfileSha256(), false)));
    assertProblems(c.check(),
        across(TOOLCHAIN_MISMATCH, "/toolchain/playwright", "1.65.1", "1.66.0", null));
  }

  @Test
  void axeCoreVersionDiffers() {
    Case c = new Case().base(toolchain(t -> new Toolchain(t.node(), t.playwright(), "4.13.0",
        t.browser(), t.lockfileSha256(), false)));
    assertProblems(c.check(),
        across(TOOLCHAIN_MISMATCH, "/toolchain/axeCore", "4.13.0", "4.14.0", null));
  }

  @Test
  void browserVersionDiffers() {
    Case c = new Case().head(toolchain(t -> new Toolchain(t.node(), t.playwright(),
        t.axeCore(), new Browser("chromium", "160.0.0.0"), t.lockfileSha256(), false)));
    assertProblems(c.check(), across(TOOLCHAIN_MISMATCH, "/toolchain/browser/version",
        "159.0.8154.6", "160.0.0.0", null));
  }

  @Test
  void browserNameDiffersOnOneSideIsToolchainAndEnvironmentMismatch() {
    Case c = new Case().head(toolchain(t -> new Toolchain(t.node(), t.playwright(),
        t.axeCore(), new Browser("firefox", t.browser().version()), t.lockfileSha256(),
        false)));
    assertProblems(c.check(),
        across(ENVIRONMENT_MISMATCH, "/toolchain/browser/name", "chromium", "firefox",
            "chromium"),
        across(TOOLCHAIN_MISMATCH, "/toolchain/browser/name", "chromium", "firefox", null));
  }

  @Test
  void lockfileDiffersAcrossSides() {
    // Canonical provenance follows the HEAD lockfile, so no provenance lockfile problem.
    Case c = new Case().head(toolchain(t -> new Toolchain(t.node(), t.playwright(),
        t.axeCore(), t.browser(), OTHER_SHA256, false)));
    assertProblems(c.check(),
        across(TOOLCHAIN_MISMATCH, "/toolchain/lockfileSha256", LOCKFILE, OTHER_SHA256, null));
  }

  @Test
  void executableOverrideOnBase() {
    Case c = new Case().base(toolchain(t -> new Toolchain(t.node(), t.playwright(),
        t.axeCore(), t.browser(), t.lockfileSha256(), true)));
    assertProblems(c.check(), perSide(EXECUTABLE_OVERRIDE, "/toolchain/executableOverride",
        Side.BASE, "true", "false"));
  }

  @Test
  void executableOverrideOnHead() {
    Case c = new Case().head(toolchain(t -> new Toolchain(t.node(), t.playwright(),
        t.axeCore(), t.browser(), t.lockfileSha256(), true)));
    assertProblems(c.check(), perSide(EXECUTABLE_OVERRIDE, "/toolchain/executableOverride",
        Side.HEAD, "true", "false"));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 6.6 environment
  // ---------------------------------------------------------------------------------------------

  @Test
  void viewportWidthDiffers() {
    Case c = new Case().head(r -> r.environment =
        new Environment(1024, r.environment.viewportHeight(), r.environment.locale()));
    assertProblems(c.check(), across(ENVIRONMENT_MISMATCH, "/environment/viewport/width",
        "1280", "1024", "1280"));
  }

  @Test
  void viewportHeightDiffers() {
    Case c = new Case().base(r -> r.environment =
        new Environment(r.environment.viewportWidth(), 720, r.environment.locale()));
    assertProblems(c.check(), across(ENVIRONMENT_MISMATCH, "/environment/viewport/height",
        "720", "800", "800"));
  }

  @Test
  void localeDiffers() {
    Case c = new Case().head(r -> r.environment = new Environment(
        r.environment.viewportWidth(), r.environment.viewportHeight(), "fr-FR"));
    assertProblems(c.check(),
        across(ENVIRONMENT_MISMATCH, "/environment/locale", "en-US", "fr-FR", "en-US"));
  }

  @Test
  void bothSidesAgreeButDifferFromManifestEnvironment() {
    TrustedManifest real = ExampleDerivations.manifest();
    ManifestEnvironment env = real.environment();
    Case c = new Case().manifest(manifestWith(real.sha256(),
        new ManifestEnvironment("firefox", 1024, 768, "fr-FR")));
    assertEquals(new ManifestEnvironment("chromium", 1280, 800, "en-US"), env);
    assertProblems(c.check(),
        across(ENVIRONMENT_MISMATCH, "/environment/locale", "en-US", "en-US", "fr-FR"),
        across(ENVIRONMENT_MISMATCH, "/environment/viewport/height", "800", "800", "768"),
        across(ENVIRONMENT_MISMATCH, "/environment/viewport/width", "1280", "1280", "1024"),
        across(ENVIRONMENT_MISMATCH, "/toolchain/browser/name", "chromium", "chromium",
            "firefox"));
  }

  // ---------------------------------------------------------------------------------------------
  // Req 7 canonical provenance
  // ---------------------------------------------------------------------------------------------

  @Test
  void diagnosticModeOnBase() {
    Case c = new Case().baseProvenance(p -> ProvenanceFixtures.withMode(p, "diagnostic"));
    assertProblems(c.check(), perSide(PROVENANCE_NOT_CANONICAL, "/provenance/mode", Side.BASE,
        "diagnostic", "canonical"));
  }

  @Test
  void relaxedPreconditionsOnHead() {
    Case c = new Case().headProvenance(p -> ProvenanceFixtures.withRelaxedPreconditions(
        p, List.of("trustedTreeClean", "executableOverride")));
    assertProblems(c.check(), new Problem(PROVENANCE_RELAXED_PRECONDITIONS,
        "/provenance/relaxedCanonicalPreconditions", Side.HEAD, null,
        "trustedTreeClean,executableOverride", null));
  }

  @Test
  void dirtyTrustedTreeOnHead() {
    Case c = new Case().headProvenance(p -> ProvenanceFixtures.withTrustedTreeClean(p, false));
    assertProblems(c.check(), perSide(PROVENANCE_TREE_DIRTY,
        "/provenance/scanner/trustedTreeClean", Side.HEAD, "false", "true"));
  }

  @Test
  void appDistBuildIsUnverified() {
    // Dist hashes are only checked for scanner-build, so they produce no further problem.
    Case c = new Case().headProvenance(p -> ProvenanceFixtures.withBuild(p,
        build(p, "app-dist", p.build().commitSha(), null, null)));
    assertProblems(c.check(), perSide(PROVENANCE_BUILD_UNVERIFIED, "/provenance/build/kind",
        Side.HEAD, "app-dist", "scanner-build"));
  }

  @Test
  void buildCommitDiffersFromSideCommit() {
    Case c = new Case().baseProvenance(p -> ProvenanceFixtures.withBuild(p,
        build(p, "scanner-build", OTHER_SHA, p.build().distTreeHashBefore(),
            p.build().distTreeHashAfter())));
    assertProblems(c.check(), perSide(PROVENANCE_BUILD_COMMIT_MISMATCH,
        "/provenance/build/commitSha", Side.BASE, OTHER_SHA, BASE_SHA));
  }

  @Test
  void distTreeHashChangedDuringScan() {
    Case c = new Case().headProvenance(p -> ProvenanceFixtures.withBuild(p,
        build(p, "scanner-build", p.build().commitSha(), OTHER_SHA256, OTHER_SHA256_2)));
    assertProblems(c.check(), perSide(PROVENANCE_DIST_CHANGED,
        "/provenance/build/distTreeHashAfter", Side.HEAD, OTHER_SHA256_2, OTHER_SHA256));
  }

  @Test
  void missingDistTreeHashBefore() {
    Case c = new Case().headProvenance(p -> ProvenanceFixtures.withBuild(p,
        build(p, "scanner-build", p.build().commitSha(), null, OTHER_SHA256)));
    assertProblems(c.check(), perSide(PROVENANCE_DIST_CHANGED,
        "/provenance/build/distTreeHashBefore", Side.HEAD, null, OTHER_SHA256));
  }

  @Test
  void missingDistTreeHashAfter() {
    Case c = new Case().baseProvenance(p -> ProvenanceFixtures.withBuild(p,
        build(p, "scanner-build", p.build().commitSha(), OTHER_SHA256, null)));
    assertProblems(c.check(), perSide(PROVENANCE_DIST_CHANGED,
        "/provenance/build/distTreeHashAfter", Side.BASE, null, OTHER_SHA256));
  }

  @Test
  void provenanceLockfileDiffersFromToolchain() {
    Case c = new Case().headProvenance(
        p -> ProvenanceFixtures.withDependenciesLockfile(p, OTHER_SHA256));
    assertProblems(c.check(), perSide(PROVENANCE_LOCKFILE_MISMATCH,
        "/provenance/dependencies/lockfileSha256", Side.HEAD, OTHER_SHA256, LOCKFILE));
  }

  @Test
  void absentProvenanceLockfileIsNotAProblem() {
    Case c = new Case()
        .baseProvenance(p -> ProvenanceFixtures.withDependenciesLockfile(p, null))
        .headProvenance(p -> ProvenanceFixtures.withDependenciesLockfile(p, null));
    assertProblems(c.check());
  }

  // ---------------------------------------------------------------------------------------------
  // Several mutations at once
  // ---------------------------------------------------------------------------------------------

  @Test
  void multipleMutationsAreAllReportedInDeterministicOrder() {
    Case c = new Case()
        .base(r -> r.side = Side.HEAD)
        .head(r -> {
          r.attempt = 2;
          r.toolchain = new Toolchain(r.toolchain.node(), r.toolchain.playwright(),
              r.toolchain.axeCore(), r.toolchain.browser(), r.toolchain.lockfileSha256(), true);
        })
        .baseProvenance(p -> ProvenanceFixtures.withTrustedTreeClean(
            ProvenanceFixtures.withMode(p, "diagnostic"), false))
        .headProvenance(p -> ProvenanceFixtures.withDependenciesLockfile(p, OTHER_SHA256))
        .expected(e -> e.scannerRevision = OTHER_SHA);
    List<Problem> expected = List.of(
        across(ATTEMPT_MISMATCH, "/attempt", "1", "2", "1"),
        perSide(EXECUTABLE_OVERRIDE, "/toolchain/executableOverride", Side.HEAD, "true",
            "false"),
        perSide(PROVENANCE_LOCKFILE_MISMATCH, "/provenance/dependencies/lockfileSha256",
            Side.HEAD, OTHER_SHA256, LOCKFILE),
        perSide(PROVENANCE_NOT_CANONICAL, "/provenance/mode", Side.BASE, "diagnostic",
            "canonical"),
        perSide(PROVENANCE_TREE_DIRTY, "/provenance/scanner/trustedTreeClean", Side.BASE,
            "false", "true"),
        across(SCANNER_MISMATCH, "/scanner/revision", SCANNER_REVISION, SCANNER_REVISION,
            OTHER_SHA),
        perSide(SIDE_MISMATCH, "/side", Side.BASE, "HEAD", "BASE"));
    List<Problem> first = c.check();
    assertEquals(expected, first);
    assertEquals(first, c.check());
  }
}
