package edu.sjsu.inclusiveci.findingevaluation.comparison;

import java.util.Objects;

/** Scan result {@code toolchain}: measured tool versions, lockfile hash, and executable override flag. */
public record Toolchain(
    String node,
    String playwright,
    String axeCore,
    Browser browser,
    String lockfileSha256,
    boolean executableOverride) {

  public Toolchain {
    Objects.requireNonNull(node, "node");
    Objects.requireNonNull(playwright, "playwright");
    Objects.requireNonNull(axeCore, "axeCore");
    Objects.requireNonNull(browser, "browser");
    Objects.requireNonNull(lockfileSha256, "lockfileSha256");
  }
}
