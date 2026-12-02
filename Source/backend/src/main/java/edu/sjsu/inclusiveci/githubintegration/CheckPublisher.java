package edu.sjsu.inclusiveci.githubintegration;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The outbox worker (durable-integration Req 5.2 to 5.9). {@link #runOnce} handles at most {@value
 * #BATCH_SIZE} due rows. Each row is claimed alone, in its own short transaction, with {@code FOR
 * UPDATE SKIP LOCKED}, and leased for {@link #LEASE} under a fresh lease token, so two publishers
 * never work on the same row and no transaction stays open during a GitHub call.
 *
 * <p>State machine for a claimed row:
 *
 * <ul>
 *   <li>run superseded ({@code superseded_at} set): SUPERSEDED, no call. Checked at the claim, again
 *       under the row lock before every GitHub call, and before a row becomes PUBLISHED.
 *   <li>has a check run ID: update. Ok → PUBLISHED; retryable or ambiguous → RETRY (an update is
 *       idempotent); permanent or not found → DEAD.
 *   <li>UNCERTAIN, or IN_PROGRESS with an expired lease (a create may have been sent before a
 *       crash), without an ID: list check runs by head SHA and check name and match {@code
 *       external_id}. Found → store the ID, then update; not found → create; failure → stays
 *       UNCERTAIN with backoff.
 *   <li>PENDING or RETRY without an ID: create. Ok → store the ID, PUBLISHED; ambiguous (or a 5xx)
 *       → UNCERTAIN; other retryable → RETRY; permanent → DEAD.
 * </ul>
 *
 * Retries wait {@code min(5 s × 2^(attempts−1), 10 min)}, or the server's {@code Retry-After} when
 * that is longer. A row that fails its {@value #MAX_ATTEMPTS}th attempt becomes DEAD with {@code
 * RETRIES_EXHAUSTED}; 401, 403, 404 and 422 make it DEAD at once with {@code HTTP_<status>}. Every
 * GitHub call and every transition without a call is appended to {@code check_publication_audit}
 * with action, HTTP status, outcome code, resulting state and time; never a body, token, header,
 * title or summary. Logs carry only row IDs, actions and codes.
 *
 * <p>A publisher whose lease was taken over (because it outlived {@link #LEASE}) still audits its
 * call but never changes the row; the new holder reconciles by {@code external_id}.
 */
final class CheckPublisher {

  static final Duration LEASE = Duration.ofMinutes(2);
  static final int MAX_ATTEMPTS = 8;
  static final int BATCH_SIZE = 10;
  static final Duration BASE_DELAY = Duration.ofSeconds(5);
  static final Duration MAX_DELAY = Duration.ofMinutes(10);

  static final String RETRIES_EXHAUSTED = "RETRIES_EXHAUSTED";

  private static final Logger log = LoggerFactory.getLogger(CheckPublisher.class);

  /** The GitHub call a step makes, named as in the audit table. */
  enum Step {
    RECONCILE("LIST"),
    CREATE("CREATE"),
    UPDATE("UPDATE");

    final String action;

    Step(String action) {
      this.action = action;
    }
  }

  private static final String COLUMNS =
      "id, state, attempts, check_run_id, superseded_at IS NOT NULL AS superseded, lease_token, "
          + "installation_id, repository_full_name, head_sha, check_name, external_id, check_status, "
          + "conclusion, title, summary";

  private static final String SELECT_DUE =
      "SELECT " + COLUMNS + " FROM check_publication "
          + "WHERE (state IN ('PENDING','RETRY','UNCERTAIN') AND next_attempt_at <= :now) "
          + "OR (state = 'IN_PROGRESS' AND lease_until <= :now) "
          + "ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED";

  private record Row(
      long id,
      String state,
      int attempts,
      Long checkRunId,
      boolean superseded,
      UUID leaseToken,
      CheckRunPayload payload) {}

  /** A row this publisher holds: its lease token, the first step and what to send. */
  private record Lease(long id, UUID token, Step step, Long checkRunId, CheckRunPayload payload) {}

  /** What to do after a call: stop, or make the next call. */
  private record Next(Step step, Long checkRunId) {
    static final Next STOP = new Next(null, null);
  }

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final GitHubClient github;

  CheckPublisher(JdbcClient jdbc, PlatformTransactionManager transactionManager, GitHubClient github) {
    this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    this.tx = new TransactionTemplate(Objects.requireNonNull(transactionManager, "transactionManager"));
    this.github = Objects.requireNonNull(github, "github");
  }

  /**
   * Handles up to {@value #BATCH_SIZE} rows that are due at {@code now}: PENDING, RETRY or UNCERTAIN
   * rows whose {@code next_attempt_at} has passed, and IN_PROGRESS rows whose lease has expired.
   *
   * @return the number of rows claimed
   */
  int runOnce(Instant now) {
    Objects.requireNonNull(now, "now");
    int claimed = 0;
    while (claimed < BATCH_SIZE) {
      Optional<Optional<Lease>> next = Objects.requireNonNull(tx.execute(s -> claimNext(now)));
      if (next.isEmpty()) break;
      claimed++;
      next.get().ifPresent(lease -> publish(lease, now));
    }
    return claimed;
  }

  /**
   * Claims the next due row. Empty when nothing is due; an empty inner value when the row was
   * finished during the claim (SUPERSEDED, or DEAD after too many expired leases).
   */
  private Optional<Optional<Lease>> claimNext(Instant now) {
    List<Row> due = jdbc.sql(SELECT_DUE).param("now", at(now)).query(CheckPublisher::row).list();
    if (due.isEmpty()) return Optional.empty();
    Row r = due.get(0);
    if (r.superseded()) {
      markFinal(r.id(), "SUPERSEDED", now);
      audit(r.id(), now, "SUPERSEDE", null, "RUN_SUPERSEDED", "SUPERSEDED");
      return Optional.of(Optional.empty());
    }
    boolean uncertain = "UNCERTAIN".equals(r.state());
    if ("IN_PROGRESS".equals(r.state())) {
      // The previous holder stopped mid-call; a create may have reached GitHub.
      uncertain = true;
      if (r.attempts() >= MAX_ATTEMPTS) {
        markDead(r.id(), RETRIES_EXHAUSTED, now);
        audit(r.id(), now, "LEASE_EXPIRED", null, "LEASE_EXPIRED", "DEAD");
        log.warn("check publication {}: lease expired after {} attempts; DEAD", r.id(), r.attempts());
        return Optional.of(Optional.empty());
      }
      jdbc.sql("UPDATE check_publication SET last_error_code = 'LEASE_EXPIRED' WHERE id = :id")
          .param("id", r.id())
          .update();
      audit(r.id(), now, "LEASE_EXPIRED", null, "LEASE_EXPIRED", "UNCERTAIN");
      log.info("check publication {}: lease expired; reconciling before any create", r.id());
    }
    UUID token = UUID.randomUUID();
    jdbc.sql(
            "UPDATE check_publication SET state = 'IN_PROGRESS', lease_until = :lease, lease_token = :token, "
                + "attempts = attempts + 1, updated_at = :now WHERE id = :id")
        .param("lease", at(now.plus(LEASE)))
        .param("token", token)
        .param("now", at(now))
        .param("id", r.id())
        .update();
    Step step = r.checkRunId() != null ? Step.UPDATE : uncertain ? Step.RECONCILE : Step.CREATE;
    return Optional.of(Optional.of(new Lease(r.id(), token, step, r.checkRunId(), r.payload())));
  }

  /** Makes at most two calls (list, then create or update), each preceded by a check under the row lock. */
  private void publish(Lease lease, Instant now) {
    Step step = lease.step();
    Long checkRunId = lease.checkRunId();
    while (step != null) {
      if (!Boolean.TRUE.equals(tx.execute(s -> mayCall(lease, now)))) return;
      Step current = step;
      Long id = checkRunId;
      GitHubOutcome outcome = call(lease.id(), current, id, lease.payload());
      Next next = Objects.requireNonNull(tx.execute(s -> record(lease, current, outcome, now)));
      step = next.step();
      checkRunId = next.checkRunId();
    }
  }

  /** Under the row lock: the lease is still ours and the run is not superseded (else SUPERSEDED). */
  private boolean mayCall(Lease lease, Instant now) {
    Row r = lock(lease.id());
    if (!owns(r, lease)) {
      log.warn("check publication {}: lease taken over; not calling GitHub", lease.id());
      return false;
    }
    if (r.superseded()) {
      markFinal(r.id(), "SUPERSEDED", now);
      audit(r.id(), now, "SUPERSEDE", null, "RUN_SUPERSEDED", "SUPERSEDED");
      return false;
    }
    return true;
  }

  private GitHubOutcome call(long publicationId, Step step, Long checkRunId, CheckRunPayload payload) {
    GitHubOutcome outcome;
    try {
      outcome = switch (step) {
        case RECONCILE -> github.findByExternalId(payload);
        case CREATE -> github.create(payload);
        case UPDATE -> github.update(checkRunId, payload);
      };
    } catch (RuntimeException e) {
      // Only the exception type is logged; a message could carry request or response details.
      log.warn("check publication {}: {} failed with {}", publicationId, step.action, e.getClass().getName());
      outcome = null;
    }
    if (outcome == null) {
      return step == Step.CREATE
          ? new GitHubOutcome.Ambiguous(GitHubOutcome.Ambiguous.Reason.CLIENT_FAILURE)
          : GitHubOutcome.Retryable.noResponse();
    }
    return outcome;
  }

  /** Under the row lock: audits the call and moves the row to its next state. */
  private Next record(Lease lease, Step step, GitHubOutcome outcome, Instant now) {
    Row r = lock(lease.id());
    String code = step == Step.RECONCILE && outcome instanceof GitHubOutcome.Ok ? "FOUND" : outcome.code();
    if (!owns(r, lease)) {
      audit(r.id(), now, step.action, outcome.httpStatus(), code, r.state());
      log.warn("check publication {}: lease taken over during {}; result {} not applied", r.id(), step.action, code);
      return Next.STOP;
    }
    switch (step) {
      case RECONCILE -> {
        if (outcome instanceof GitHubOutcome.Ok ok) {
          storeCheckRunId(r.id(), ok.checkRunId(), now);
          audit(r.id(), now, step.action, outcome.httpStatus(), code, "IN_PROGRESS");
          return new Next(Step.UPDATE, ok.checkRunId());
        }
        if (outcome instanceof GitHubOutcome.NotFound) {
          audit(r.id(), now, step.action, outcome.httpStatus(), code, "IN_PROGRESS");
          return new Next(Step.CREATE, null);
        }
        if (outcome instanceof GitHubOutcome.Permanent) return dead(r, step, outcome, outcome.code(), now);
        return retry(r, step, outcome, "UNCERTAIN", now);
      }
      case CREATE -> {
        if (outcome instanceof GitHubOutcome.Ok ok) {
          storeCheckRunId(r.id(), ok.checkRunId(), now);
          return succeeded(r, step, now);
        }
        if (outcome instanceof GitHubOutcome.Ambiguous) return retry(r, step, outcome, "UNCERTAIN", now);
        if (outcome instanceof GitHubOutcome.Retryable re) {
          // A 5xx answers a request GitHub received; the check run may exist.
          return retry(r, step, outcome, re.status() >= 500 ? "UNCERTAIN" : "RETRY", now);
        }
        return dead(r, step, outcome, outcome.code(), now);
      }
      case UPDATE -> {
        if (outcome instanceof GitHubOutcome.Ok) return succeeded(r, step, now);
        if (outcome instanceof GitHubOutcome.Retryable || outcome instanceof GitHubOutcome.Ambiguous) {
          return retry(r, step, outcome, "RETRY", now);
        }
        return dead(r, step, outcome, outcome.code(), now);
      }
    }
    throw new IllegalStateException("unknown step");
  }

  private Next succeeded(Row r, Step step, Instant now) {
    // Never mark a superseded run PUBLISHED, even if GitHub already accepted the request.
    String state = r.superseded() ? "SUPERSEDED" : "PUBLISHED";
    markFinal(r.id(), state, now);
    audit(r.id(), now, step.action, null, "OK", state);
    return Next.STOP;
  }

  private Next retry(Row r, Step step, GitHubOutcome outcome, String state, Instant now) {
    if (r.superseded()) {
      markFinal(r.id(), "SUPERSEDED", now);
      audit(r.id(), now, step.action, outcome.httpStatus(), outcome.code(), "SUPERSEDED");
      return Next.STOP;
    }
    if (r.attempts() >= MAX_ATTEMPTS) {
      return dead(r, step, outcome, RETRIES_EXHAUSTED, now);
    }
    Duration retryAfter = outcome instanceof GitHubOutcome.Retryable re ? re.retryAfter() : null;
    Instant nextAttempt = now.plus(delay(r.attempts(), retryAfter));
    jdbc.sql(
            "UPDATE check_publication SET state = :state, next_attempt_at = :next, last_error_code = :code, "
                + "lease_until = NULL, lease_token = NULL, updated_at = :now WHERE id = :id")
        .param("state", state)
        .param("next", at(nextAttempt))
        .param("code", outcome.code())
        .param("now", at(now))
        .param("id", r.id())
        .update();
    audit(r.id(), now, step.action, outcome.httpStatus(), outcome.code(), state);
    log.info("check publication {}: {} returned {}; {} until {}", r.id(), step.action, outcome.code(), state, nextAttempt);
    return Next.STOP;
  }

  private Next dead(Row r, Step step, GitHubOutcome outcome, String errorCode, Instant now) {
    markDead(r.id(), errorCode, now);
    audit(r.id(), now, step.action, outcome.httpStatus(), outcome.code(), "DEAD");
    log.warn("check publication {}: {} returned {}; DEAD with {}", r.id(), step.action, outcome.code(), errorCode);
    return Next.STOP;
  }

  /**
   * Retry delay after the {@code attempts}th failed attempt: {@code min(5 s × 2^(attempts−1), 10
   * min)}, or {@code retryAfter} when that is longer.
   */
  static Duration delay(int attempts, Duration retryAfter) {
    int exponent = Math.min(Math.max(attempts - 1, 0), 20);
    Duration backoff = BASE_DELAY.multipliedBy(1L << exponent);
    if (backoff.compareTo(MAX_DELAY) > 0) backoff = MAX_DELAY;
    return retryAfter != null && retryAfter.compareTo(backoff) > 0 ? retryAfter : backoff;
  }

  private static boolean owns(Row r, Lease lease) {
    return "IN_PROGRESS".equals(r.state()) && lease.token().equals(r.leaseToken());
  }

  private Row lock(long id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM check_publication WHERE id = :id FOR UPDATE")
        .param("id", id)
        .query(CheckPublisher::row)
        .single();
  }

  private void storeCheckRunId(long id, long checkRunId, Instant now) {
    jdbc.sql("UPDATE check_publication SET check_run_id = :checkRunId, updated_at = :now WHERE id = :id")
        .param("checkRunId", checkRunId)
        .param("now", at(now))
        .param("id", id)
        .update();
  }

  private void markFinal(long id, String state, Instant now) {
    jdbc.sql(
            "UPDATE check_publication SET state = :state, lease_until = NULL, lease_token = NULL, "
                + "updated_at = :now WHERE id = :id")
        .param("state", state)
        .param("now", at(now))
        .param("id", id)
        .update();
  }

  private void markDead(long id, String errorCode, Instant now) {
    jdbc.sql(
            "UPDATE check_publication SET state = 'DEAD', last_error_code = :code, lease_until = NULL, "
                + "lease_token = NULL, updated_at = :now WHERE id = :id")
        .param("code", errorCode)
        .param("now", at(now))
        .param("id", id)
        .update();
  }

  private void audit(long id, Instant now, String action, Integer httpStatus, String outcomeCode, String stateAfter) {
    jdbc.sql(
            "INSERT INTO check_publication_audit (publication_id, at, action, http_status, outcome_code, state_after) "
                + "VALUES (:id, :at, :action, :http, :code, :state)")
        .param("id", id)
        .param("at", at(now))
        .param("action", action)
        .param("http", httpStatus, Types.INTEGER)
        .param("code", outcomeCode)
        .param("state", stateAfter)
        .update();
  }

  private static Row row(ResultSet rs, int rowNum) throws SQLException {
    return new Row(
        rs.getLong("id"),
        rs.getString("state"),
        rs.getInt("attempts"),
        rs.getObject("check_run_id", Long.class),
        rs.getBoolean("superseded"),
        rs.getObject("lease_token", UUID.class),
        new CheckRunPayload(
            rs.getLong("installation_id"),
            rs.getString("repository_full_name"),
            rs.getString("head_sha"),
            rs.getString("check_name"),
            rs.getString("external_id"),
            rs.getString("check_status"),
            rs.getString("conclusion"),
            rs.getString("title"),
            rs.getString("summary")));
  }

  private static OffsetDateTime at(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
}
