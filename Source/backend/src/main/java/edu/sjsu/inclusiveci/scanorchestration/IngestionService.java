package edu.sjsu.inclusiveci.scanorchestration;

import edu.sjsu.inclusiveci.findingevaluation.EvaluatedComparison;
import edu.sjsu.inclusiveci.githubintegration.CheckPublicationQueue;
import edu.sjsu.inclusiveci.githubintegration.PublishCheckCommand;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evidence ingestion (durable-integration Req 4.1 to 4.10). One transaction per upload:
 *
 * <ol>
 *   <li>lock the run row ({@code SELECT … FOR UPDATE}), which serializes every upload of the run,
 *       and verify the upload token under the lock;
 *   <li>if the side is already stored: same digests → identical (nothing written); different → conflict;
 *   <li>insert the side upload;
 *   <li>if both sides are now stored and the run has no evaluation: evaluate with the {@code
 *       ExpectedComparison} built only from the registered run (never from the uploaded documents),
 *       insert the evaluation and enqueue one {@code PUBLISH_CHECK} command. For a run that a newer
 *       run of the pull request has superseded, the new outbox row is marked SUPERSEDED at once.
 * </ol>
 *
 * Any exception rolls back steps 3 and 4 together, so a failed upload leaves no side row, no
 * evaluation and no outbox row and can be retried. Nothing is ever updated or deleted in {@code
 * side_upload} or {@code evaluation}.
 */
@Service
class IngestionService {

  /** Outcome of one upload. */
  sealed interface Result {
    /** Unknown run or wrong token; deliberately indistinguishable. */
    record Unauthorized() implements Result {}

    /** The side is already stored with different bytes; the original is kept. */
    record Conflict() implements Result {}

    /** The side is already stored with the same bytes; nothing changed. */
    record Identical() implements Result {}

    /**
     * The side was stored.
     *
     * @param outcome the policy outcome if this upload completed the run and created its evaluation
     */
    record Stored(Optional<String> outcome) implements Result {}
  }

  private final RunRepository runs;
  private final SideUploadRepository sides;
  private final EvaluationRepository evaluations;
  private final CheckPublicationQueue publications;
  private final EvidenceEvaluator evaluator;

  IngestionService(
      RunRepository runs,
      SideUploadRepository sides,
      EvaluationRepository evaluations,
      CheckPublicationQueue publications,
      EvidenceEvaluator evaluator) {
    this.runs = runs;
    this.sides = sides;
    this.evaluations = evaluations;
    this.publications = publications;
    this.evaluator = evaluator;
  }

  /**
   * Whether {@code authorization} carries the upload token of the run, checked without a lock so
   * that unauthenticated requests are rejected before their parts are examined. {@link #ingest}
   * checks again under the run lock. An unknown run does the same hashing work as a known one.
   */
  @Transactional(readOnly = true)
  boolean authenticate(String runId, int attempt, String authorization) {
    Optional<String> stored = runs.findUploadTokenSha256(runId, attempt);
    return TokenAuth.matchesUploadToken(authorization, stored.orElse(null));
  }

  @Transactional
  Result ingest(String runId, int attempt, String authorization, Side side, byte[] scanResult, byte[] provenance) {
    Optional<RunRepository.StoredRun> locked = runs.findForUpdate(runId, attempt);
    if (!TokenAuth.matchesUploadToken(authorization, locked.map(RunRepository.StoredRun::uploadTokenSha256).orElse(null))) {
      return new Result.Unauthorized();
    }
    RunRepository.StoredRun run = locked.orElseThrow();
    String scanSha = sha256Hex(scanResult);
    String provenanceSha = sha256Hex(provenance);

    Optional<SideUploadRepository.Digests> existing = sides.findDigests(run.id(), side);
    if (existing.isPresent()) {
      return existing.get().equals(new SideUploadRepository.Digests(scanSha, provenanceSha))
          ? new Result.Identical()
          : new Result.Conflict();
    }
    sides.insert(run.id(), side, scanResult, scanSha, provenance, provenanceSha);

    Optional<SideUploadRepository.Documents> other = sides.findDocuments(run.id(), side.other());
    if (other.isEmpty() || evaluations.exists(run.id())) {
      return new Result.Stored(Optional.empty());
    }
    SideUploadRepository.Documents thisSide = new SideUploadRepository.Documents(scanResult, provenance);
    SideUploadRepository.Documents base = side == Side.BASE ? thisSide : other.get();
    SideUploadRepository.Documents head = side == Side.HEAD ? thisSide : other.get();

    RunRegistration r = run.registration();
    EvaluatedComparison evaluated =
        evaluator.evaluate(
            r.toRegisteredComparison(), base.scanResult(), base.provenance(), head.scanResult(), head.provenance());
    evaluations.insert(run.id(), evaluated);
    publications.enqueue(command(r, evaluated));
    if (run.superseded()) {
      // A newer run of the pull request exists: keep this evaluation as history, but never publish it.
      String keep =
          runs.findCurrentRun(r.repositoryId(), r.pullRequestNumber())
              .map(c -> PublishCheckCommand.externalIdFor(c.registration().runId(), c.registration().attempt()))
              .orElseThrow(() -> new IllegalStateException("superseded run without a current run"));
      publications.supersede(r.repositoryId(), r.pullRequestNumber(), keep);
    }
    return new Result.Stored(Optional.of(evaluated.outcome()));
  }

  /** The outbox command for the run: target and head SHA from the registration, content from the evaluation. */
  static PublishCheckCommand command(RunRegistration r, EvaluatedComparison e) {
    return new PublishCheckCommand(
        PublishCheckCommand.externalIdFor(r.runId(), r.attempt()),
        r.repositoryId(),
        r.repositoryFullName(),
        r.installationId(),
        r.pullRequestNumber(),
        r.headSha(),
        PublishCheckCommand.CHECK_NAME,
        e.checkStatus(),
        e.checkConclusion(),
        e.checkTitle(),
        e.checkSummary());
  }

  static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
