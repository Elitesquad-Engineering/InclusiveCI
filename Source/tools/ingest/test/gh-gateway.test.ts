// Unit tests for the gh-backed gateway (Requirements 2.2, 2.4, 2.7). The process boundary is replaced by an
// in-test runner that records argument arrays, so no test invokes gh or touches the network.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { createGhGateway, redact } from '../src/github/gh-gateway.ts';
import type { GhRunner, GhRunOptions } from '../src/github/gh-gateway.ts';
import { GatewayError } from '../src/github/gateway.ts';
import type { GitHubGateway } from '../src/github/gateway.ts';
import { FakeGateway } from './support/fake-gateway.ts';

const REPO = 'praneeth77777/inclusiveci-sandbox';
const SHA_A = 'a'.repeat(40);
const SHA_B = 'b'.repeat(40);

interface Call { args: readonly string[]; options: GhRunOptions }

function recorder(respond: (endpoint: string) => unknown): { runner: GhRunner; calls: Call[] } {
  const calls: Call[] = [];
  const runner: GhRunner = async (args, options) => {
    calls.push({ args, options });
    const value = respond(args[args.length - 1]!);
    return value instanceof Uint8Array ? value : new TextEncoder().encode(JSON.stringify(value));
  };
  return { runner, calls };
}

const run = {
  id: 77, run_attempt: 2, event: 'pull_request', path: '.github/workflows/inclusiveci-scan.yml', status: 'completed',
  conclusion: 'success', head_sha: SHA_B, repository: { id: 1476027539, full_name: REPO, extra: true },
  head_repository: { id: 1476027539 },
  pull_requests: [{ number: 2, head: { sha: SHA_B, ref: 'demo' }, base: { sha: SHA_A, ref: 'main' } }],
  extra_field: 'ignored',
};

describe('createGhGateway', () => {
  test('uses gh api GET with argument arrays and normalizes the workflow run', async () => {
    const { runner, calls } = recorder(() => run);
    const gateway = createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 1024, runner });
    const result = await gateway.getWorkflowRun(77);
    assert.deepEqual(result, {
      id: 77, run_attempt: 2, event: 'pull_request', path: '.github/workflows/inclusiveci-scan.yml', status: 'completed',
      conclusion: 'success', head_sha: SHA_B, repository: { id: 1476027539, full_name: REPO }, head_repository: { id: 1476027539 },
      pull_requests: [{ number: 2, head: { sha: SHA_B }, base: { sha: SHA_A, ref: 'main' } }],
    });
    assert.equal(calls.length, 1);
    const args = calls[0]!.args;
    assert.deepEqual(args.slice(0, 3), ['api', '--method', 'GET']);
    assert.equal(args[args.length - 1], `repos/${REPO}/actions/runs/77`);
    assert.ok(calls[0]!.options.maxBuffer > 0 && calls[0]!.options.timeoutMs > 0);
  });

  test('rejects non-integer ids and non-hex SHAs before running gh', async () => {
    const { runner, calls } = recorder(() => run);
    const gateway = createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 1024, runner });
    await assert.rejects(gateway.getWorkflowRun(Number.NaN), GatewayError);
    await assert.rejects(gateway.getPullRequest(-1), GatewayError);
    await assert.rejects(gateway.downloadArtifactZip(1.5), GatewayError);
    await assert.rejects(gateway.compareCommits('main; rm -rf /', SHA_B), GatewayError);
    assert.equal(calls.length, 0);
    assert.throws(() => createGhGateway({ repositoryFullName: 'a/b/../c', maxArtifactBytes: 1, runner }), GatewayError);
  });

  test('paginates changed files and fails closed when every page is full', async () => {
    const page = (n: number) => Array.from({ length: n }, (_, i) => [`file-${i}.ts`]);
    const twoPages = recorder(endpoint => endpoint.endsWith('page=1') ? page(100) : [...page(2), ['new.ts', 'Source/scanner/old.ts']]);
    const files = await createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 1, runner: twoPages.runner }).listChangedFiles(2);
    assert.equal(files.length, 104);
    assert.deepEqual(files.slice(-2), ['new.ts', 'Source/scanner/old.ts']);
    assert.ok(twoPages.calls[0]!.args.includes('[.[] | [.filename, (.previous_filename // empty)]]'));
    const malformed = recorder(() => ['flat-string.ts']);
    await assert.rejects(createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 1, runner: malformed.runner }).listChangedFiles(2),
      /malformed/);
    assert.deepEqual(twoPages.calls.map(c => c.args[c.args.length - 1]),
      [`repos/${REPO}/pulls/2/files?per_page=100&page=1`, `repos/${REPO}/pulls/2/files?per_page=100&page=2`]);
    const full = recorder(() => page(100));
    await assert.rejects(createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 1, runner: full.runner }).listChangedFiles(2),
      /may be truncated/);
    assert.equal(full.calls.length, 30);
  });

  test('reads the merge base, artifacts, and artifact bytes with a bounded buffer', async () => {
    const zip = new Uint8Array([0x50, 0x4b, 0x05, 0x06]);
    const { runner, calls } = recorder(endpoint => {
      if (endpoint.includes('/compare/')) return { merge_base_sha: SHA_A };
      if (endpoint.endsWith('/zip')) return zip;
      return { total_count: 1, artifacts: [{ id: 9, name: 'inclusiveci-evidence', size_in_bytes: 4, expired: false,
        digest: `sha256:${'c'.repeat(64)}`, workflow_run: { id: 77, head_sha: SHA_B, head_branch: 'demo' } }] };
    });
    const gateway: GitHubGateway = createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 4096, runner });
    assert.deepEqual(await gateway.compareCommits(SHA_A, SHA_B), { mergeBaseSha: SHA_A });
    assert.deepEqual(await gateway.listRunArtifacts(77), [{ id: 9, name: 'inclusiveci-evidence', size_in_bytes: 4, expired: false,
      digest: `sha256:${'c'.repeat(64)}`, workflow_run: { id: 77, head_sha: SHA_B } }]);
    assert.deepEqual(await gateway.downloadArtifactZip(9), zip);
    assert.equal(calls[2]!.options.maxBuffer, 4096);
    assert.equal(calls[2]!.args[calls[2]!.args.length - 1], `repos/${REPO}/actions/artifacts/9/zip`);
  });

  test('rejects malformed GitHub responses', async () => {
    const { runner } = recorder(() => ({ ...run, head_sha: 5 }));
    await assert.rejects(createGhGateway({ repositoryFullName: REPO, maxArtifactBytes: 1, runner }).getWorkflowRun(77), /malformed/);
  });

  test('redacts token-shaped strings', () => {
    const text = redact(`Authorization: Bearer abc.def ghp_${'x'.repeat(36)} github_pat_${'y'.repeat(30)}`);
    assert.ok(!/abc\.def|ghp_|github_pat_/.test(text), text);
  });
});

describe('FakeGateway', () => {
  test('serves cloned fixtures, records calls, and rejects missing fixtures', async () => {
    const fake = new FakeGateway({ changedFiles: { 2: ['README.md'] } });
    const files = await fake.listChangedFiles(2);
    files.push('mutated');
    assert.deepEqual(await fake.listChangedFiles(2), ['README.md']);
    await assert.rejects(fake.getWorkflowRun(1), GatewayError);
    assert.deepEqual(fake.calls, ['listChangedFiles:2', 'listChangedFiles:2', 'getWorkflowRun:1']);
  });
});
