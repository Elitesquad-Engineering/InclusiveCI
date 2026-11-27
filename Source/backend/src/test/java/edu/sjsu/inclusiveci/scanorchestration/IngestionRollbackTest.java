package edu.sjsu.inclusiveci.scanorchestration;

import static edu.sjsu.inclusiveci.findingevaluation.comparison.json.JsonComparisonRealEvidenceT14Test.RUN_A;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import edu.sjsu.inclusiveci.findingevaluation.FindingEvaluation;
import edu.sjsu.inclusiveci.findingevaluation.TrustedContracts;
import edu.sjsu.inclusiveci.githubintegration.CheckPublicationQueue;
import edu.sjsu.inclusiveci.githubintegration.PublishCheckCommand;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * D10: a failure inside the second upload's transaction rolls back the side upload, the evaluation
 * and the outbox row together, against the real PostgreSQL test database (Req 4.8). Failures are
 * injected through real beans: an evaluator that throws instead of calling the facade, and a real
 * {@link CheckPublicationQueue} that throws after its INSERT has run.
 */
@Import(IngestionRollbackTest.FailureInjection.class)
class IngestionRollbackTest extends IngestionMvcTestBase {

  static final AtomicBoolean FAIL_EVALUATION = new AtomicBoolean();
  static final AtomicBoolean FAIL_AFTER_ENQUEUE = new AtomicBoolean();
  /** Rows visible inside the failing transaction just before the injected failure. */
  static final AtomicLong EVALUATIONS_SEEN_IN_TX = new AtomicLong(-1);
  static final AtomicLong OUTBOX_ROWS_SEEN_IN_TX = new AtomicLong(-1);
  static final AtomicLong SIDES_SEEN_IN_TX = new AtomicLong(-1);

  @TestConfiguration(proxyBeanMethods = false)
  static class FailureInjection {
    @Bean
    @Primary
    EvidenceEvaluator failingEvidenceEvaluator(TrustedContracts contracts) {
      FindingEvaluation real = new FindingEvaluation(contracts);
      return (run, baseScan, baseProvenance, headScan, headProvenance) -> {
        if (FAIL_EVALUATION.get()) throw new IllegalStateException("injected evaluation failure");
        return real.evaluate(run, baseScan, baseProvenance, headScan, headProvenance);
      };
    }

    @Bean
    @Primary
    CheckPublicationQueue failingCheckPublicationQueue(JdbcClient jdbc) {
      return new FailingAfterEnqueue(jdbc);
    }
  }

  /** The real queue; optionally throws after its INSERT, i.e. after the evaluation row was inserted too. */
  static class FailingAfterEnqueue extends CheckPublicationQueue {
    private final JdbcClient jdbc;

    FailingAfterEnqueue(JdbcClient jdbc) {
      super(jdbc);
      this.jdbc = jdbc;
    }

    @Override
    public boolean enqueue(PublishCheckCommand command) {
      boolean inserted = super.enqueue(command);
      if (FAIL_AFTER_ENQUEUE.get()) {
        EVALUATIONS_SEEN_IN_TX.set(T14Runs.totalRows(jdbc, "evaluation"));
        OUTBOX_ROWS_SEEN_IN_TX.set(T14Runs.totalRows(jdbc, "check_publication"));
        SIDES_SEEN_IN_TX.set(T14Runs.totalRows(jdbc, "side_upload"));
        throw new IllegalStateException("injected failure after enqueue");
      }
      return inserted;
    }
  }

  @BeforeEach
  @AfterEach
  void resetInjection() {
    FAIL_EVALUATION.set(false);
    FAIL_AFTER_ENQUEUE.set(false);
    EVALUATIONS_SEEN_IN_TX.set(-1);
    OUTBOX_ROWS_SEEN_IN_TX.set(-1);
    SIDES_SEEN_IN_TX.set(-1);
  }

  @Test
  void d10EvaluationFailureReturns500AndLeavesNoSideNoEvaluationNoOutboxRowThenARetrySucceeds() throws Exception {
    String token = register(T14Runs.runA());
    assertEquals(201, upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base")).getStatus());

    FAIL_EVALUATION.set(true);
    MockHttpServletResponse failed = upload(RUN_A, 1, "HEAD", token, T14Runs.side("A-head"));
    assertEquals(500, failed.getStatus());
    assertEquals("{\"error\":\"internal error\"}", failed.getContentAsString());
    assertFalse(failed.getContentAsString().contains("injected"));
    assertEquals(1, T14Runs.sideCount(jdbc, RUN_A, 1), "only the earlier BASE upload remains");
    assertEquals(0, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals(0, T14Runs.outboxCount(jdbc, RUN_A, 1));

    FAIL_EVALUATION.set(false);
    MockHttpServletResponse retry = upload(RUN_A, 1, "HEAD", token, T14Runs.side("A-head"));
    assertEquals(201, retry.getStatus(), retry.getContentAsString());
    assertEquals("BLOCK", json(retry).get("outcome").textValue());
    assertEquals(2, T14Runs.sideCount(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.outboxCount(jdbc, RUN_A, 1));
  }

  @Test
  void d10FailureAfterTheEvaluationAndOutboxInsertsRollsAllThreeBack() throws Exception {
    String token = register(T14Runs.runA());
    assertEquals(201, upload(RUN_A, 1, "HEAD", token, T14Runs.side("A-head")).getStatus());

    FAIL_AFTER_ENQUEUE.set(true);
    MockHttpServletResponse failed = upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base"));
    assertEquals(500, failed.getStatus());
    // Inside the transaction the rows really were written...
    assertEquals(1, EVALUATIONS_SEEN_IN_TX.get());
    assertEquals(1, OUTBOX_ROWS_SEEN_IN_TX.get());
    assertEquals(2, SIDES_SEEN_IN_TX.get());
    // ...and the rollback removed all three together.
    assertEquals(1, T14Runs.sideCount(jdbc, RUN_A, 1), "only the earlier HEAD upload remains");
    assertEquals(0, T14Runs.totalRows(jdbc, "evaluation"));
    assertEquals(0, T14Runs.totalRows(jdbc, "check_publication"));

    FAIL_AFTER_ENQUEUE.set(false);
    MockHttpServletResponse retry = upload(RUN_A, 1, "BASE", token, T14Runs.side("A-base"));
    assertEquals(201, retry.getStatus(), retry.getContentAsString());
    assertEquals(2, T14Runs.sideCount(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.evaluationCount(jdbc, RUN_A, 1));
    assertEquals(1, T14Runs.outboxCount(jdbc, RUN_A, 1));
    assertEquals("PENDING", T14Runs.outboxRow(jdbc, RUN_A, 1).get("state"));
  }
}
