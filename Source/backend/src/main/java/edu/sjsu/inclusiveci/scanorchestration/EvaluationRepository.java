package edu.sjsu.inclusiveci.scanorchestration;

import edu.sjsu.inclusiveci.findingevaluation.EvaluatedComparison;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code evaluation} access. Insert and read only (the runtime role cannot UPDATE or DELETE it), so
 * a stored evaluation is never overwritten (Req 4.9). Every method runs in the caller's transaction.
 */
@Repository
class EvaluationRepository {

  private final JdbcClient jdbc;

  EvaluationRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  boolean exists(long runPk) {
    return jdbc.sql("SELECT count(*) FROM evaluation WHERE run_pk = :runPk")
            .param("runPk", runPk)
            .query(Long.class)
            .single()
        > 0;
  }

  /** Inserts the run's single evaluation; the unique {@code run_pk} constraint rejects a second one. */
  void insert(long runPk, EvaluatedComparison e) {
    jdbc.sql(
            """
            INSERT INTO evaluation (run_pk, comparison_status, outcome, comparison_json, decision_json)
            VALUES (:runPk, :comparisonStatus, :outcome, :comparisonJson, :decisionJson)
            """)
        .param("runPk", runPk)
        .param("comparisonStatus", e.comparisonStatus())
        .param("outcome", e.outcome())
        .param("comparisonJson", e.comparisonJson())
        .param("decisionJson", e.decisionJson())
        .update();
  }
}
