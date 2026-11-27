package edu.sjsu.inclusiveci.githubintegration;

import static edu.sjsu.inclusiveci.githubintegration.FakeGitHubClient.after;
import static edu.sjsu.inclusiveci.githubintegration.FakeGitHubClient.crashBeforeSend;
import static edu.sjsu.inclusiveci.githubintegration.FakeGitHubClient.createThenCrash;
import static edu.sjsu.inclusiveci.githubintegration.FakeGitHubClient.createThenRespond;
import static edu.sjsu.inclusiveci.githubintegration.FakeGitHubClient.respond;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.DatabaseSpringTest;
import edu.sjsu.inclusiveci.DatabaseTestSupport;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Ambiguous;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Ambiguous.Reason;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Permanent;
import edu.sjsu.inclusiveci.githubintegration.GitHubOutcome.Retryable;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P1 to P10 and P12: the check publisher against the real PostgreSQL test database with a
 * deterministic fake GitHub (Req 5.1 to 5.9). Every test starts from an empty outbox and passes
 * explicit times to {@link CheckPublisher#runOnce}, so backoff and leases are checked exactly.
 */
class CheckPublisherTest extends DatabaseSpringTest {

  private static final String MARKER = "SUMMARY-MARKER-5d2e";

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactionManager;
  @Autowired TransactionTemplate tx;
  @Autowired CheckPublicationQueue queue;

  private FakeGitHubClient github;
  private CheckPublisher publisher;

  @BeforeEach
  void emptyOutbox() throws SQLException {
    try (Connection c = DatabaseTestSupport.migratorConnection(); Statement s = c.createStatement()) {
      s.execute("TRUNCATE " + DatabaseTestSupport.SCHEMA + ".check_publication_audit, "
          + DatabaseTestSupport.SCHEMA + ".check_publication");
    }
    github = new FakeGitHubClient();
    publisher = new CheckPublisher(jdbc, transactionManager, github);
  }

  // ---- P1, P2

  @Test
  void p1_pendingRowIsCreatedOnceWithTheStoredPayloadAndPublished() {
    PublishCheckCommand c = enqueue("failure");
    Instant t0 = due();
    assertEquals(1, publisher.runOnce(t0));

    assertEquals(List.of("CREATE"), github.actions());
    CheckRunPayload sent = github.calls().get(0).payload();
    assertEquals(c.headSha(), sent.headSha());
    assertEquals("InclusiveCI accessibility", sent.checkName());
    assertEquals(c.externalId(), sent.externalId());
    assertEquals("completed", sent.status());
    assertEquals("failure", sent.conclusion());
    assertEquals(c.title(), sent.title());
    assertEquals(c.summary(), sent.summary());
    assertEquals("octo-org/web-app", sent.repositoryFullName());
    assertEquals(77L, sent.installationId());

    Map<String, Object> row = row(c);
    assertEquals("PUBLISHED", row.get("state"));
    assertEquals(github.runs(c.externalId()).get(0).id(), row.get("check_run_id"));
    assertEquals(1, row.get("attempts"));
    assertNull(row.get("lease_until"));
    assertNull(row.get("lease_token"));
  }

  @Test
  void p2_repeatedPublicationMakesNoFurtherCalls() {
    PublishCheckCommand c = enqueue("success");
    Instant t0 = due();
    publisher.runOnce(t0);
    assertEquals(Boolean.FALSE, tx.execute(s -> queue.enqueue(c))); // a repeated command adds no row
    assertEquals(0, publisher.runOnce(t0.plus(Duration.ofDays(1))));
    assertEquals(0, new CheckPublisher(jdbc, transactionManager, github).runOnce(t0.plus(Duration.ofDays(2))));
    assertEquals(List.of("CREATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
    assertEquals("PUBLISHED", state(c));
  }

  // ---- P3

  @Test
  void p3_rateLimitHonorsRetryAfterThenSucceeds() {
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(respond(new Retryable(429, Duration.ofSeconds(120))));
    Instant t0 = due();
    publisher.runOnce(t0);
    Map<String, Object> row = row(c);
    assertEquals("RETRY", row.get("state"));
    assertEquals("HTTP_429", row.get("last_error_code"));
    assertEquals(t0.plusSeconds(120), nextAttempt(c));
    assertNull(row.get("lease_until"));

    assertEquals(0, publisher.runOnce(t0.plusSeconds(119)));
    assertEquals(1, publisher.runOnce(t0.plusSeconds(120)));
    assertEquals("PUBLISHED", state(c));
    assertEquals(List.of("CREATE", "CREATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
  }

  @Test
  void p3_updateRetriesAfter503AndTimeoutWithExponentialBackoff() {
    PublishCheckCommand c = enqueue("failure");
    long id = withExistingCheckRun(c);
    github.onUpdate(respond(new Retryable(503, null)), respond(Retryable.noResponse()));
    Instant t0 = due();

    publisher.runOnce(t0);
    assertEquals("RETRY", state(c));
    assertEquals("HTTP_503", row(c).get("last_error_code"));
    assertEquals(t0.plusSeconds(5), nextAttempt(c)); // 5 s × 2^0

    assertEquals(0, publisher.runOnce(t0.plusSeconds(4)));
    publisher.runOnce(t0.plusSeconds(5));
    assertEquals("RETRY", state(c));
    assertEquals("NO_RESPONSE", row(c).get("last_error_code"));
    assertEquals(t0.plusSeconds(15), nextAttempt(c)); // 5 s × 2^1 after the second attempt

    publisher.runOnce(t0.plusSeconds(15));
    assertEquals("PUBLISHED", state(c));
    assertEquals(id, row(c).get("check_run_id"));
    assertEquals(List.of("UPDATE", "UPDATE", "UPDATE"), github.actions());
    github.calls().forEach(call -> assertEquals(id, call.checkRunId()));
  }

  @Test
  void p3_backoffIsCappedAndRetryAfterWinsOnlyWhenLonger() {
    assertEquals(Duration.ofSeconds(5), CheckPublisher.delay(1, null));
    assertEquals(Duration.ofSeconds(320), CheckPublisher.delay(7, null));
    assertEquals(Duration.ofMinutes(10), CheckPublisher.delay(8, null)); // 640 s capped
    assertEquals(Duration.ofMinutes(10), CheckPublisher.delay(30, null));
    assertEquals(Duration.ofSeconds(120), CheckPublisher.delay(1, Duration.ofSeconds(120)));
    assertEquals(Duration.ofSeconds(40), CheckPublisher.delay(4, Duration.ofSeconds(1)));
    assertEquals(Duration.ofHours(1), CheckPublisher.delay(8, Duration.ofHours(1)));
  }

  // ---- P4, P5

  @Test
  void p4_ambiguousCreateIsReconciledByExternalIdWithoutASecondCreate() {
    PublishCheckCommand c = enqueue("failure");
    // Another attempt's check run on the same head SHA and name must not be adopted.
    github.store(new CheckRunPayload(77, "octo-org/web-app", c.headSha(), PublishCheckCommand.CHECK_NAME,
        "inclusiveci:" + UUID.randomUUID() + ":1", "completed", "success", "t", "s"));
    github.onCreate(createThenRespond(new Ambiguous(Reason.TIMEOUT)));
    Instant t0 = due();

    publisher.runOnce(t0);
    Map<String, Object> row = row(c);
    assertEquals("UNCERTAIN", row.get("state"));
    assertEquals("TIMEOUT", row.get("last_error_code"));
    assertNull(row.get("check_run_id"));
    assertEquals(t0.plusSeconds(5), nextAttempt(c));

    publisher.runOnce(t0.plusSeconds(5));
    long created = github.runs(c.externalId()).get(0).id();
    assertEquals(List.of("CREATE", "LIST", "UPDATE"), github.actions());
    assertEquals(1, github.creates(c.externalId()));
    assertEquals(1, github.runs(c.externalId()).size());
    assertEquals("PUBLISHED", state(c));
    assertEquals(created, row(c).get("check_run_id"));
    FakeGitHubClient.Call update = github.calls().get(2);
    assertEquals(created, update.checkRunId());
    assertEquals("failure", update.payload().conclusion());
    assertEquals("completed", update.payload().status());
  }

  @Test
  void p4_serverErrorAfterACreateWasSentIsTreatedAsUncertain() {
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(createThenRespond(new Retryable(502, null)));
    Instant t0 = due();
    publisher.runOnce(t0);
    assertEquals("UNCERTAIN", state(c));
    assertEquals("HTTP_502", row(c).get("last_error_code"));
    publisher.runOnce(t0.plusSeconds(5));
    assertEquals(List.of("CREATE", "LIST", "UPDATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
    assertEquals("PUBLISHED", state(c));
  }

  @Test
  void p5_ambiguousCreateWithNoMatchIsCreatedExactlyOnceMore() {
    PublishCheckCommand c = enqueue("success");
    github.onCreate(respond(new Ambiguous(Reason.CONNECTION_ERROR)));
    github.onList(respond(Retryable.noResponse())); // the first reconcile itself fails
    Instant t0 = due();

    publisher.runOnce(t0);
    assertEquals("UNCERTAIN", state(c));
    publisher.runOnce(t0.plusSeconds(5));
    assertEquals("UNCERTAIN", state(c)); // still no create without a successful reconcile
    assertEquals(t0.plusSeconds(15), nextAttempt(c));
    publisher.runOnce(t0.plusSeconds(15));

    assertEquals(List.of("CREATE", "LIST", "LIST", "CREATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
    assertEquals("PUBLISHED", state(c));
    assertEquals(github.runs(c.externalId()).get(0).id(), row(c).get("check_run_id"));
    assertEquals(3, row(c).get("attempts"));
  }

  // ---- P6

  @Test
  void p6_crashAfterCreateIsRecoveredByARestartedPublisherWithoutASecondCreate() {
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(createThenCrash());
    Instant t0 = due();
    assertThrows(FakeGitHubClient.SimulatedCrash.class, () -> publisher.runOnce(t0));
    Map<String, Object> row = row(c);
    assertEquals("IN_PROGRESS", row.get("state"));
    assertEquals(t0.plus(CheckPublisher.LEASE), ((Timestamp) row.get("lease_until")).toInstant());

    CheckPublisher restarted = restartedPublisher();
    assertEquals(0, restarted.runOnce(t0.plusSeconds(119))); // lease still held
    assertEquals(1, restarted.runOnce(t0.plus(CheckPublisher.LEASE)));

    assertEquals(List.of("CREATE", "LIST", "UPDATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
    assertEquals("PUBLISHED", state(c));
    assertEquals(github.runs(c.externalId()).get(0).id(), row(c).get("check_run_id"));
    assertEquals(
        List.of("LEASE_EXPIRED:LEASE_EXPIRED:UNCERTAIN", "LIST:FOUND:IN_PROGRESS", "UPDATE:OK:PUBLISHED"),
        auditTrail(c));
  }

  @Test
  void p6_crashBeforeSendIsReconciledThenCreatedOnce() {
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(crashBeforeSend());
    Instant t0 = due();
    assertThrows(FakeGitHubClient.SimulatedCrash.class, () -> publisher.runOnce(t0));
    restartedPublisher().runOnce(t0.plus(CheckPublisher.LEASE));
    assertEquals(List.of("CREATE", "LIST", "CREATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
    assertEquals("PUBLISHED", state(c));
  }

  // ---- P7

  @Test
  void p7_terminalClientErrorsAreDeadWithoutRetry() {
    List<PublishCheckCommand> commands = new ArrayList<>();
    for (int status : new int[] {401, 403, 404, 422}) {
      commands.add(enqueue("failure"));
      github.onCreate(respond(new Permanent(status)));
    }
    Instant t0 = due();
    assertEquals(4, publisher.runOnce(t0));
    assertEquals(0, publisher.runOnce(t0.plus(Duration.ofDays(1))));
    assertEquals(4, github.count("CREATE"));
    Set<String> codes = new java.util.HashSet<>();
    for (PublishCheckCommand c : commands) {
      Map<String, Object> row = row(c);
      assertEquals("DEAD", row.get("state"));
      assertEquals(1, row.get("attempts"));
      codes.add((String) row.get("last_error_code"));
    }
    assertEquals(Set.of("HTTP_401", "HTTP_403", "HTTP_404", "HTTP_422"), codes);
  }

  @Test
  void p7_updateOfAMissingCheckRunIsDead() {
    PublishCheckCommand c = enqueue("failure");
    jdbc.sql("UPDATE check_publication SET check_run_id = 424242 WHERE external_id = :e")
        .param("e", c.externalId()).update(); // the fake has no such check run: 404
    Instant t0 = due();
    publisher.runOnce(t0);
    assertEquals("DEAD", state(c));
    assertEquals("HTTP_404", row(c).get("last_error_code"));
    assertEquals(0, publisher.runOnce(t0.plus(Duration.ofDays(1))));
    assertEquals(List.of("UPDATE"), github.actions());
  }

  // ---- P8

  @Test
  void p8_eightRetryableFailuresMakeTheRowDead() {
    PublishCheckCommand c = enqueue("failure");
    for (int i = 0; i < 8; i++) github.onCreate(respond(new Retryable(429, null)));
    Instant t = due();
    List<Long> waits = new ArrayList<>();
    for (int attempt = 1; attempt <= 8; attempt++) {
      assertEquals(1, publisher.runOnce(t), "attempt " + attempt);
      if (attempt < 8) {
        Instant next = nextAttempt(c);
        waits.add(Duration.between(t, next).toSeconds());
        t = next;
      }
    }
    assertEquals(List.of(5L, 10L, 20L, 40L, 80L, 160L, 320L), waits);
    Map<String, Object> row = row(c);
    assertEquals("DEAD", row.get("state"));
    assertEquals("RETRIES_EXHAUSTED", row.get("last_error_code"));
    assertEquals(8, row.get("attempts"));
    assertEquals(8, github.count("CREATE"));
    assertEquals(0, publisher.runOnce(t.plus(Duration.ofDays(1))));
    List<String> trail = auditTrail(c);
    assertEquals(8, trail.size());
    assertEquals("CREATE:HTTP_429:DEAD", trail.get(7));
  }

  @Test
  void p8_repeatedlyExpiredLeasesAlsoEndDead() {
    PublishCheckCommand c = enqueue("failure");
    jdbc.sql("UPDATE check_publication SET state = 'IN_PROGRESS', attempts = 8, lease_until = :l "
            + "WHERE external_id = :e")
        .param("l", Timestamp.from(Instant.now().minusSeconds(1))).param("e", c.externalId()).update();
    assertEquals(1, publisher.runOnce(due()));
    assertEquals("DEAD", state(c));
    assertEquals("RETRIES_EXHAUSTED", row(c).get("last_error_code"));
    assertTrue(github.calls().isEmpty());
  }

  // ---- P9

  @Test
  void p9_concurrentPublishersNeverClaimTheSameRow() throws Exception {
    github.latency(Duration.ofMillis(5));
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 5; round++) {
        List<PublishCheckCommand> commands = new ArrayList<>();
        for (int i = 0; i < 25; i++) commands.add(enqueue("failure"));
        Instant t = due();
        CyclicBarrier start = new CyclicBarrier(2);
        AtomicInteger claimed = new AtomicInteger();
        List<Future<?>> workers = new ArrayList<>();
        for (int w = 0; w < 2; w++) {
          CheckPublisher worker = new CheckPublisher(jdbc, transactionManager, github);
          workers.add(pool.submit(() -> {
            start.await(10, TimeUnit.SECONDS);
            int n;
            while ((n = worker.runOnce(t)) > 0) claimed.addAndGet(n);
            return null;
          }));
        }
        for (Future<?> f : workers) f.get(60, TimeUnit.SECONDS);
        assertEquals(25, claimed.get(), "round " + round);
        for (PublishCheckCommand c : commands) {
          assertEquals(1, github.creates(c.externalId()), c.externalId());
          assertEquals("PUBLISHED", state(c));
          assertEquals(1, row(c).get("attempts"));
        }
      }
      assertEquals(125, github.count("CREATE"));
      assertEquals(125, github.calls().size());
    } finally {
      pool.shutdownNow();
    }
  }

  // ---- P10

  @Test
  void p10_supersededRowIsNeverPublished() {
    PublishCheckCommand c = enqueue("failure");
    supersede(c);
    assertEquals("SUPERSEDED", state(c));
    assertEquals(0, publisher.runOnce(due()));
    assertTrue(github.calls().isEmpty());
  }

  @Test
  void p10_rowSupersededWhileInProgressIsMarkedSupersededWithoutACall() {
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(crashBeforeSend());
    Instant t0 = due();
    assertThrows(FakeGitHubClient.SimulatedCrash.class, () -> publisher.runOnce(t0));
    supersede(c); // IN_PROGRESS: flagged, state kept for its publisher
    assertEquals("IN_PROGRESS", state(c));
    assertEquals(1, publisher.runOnce(t0.plus(CheckPublisher.LEASE)));
    assertEquals("SUPERSEDED", state(c));
    assertEquals(List.of("CREATE"), github.actions()); // only the crashed call
    assertEquals(List.of("SUPERSEDE:RUN_SUPERSEDED:SUPERSEDED"), auditTrail(c));
  }

  @Test
  void p10_supersessionDuringReconcileStopsTheCreate() {
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(respond(new Ambiguous(Reason.TIMEOUT)));
    github.onList(after(() -> supersede(c)));
    Instant t0 = due();
    publisher.runOnce(t0);
    publisher.runOnce(t0.plusSeconds(5));
    assertEquals(List.of("CREATE", "LIST"), github.actions());
    assertEquals("SUPERSEDED", state(c));
  }

  @Test
  void p10_supersessionDuringTheCreateIsNotMarkedPublished() {
    PublishCheckCommand c = enqueue("failure");
    // Runs in its own transaction while the call is in flight: the publisher holds no row lock.
    github.onCreate(after(() -> supersede(c)));
    publisher.runOnce(due());
    Map<String, Object> row = row(c);
    assertEquals("SUPERSEDED", row.get("state"));
    assertEquals(github.runs(c.externalId()).get(0).id(), row.get("check_run_id"));
    assertEquals(List.of("CREATE:OK:SUPERSEDED"), auditTrail(c));
  }

  // ---- P12

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void p12_auditHasOneRowPerCallAndNoSecretsOrPayloads(CapturedOutput output) {
    String secret = "ghs_SECRET_TOKEN_MARKER_77";
    PublishCheckCommand c = enqueue("failure");
    github.onCreate(
        (gh, call) -> {
          gh.store(call.payload());
          throw new IllegalStateException("Authorization: token " + secret + " body {\"id\":1}");
        },
        respond(new Retryable(429, Duration.ofSeconds(30))));
    Instant t0 = due();
    publisher.runOnce(t0); // exception after a possible create → UNCERTAIN
    assertEquals("UNCERTAIN", state(c));
    assertEquals("CLIENT_FAILURE", row(c).get("last_error_code"));
    publisher.runOnce(t0.plusSeconds(5)); // reconcile finds it, update succeeds

    assertEquals(List.of("CREATE", "LIST", "UPDATE"), github.actions());
    assertEquals(1, github.runs(c.externalId()).size());
    List<Map<String, Object>> audit = audit(c);
    assertEquals(github.calls().size(), audit.size());
    assertEquals(
        List.of("CREATE:CLIENT_FAILURE:UNCERTAIN", "LIST:FOUND:IN_PROGRESS", "UPDATE:OK:PUBLISHED"),
        auditTrail(c));
    assertEquals(t0, ((Timestamp) audit.get(0).get("at")).toInstant());
    assertEquals(t0.plusSeconds(5), ((Timestamp) audit.get(2).get("at")).toInstant());
    assertEquals(
        Set.of("id", "publication_id", "at", "action", "http_status", "outcome_code", "state_after"),
        audit.get(0).keySet());
    for (Map<String, Object> a : audit) {
      for (Object v : a.values()) {
        String s = String.valueOf(v);
        assertFalse(s.contains(secret) || s.contains(MARKER) || s.contains("body"), s);
      }
    }
    Map<String, Object> row = row(c);
    for (Map.Entry<String, Object> e : row.entrySet()) {
      if (e.getKey().equals("summary")) continue; // the summary is the stored Check content
      assertFalse(String.valueOf(e.getValue()).contains(secret), e.getKey());
    }
    assertFalse(output.getAll().contains(secret), "secret in logs");
    assertFalse(output.getAll().contains(MARKER), "summary in logs");
    assertTrue(output.getAll().contains("check publication"), "publisher logged nothing");

    // The HTTP status of a rate-limited call is kept.
    PublishCheckCommand limited = enqueue("success");
    publisher.runOnce(due());
    assertEquals(429, audit(limited).get(0).get("http_status"));
    assertEquals("CREATE:HTTP_429:RETRY", auditTrail(limited).get(0));
  }

  // ---- helpers

  private PublishCheckCommand enqueue(String conclusion) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    byte[] sha = new byte[20];
    r.nextBytes(sha);
    PublishCheckCommand c = new PublishCheckCommand(
        PublishCheckCommand.externalIdFor(UUID.randomUUID().toString(), 1),
        r.nextLong(1, 1_000_000_000_000L), "octo-org/web-app", 77, r.nextInt(1, 1_000_000),
        HexFormat.of().formatHex(sha), PublishCheckCommand.CHECK_NAME, "completed", conclusion,
        "InclusiveCI: " + conclusion, "Summary " + MARKER);
    assertEquals(Boolean.TRUE, tx.execute(s -> queue.enqueue(c)));
    return c;
  }

  /** A time at which every row enqueued so far is due (rows default to the database's now()). */
  private static Instant due() {
    return Instant.now().truncatedTo(ChronoUnit.MILLIS).plusSeconds(1);
  }

  /** Gives the row a check run ID that exists on the fake GitHub side. */
  private long withExistingCheckRun(PublishCheckCommand c) {
    long id = github.store(new CheckRunPayload(c.installationId(), c.repositoryFullName(), c.headSha(),
        c.checkName(), c.externalId(), "completed", c.conclusion(), c.title(), c.summary())).id();
    jdbc.sql("UPDATE check_publication SET check_run_id = :id WHERE external_id = :e")
        .param("id", id).param("e", c.externalId()).update();
    return id;
  }

  /** A newer run of the pull request is registered, in its own transaction. */
  private void supersede(PublishCheckCommand c) {
    String newer = PublishCheckCommand.externalIdFor(UUID.randomUUID().toString(), 1);
    tx.executeWithoutResult(s -> queue.supersede(c.repositoryId(), c.pullRequestNumber(), newer));
  }

  /** A publisher with its own unpooled connections, as after a process restart. */
  private CheckPublisher restartedPublisher() {
    DataSource ds = DatabaseTestSupport.newAppDataSource();
    return new CheckPublisher(JdbcClient.create(ds), new DataSourceTransactionManager(ds), github);
  }

  private Map<String, Object> row(PublishCheckCommand c) {
    return jdbc.sql("SELECT * FROM check_publication WHERE external_id = :e")
        .param("e", c.externalId()).query().singleRow();
  }

  private String state(PublishCheckCommand c) {
    return (String) row(c).get("state");
  }

  private Instant nextAttempt(PublishCheckCommand c) {
    Object v = row(c).get("next_attempt_at");
    assertNotNull(v);
    return ((Timestamp) v).toInstant();
  }

  private List<Map<String, Object>> audit(PublishCheckCommand c) {
    return jdbc.sql(
            "SELECT a.* FROM check_publication_audit a JOIN check_publication p ON p.id = a.publication_id "
                + "WHERE p.external_id = :e ORDER BY a.id")
        .param("e", c.externalId()).query().listOfRows();
  }

  /** {@code action:outcome_code:state_after} per audit row. */
  private List<String> auditTrail(PublishCheckCommand c) {
    return audit(c).stream()
        .map(a -> a.get("action") + ":" + a.get("outcome_code") + ":" + a.get("state_after"))
        .toList();
  }
}
