package edu.sjsu.inclusiveci.findingevaluation.policy;

import edu.sjsu.inclusiveci.findingevaluation.comparison.Impact;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable identity and tunables of the policy that produced a decision (Req 2.1).
 *
 * <p>{@link #DEFAULT} is a provisional engineering default (architect-approved P1 for the MVP,
 * pending team approval), not a professor requirement.
 *
 * <p>Construction rejects {@code null} components with a {@link NullPointerException} naming the
 * component, and malformed values with an {@link IllegalArgumentException} whose message starts with
 * the field name.
 *
 * @param policyId kebab-case identifier, {@code ^[a-z0-9]+(?:-[a-z0-9]+)*$}
 * @param policyVersion semantic version (semver 2.0.0)
 * @param blockingAxeImpacts non-empty set of {@code NEW} axe impacts that block; copied immutably
 */
public record PolicySnapshot(String policyId, String policyVersion, Set<Impact> blockingAxeImpacts) {

  private static final Pattern KEBAB = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

  /** Semver 2.0.0 grammar (semver.org recommended expression). */
  private static final Pattern SEMVER =
      Pattern.compile(
          "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
              + "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)"
              + "(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
              + "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?$");

  /** The provisional default policy: CRITICAL, SERIOUS and UNKNOWN new axe impacts block. */
  public static final PolicySnapshot DEFAULT =
      new PolicySnapshot(
          "inclusiveci-default", "0.1.0", Set.of(Impact.CRITICAL, Impact.SERIOUS, Impact.UNKNOWN));

  public PolicySnapshot {
    Objects.requireNonNull(policyId, "policyId");
    Objects.requireNonNull(policyVersion, "policyVersion");
    Objects.requireNonNull(blockingAxeImpacts, "blockingAxeImpacts");
    if (!KEBAB.matcher(policyId).matches()) {
      throw new IllegalArgumentException("policyId: must be kebab-case");
    }
    if (!SEMVER.matcher(policyVersion).matches()) {
      throw new IllegalArgumentException("policyVersion: must be a semantic version");
    }
    if (blockingAxeImpacts.isEmpty()) {
      throw new IllegalArgumentException("blockingAxeImpacts: must not be empty");
    }
    // Set.copyOf rejects null elements with a NullPointerException.
    blockingAxeImpacts = Set.copyOf(blockingAxeImpacts);
  }
}
