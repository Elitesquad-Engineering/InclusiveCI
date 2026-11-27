package edu.sjsu.inclusiveci.scanorchestration;

import edu.sjsu.inclusiveci.findingevaluation.FindingEvaluation;
import edu.sjsu.inclusiveci.findingevaluation.TrustedContracts;
import edu.sjsu.inclusiveci.githubintegration.CheckPublicationQueue;
import edu.sjsu.inclusiveci.githubintegration.PublishCheckCommand;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Trusted run registration (durable-integration Req 3.2 to 3.5). One transaction per call:
 *
 * <ol>
 *   <li>validate with the {@code ExpectedComparison} rules (through {@link FindingEvaluation#validate})
 *       plus {@code installationId}, {@code repositoryFullName} and a lowercase {@code runId}; the
 *       manifest hash must equal the trusted manifest's;
 *   <li>lock the repository and pull request (advisory transaction lock);
 *   <li>insert the run, or, if (runId, attempt) exists, rotate its upload token when every value is
 *       identical and report a conflict otherwise;
 *   <li>for a new run, mark older runs of the pull request superseded and their pending outbox rows
 *       SUPERSEDED, in the same transaction. Nothing is deleted.
 * </ol>
 */
@Service
class RunRegistrationService {

  /** Outcome of one registration call. Tokens are returned to the caller once and never stored in clear. */
  sealed interface Result {
    record Created(String uploadToken) implements Result {}

    record TokenRotated(String uploadToken) implements Result {}

    record Conflict() implements Result {}
  }

  /** The registration is malformed (HTTP 400). The message names the field, never a secret. */
  static final class InvalidRegistrationException extends RuntimeException {
    InvalidRegistrationException(String message) {
      super(message);
    }
  }

  /** The registration names a manifest other than the trusted one (HTTP 422). */
  static final class ManifestMismatchException extends RuntimeException {
    ManifestMismatchException() {
      super("manifestSha256: does not match the trusted manifest");
    }
  }

  /** GitHub {@code owner/name}: owner up to 39 characters, name up to 100. */
  private static final Pattern FULL_NAME =
      Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}$");

  /**
   * Stored as a PostgreSQL {@code uuid}, which normalizes to lowercase; requiring lowercase keeps
   * the stored runId exactly equal to the one the scanner writes into its results.
   */
  static final Pattern LOWERCASE_UUID =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

  private final RunRepository runs;
  private final CheckPublicationQueue publications;
  private final TokenAuth tokens;
  private final String trustedManifestSha256;

  RunRegistrationService(
      RunRepository runs, CheckPublicationQueue publications, TokenAuth tokens, TrustedContracts contracts) {
    this.runs = runs;
    this.publications = publications;
    this.tokens = tokens;
    this.trustedManifestSha256 = contracts.manifestSha256();
  }

  @Transactional
  Result register(RunRegistration r) {
    validate(r);
    String token = tokens.newUploadToken();
    String tokenHash = TokenAuth.sha256Hex(token);
    runs.lockPullRequest(r.repositoryId(), r.pullRequestNumber());
    Optional<Long> inserted = runs.insertIfAbsent(r, tokenHash);
    if (inserted.isPresent()) {
      runs.supersedeOlderRuns(r.repositoryId(), r.pullRequestNumber(), inserted.get());
      publications.supersede(
          r.repositoryId(), r.pullRequestNumber(), PublishCheckCommand.externalIdFor(r.runId(), r.attempt()));
      return new Result.Created(token);
    }
    RunRepository.StoredRun existing =
        runs.findForUpdate(r.runId(), r.attempt())
            .orElseThrow(() -> new IllegalStateException("run key conflicted but no run was found"));
    if (!existing.registration().equals(r)) {
      return new Result.Conflict();
    }
    runs.rotateUploadToken(existing.id(), tokenHash);
    return new Result.TokenRotated(token);
  }

  private void validate(RunRegistration r) {
    try {
      FindingEvaluation.validate(r.toRegisteredComparison());
    } catch (IllegalArgumentException e) {
      throw new InvalidRegistrationException(e.getMessage());
    }
    if (!LOWERCASE_UUID.matcher(r.runId()).matches()) {
      throw new InvalidRegistrationException("runId: must be a lowercase hyphenated UUID");
    }
    if (r.installationId() < 1) {
      throw new InvalidRegistrationException("installationId: must be at least 1");
    }
    if (r.repositoryFullName() == null || !FULL_NAME.matcher(r.repositoryFullName()).matches()) {
      throw new InvalidRegistrationException("repositoryFullName: must be owner/name");
    }
    if (!trustedManifestSha256.equals(r.manifestSha256())) {
      throw new ManifestMismatchException();
    }
  }
}
