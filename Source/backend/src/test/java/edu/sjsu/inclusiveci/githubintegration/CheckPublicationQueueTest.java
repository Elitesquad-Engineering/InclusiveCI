package edu.sjsu.inclusiveci.githubintegration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.sjsu.inclusiveci.DatabaseSpringTest;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** The outbox API ({@code enqueue}, {@code supersede}) against the real PostgreSQL test database (Req 3.5, 5.1). */
class CheckPublicationQueueTest extends DatabaseSpringTest {

  private static final String HEAD = "b".repeat(40);

  @Autowired CheckPublicationQueue queue;
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate tx;

  private long repositoryId;

  @BeforeEach
  void setUp() {
    repositoryId = ThreadLocalRandom.current().nextLong(1, 1_000_000_000_000L);
  }

  @Test
  void enqueueStoresOnePendingRowAndIgnoresARepeat() {
    PublishCheckCommand c = command(UUID.randomUUID().toString(), 1, 5);
    assertEquals(Boolean.TRUE, tx.execute(s -> queue.enqueue(c)));
    assertEquals(Boolean.FALSE, tx.execute(s -> queue.enqueue(c)));
    Map<String, Object> row =
        jdbc.sql("SELECT * FROM check_publication WHERE external_id = :e").param("e", c.externalId()).query().singleRow();
    assertEquals("PENDING", row.get("state"));
    assertEquals(0, row.get("attempts"));
    assertNull(row.get("check_run_id"));
    assertEquals(repositoryId, row.get("repository_id"));
    assertEquals("octo-org/web-app", row.get("repository_full_name"));
    assertEquals(77L, row.get("installation_id"));
    assertEquals(5, row.get("pull_request_number"));
    assertEquals(HEAD, row.get("head_sha"));
    assertEquals("InclusiveCI accessibility", row.get("check_name"));
    assertEquals("completed", row.get("check_status"));
    assertEquals("failure", row.get("conclusion"));
    assertEquals(1L, count());
  }

  @Test
  void operationsRequireTheCallersTransaction() {
    PublishCheckCommand c = command(UUID.randomUUID().toString(), 1, 5);
    assertThrows(IllegalTransactionStateException.class, () -> queue.enqueue(c));
    assertThrows(IllegalTransactionStateException.class, () -> queue.supersede(repositoryId, 5, c.externalId()));
    assertEquals(0L, count());
  }

  @Test
  void enqueueRollsBackWithTheCallersTransaction() {
    PublishCheckCommand c = command(UUID.randomUUID().toString(), 1, 5);
    tx.executeWithoutResult(s -> {
      queue.enqueue(c);
      s.setRollbackOnly();
    });
    assertEquals(0L, count());
  }

  @Test
  void supersedeMarksOnlySupersedableRowsOfThePullRequestExceptTheKeptOne() {
    String keep = PublishCheckCommand.externalIdFor(UUID.randomUUID().toString(), 1);
    PublishCheckCommand kept = new PublishCheckCommand(keep, repositoryId, "octo-org/web-app", 77, 5, HEAD,
        PublishCheckCommand.CHECK_NAME, "completed", "success", "t", "s");
    Map<String, String> initial = Map.of(
        "PENDING", "SUPERSEDED", "RETRY", "SUPERSEDED", "UNCERTAIN", "SUPERSEDED",
        "PUBLISHED", "PUBLISHED", "DEAD", "DEAD", "IN_PROGRESS", "IN_PROGRESS");
    Map<String, String> ids = new java.util.HashMap<>();
    tx.executeWithoutResult(s -> {
      queue.enqueue(kept);
      for (String state : initial.keySet()) {
        PublishCheckCommand c = command(UUID.randomUUID().toString(), 1, 5);
        queue.enqueue(c);
        ids.put(state, c.externalId());
        jdbc.sql("UPDATE check_publication SET state = :s WHERE external_id = :e")
            .param("s", state).param("e", c.externalId()).update();
      }
    });
    PublishCheckCommand otherPr = command(UUID.randomUUID().toString(), 1, 6);
    tx.executeWithoutResult(s -> queue.enqueue(otherPr));

    assertEquals(Integer.valueOf(3), tx.execute(s -> queue.supersede(repositoryId, 5, keep)));

    initial.forEach((from, to) -> assertEquals(to, state(ids.get(from)), from));
    // Unfinished rows (including one a publisher holds) are flagged; finished rows are not.
    initial.keySet().forEach(from -> assertEquals(
        !from.equals("PUBLISHED") && !from.equals("DEAD"),
        jdbc.sql("SELECT superseded_at IS NOT NULL FROM check_publication WHERE external_id = :e")
            .param("e", ids.get(from)).query(Boolean.class).single(), from));
    assertEquals("PENDING", state(keep));
    assertEquals("PENDING", state(otherPr.externalId()));
    assertEquals(8L, count());
  }

  @Test
  void commandRejectsValuesTheOutboxConstraintsForbid() {
    assertThrows(IllegalArgumentException.class, () -> new PublishCheckCommand("e", 1, "o/r", 1, 1, HEAD,
        PublishCheckCommand.CHECK_NAME, "completed", "neutral", "t", "s"));
    assertThrows(IllegalArgumentException.class, () -> new PublishCheckCommand("e", 1, "o/r", 1, 1, HEAD,
        PublishCheckCommand.CHECK_NAME, "queued", "success", "t", "s"));
    assertThrows(IllegalArgumentException.class, () -> new PublishCheckCommand("e", 1, "o/r", 1, 1, HEAD,
        PublishCheckCommand.CHECK_NAME, "completed", "success", "x".repeat(256), "s"));
    assertThrows(IllegalArgumentException.class, () -> new PublishCheckCommand("e", 1, "o/r", 1, 1, "B".repeat(40),
        PublishCheckCommand.CHECK_NAME, "completed", "success", "t", "s"));
    assertEquals("inclusiveci:abc:3", PublishCheckCommand.externalIdFor("abc", 3));
  }

  private PublishCheckCommand command(String runId, int attempt, int pr) {
    return new PublishCheckCommand(PublishCheckCommand.externalIdFor(runId, attempt), repositoryId,
        "octo-org/web-app", 77, pr, HEAD, PublishCheckCommand.CHECK_NAME, "completed", "failure", "title", "summary");
  }

  private String state(String externalId) {
    return jdbc.sql("SELECT state FROM check_publication WHERE external_id = :e")
        .param("e", externalId).query(String.class).single();
  }

  private long count() {
    return jdbc.sql("SELECT count(*) FROM check_publication WHERE repository_id = :r")
        .param("r", repositoryId).query(Long.class).single();
  }
}
