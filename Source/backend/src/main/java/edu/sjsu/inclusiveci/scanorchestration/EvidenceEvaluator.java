package edu.sjsu.inclusiveci.scanorchestration;

import edu.sjsu.inclusiveci.findingevaluation.EvaluatedComparison;
import edu.sjsu.inclusiveci.findingevaluation.FindingEvaluation;
import edu.sjsu.inclusiveci.findingevaluation.RegisteredComparison;

/**
 * The evaluation step of ingestion. The application bean delegates to {@link
 * FindingEvaluation#evaluate} (see {@link ScanOrchestrationConfiguration}); the interface exists so
 * that tests can make this step fail and verify the rollback of the whole upload transaction.
 */
@FunctionalInterface
interface EvidenceEvaluator {
  EvaluatedComparison evaluate(
      RegisteredComparison run, byte[] baseScan, byte[] baseProvenance, byte[] headScan, byte[] headProvenance);
}
