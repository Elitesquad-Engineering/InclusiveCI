package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.List;
import java.util.Objects;

/**
 * One side's scan result, contract schema {@code 2.0.0}, with every schema field. Every top-level
 * field is required by the schema, so no component is nullable. Timestamps are kept as the original
 * strings and never interpreted by the engine.
 */
public record ScanResult(
    String schemaVersion,
    String runId,
    int attempt,
    Repository repository,
    int pullRequestNumber,
    Side side,
    String commitSha,
    ComparisonRef comparison,
    ScannerRef scanner,
    ManifestRef manifest,
    String configurationHash,
    Toolchain toolchain,
    Environment environment,
    String startedAt,
    String completedAt,
    RunStatus runStatus,
    List<TargetExecution> targets,
    List<Finding> findings) {

  public ScanResult {
    Objects.requireNonNull(schemaVersion, "schemaVersion");
    Objects.requireNonNull(runId, "runId");
    Objects.requireNonNull(repository, "repository");
    Objects.requireNonNull(side, "side");
    Objects.requireNonNull(commitSha, "commitSha");
    Objects.requireNonNull(comparison, "comparison");
    Objects.requireNonNull(scanner, "scanner");
    Objects.requireNonNull(manifest, "manifest");
    Objects.requireNonNull(configurationHash, "configurationHash");
    Objects.requireNonNull(toolchain, "toolchain");
    Objects.requireNonNull(environment, "environment");
    Objects.requireNonNull(startedAt, "startedAt");
    Objects.requireNonNull(completedAt, "completedAt");
    Objects.requireNonNull(runStatus, "runStatus");
    targets = List.copyOf(Objects.requireNonNull(targets, "targets"));
    findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
  }
}
