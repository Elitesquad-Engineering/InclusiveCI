// Workflow-run metadata gate (Requirements 3.1, 3.2, 5.1, 5.2).
// Shape checks run first and yield METADATA_INVALID. A conforming run whose conclusion is not "success"
// yields SCAN_FAILED ("scan failed - no publication"), which the orchestrator treats as terminal: no
// registration, no upload, and therefore never a PASS.
import type { IngestConfig } from '../config.ts';
import type { WorkflowRun } from '../github/gateway.ts';
import { HEX40, fail, pass } from './result.ts';
import type { Validation } from './result.ts';

export const SCAN_FAILED_MESSAGE = 'scan failed - no publication';

export type MetadataExpectations = Pick<IngestConfig, 'repositoryId' | 'repositoryFullName' | 'workflowPath'>;

/** Validate fresh workflow-run metadata for the requested run id. */
export function validateWorkflowRun(run: WorkflowRun, runId: number, expected: MetadataExpectations): Validation<WorkflowRun> {
  const invalid = (detail: string) => fail<WorkflowRun>('METADATA_INVALID', detail);

  if (run.id !== runId) return invalid(`run id ${run.id} does not match requested run ${runId}`);
  if (!Number.isSafeInteger(run.run_attempt) || run.run_attempt < 1) return invalid('run_attempt must be a positive integer');
  if (run.event !== 'pull_request') return invalid(`event must be pull_request, got ${JSON.stringify(run.event)}`);
  if (run.path !== expected.workflowPath) return invalid('workflow path does not match the configured workflow path');
  if (run.status !== 'completed') return invalid(`status must be completed, got ${JSON.stringify(run.status)}`);
  if (run.repository.id !== expected.repositoryId) return invalid('repository.id does not match the configured repository id');
  if (run.repository.full_name !== expected.repositoryFullName) {
    return invalid('repository.full_name does not match the configured repository');
  }
  if (run.head_repository === null || run.head_repository.id !== run.repository.id) {
    return invalid('head_repository.id must equal repository.id (fork runs are not ingested)');
  }
  if (!HEX40.test(run.head_sha)) return invalid('head_sha must be a 40-hex SHA');

  if (run.conclusion !== 'success') {
    return fail('SCAN_FAILED', `${SCAN_FAILED_MESSAGE} (conclusion ${JSON.stringify(run.conclusion)})`);
  }
  return pass(run);
}
