// Unit tests for the workflow-run metadata gate (Requirements 3.1, 3.2, 5.1, 5.2).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import type { WorkflowRun } from '../src/github/gateway.ts';
import { SCAN_FAILED_MESSAGE, validateWorkflowRun } from '../src/validate/metadata.ts';
import { EXPECTED, HEAD_SHA, RUN_ID, makeRun } from './support/validate-fixtures.ts';

const mutated = (change: (run: WorkflowRun) => void): WorkflowRun => {
  const run = makeRun();
  change(run);
  return run;
};

describe('validateWorkflowRun', () => {
  test('accepts a conforming successful run', () => {
    const result = validateWorkflowRun(makeRun(), RUN_ID, EXPECTED);
    assert.equal(result.ok, true);
    assert.equal(result.ok && result.value.head_sha, HEAD_SHA);
  });

  const invalid: [string, (run: WorkflowRun) => void][] = [
    ['event', r => { r.event = 'pull_request_target'; }],
    ['path', r => { r.path = '.github/workflows/other.yml'; }],
    ['status', r => { r.status = 'in_progress'; }],
    ['repository.id', r => { r.repository.id = 1; }],
    ['repository.full_name', r => { r.repository.full_name = 'someone/else'; }],
    ['head_repository.id (fork)', r => { r.head_repository = { id: 42 }; }],
    ['head_repository null', r => { r.head_repository = null; }],
    ['run id', r => { r.id = RUN_ID + 1; }],
    ['run_attempt', r => { r.run_attempt = 0; }],
    ['head_sha', r => { r.head_sha = 'main'; }],
  ];
  for (const [field, change] of invalid) {
    test(`rejects a mismatched ${field} with METADATA_INVALID`, () => {
      const result = validateWorkflowRun(mutated(change), RUN_ID, EXPECTED);
      assert.equal(result.ok, false);
      assert.equal(!result.ok && result.reason, 'METADATA_INVALID');
    });
  }

  for (const conclusion of ['failure', 'cancelled', 'timed_out', 'skipped', 'neutral', 'action_required', null]) {
    test(`reports SCAN_FAILED for conclusion ${String(conclusion)}`, () => {
      const result = validateWorkflowRun(mutated(r => { r.conclusion = conclusion; }), RUN_ID, EXPECTED);
      assert.equal(result.ok, false);
      if (!result.ok) {
        assert.equal(result.reason, 'SCAN_FAILED');
        assert.ok(result.detail.startsWith(SCAN_FAILED_MESSAGE));
      }
    });
  }

  test('a still-running run is METADATA_INVALID, not SCAN_FAILED', () => {
    const result = validateWorkflowRun(mutated(r => { r.status = 'queued'; r.conclusion = null; }), RUN_ID, EXPECTED);
    assert.equal(!result.ok && result.reason, 'METADATA_INVALID');
  });
});
