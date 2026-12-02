// Unit tests for the pull-request state gate and STALE check (Requirements 3.3, 3.4).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import type { PullRequest, WorkflowRun } from '../src/github/gateway.ts';
import { validatePullRequest } from '../src/validate/pr.ts';
import { FakeGateway } from './support/fake-gateway.ts';
import { BASE_SHA, HEAD_SHA, MERGE_BASE_SHA, PR_NUMBER, makePullRequest, makeRun } from './support/validate-fixtures.ts';

function gatewayFor(pr: PullRequest, mergeBaseSha = MERGE_BASE_SHA): FakeGateway {
  return new FakeGateway({
    pullRequests: { [pr.number]: pr },
    compares: { [`${pr.base.sha}...${pr.head.sha}`]: { mergeBaseSha } },
  });
}

describe('validatePullRequest', () => {
  test('accepts an open PR on main whose head equals run.head_sha and returns GitHub facts', async () => {
    const gateway = gatewayFor(makePullRequest());
    const result = await validatePullRequest(gateway, makeRun());
    assert.deepEqual(result, { ok: true, value: { pullRequestNumber: PR_NUMBER, headSha: HEAD_SHA, baseSha: BASE_SHA, mergeBaseSha: MERGE_BASE_SHA } });
    assert.deepEqual(gateway.calls, [`getPullRequest:${PR_NUMBER}`, `compareCommits:${BASE_SHA}...${HEAD_SHA}`]);
  });

  test('accepts an expected PR number listed in run.pull_requests', async () => {
    const result = await validatePullRequest(gatewayFor(makePullRequest()), makeRun(), PR_NUMBER);
    assert.equal(result.ok, true);
  });

  test('rejects an expected PR number absent from run.pull_requests without reading GitHub', async () => {
    const gateway = gatewayFor(makePullRequest());
    const result = await validatePullRequest(gateway, makeRun(), 3);
    assert.equal(!result.ok && result.reason, 'PR_INVALID');
    assert.equal(gateway.calls.length, 0);
  });

  for (const [label, prs] of [['no', []], ['two', [1, 2]]] as const) {
    test(`rejects a run listing ${label} pull requests when no number is expected`, async () => {
      const run: WorkflowRun = { ...makeRun(), pull_requests: prs.map(n => ({ number: n, head: { sha: HEAD_SHA }, base: { sha: BASE_SHA, ref: 'main' } })) };
      const result = await validatePullRequest(gatewayFor(makePullRequest()), run);
      assert.equal(!result.ok && result.reason, 'PR_INVALID');
    });
  }

  const invalid: [string, (pr: PullRequest) => void][] = [
    ['closed', pr => { pr.state = 'closed'; }],
    ['base ref not main', pr => { pr.base.ref = 'develop'; }],
    ['non-hex base sha', pr => { pr.base.sha = 'main'; }],
  ];
  for (const [label, change] of invalid) {
    test(`rejects a PR that is ${label} with PR_INVALID`, async () => {
      const pr = makePullRequest();
      change(pr);
      const result = await validatePullRequest(gatewayFor(pr), makeRun());
      assert.equal(!result.ok && result.reason, 'PR_INVALID');
    });
  }

  test('reports STALE when the current head differs from run.head_sha, without calling compare', async () => {
    const pr = makePullRequest();
    pr.head.sha = 'd'.repeat(40);
    const gateway = gatewayFor(pr);
    const result = await validatePullRequest(gateway, makeRun());
    assert.equal(!result.ok && result.reason, 'STALE');
    assert.deepEqual(gateway.calls, [`getPullRequest:${PR_NUMBER}`]);
  });

  test('maps gateway read failures to PR_INVALID', async () => {
    const result = await validatePullRequest(new FakeGateway({ pullRequests: { [PR_NUMBER]: makePullRequest() } }), makeRun());
    assert.equal(!result.ok && result.reason, 'PR_INVALID');
    const missingPr = await validatePullRequest(new FakeGateway(), makeRun());
    assert.equal(!missingPr.ok && missingPr.reason, 'PR_INVALID');
  });
});
