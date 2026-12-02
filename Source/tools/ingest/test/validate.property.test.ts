// Properties 2-7: metadata, conclusion, pull-request state, staleness, protected-path, and artifact gates.
// Feature: pr-scan-ingest. Deterministic generated cases only: table-driven single-field mutations plus
// seeded loops from test/support/prng.ts. Every failure message carries the seed and iteration index.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import type { Artifact, PullRequest, WorkflowRun } from '../src/github/gateway.ts';
import { SCAN_FAILED_MESSAGE, validateWorkflowRun, type MetadataExpectations } from '../src/validate/metadata.ts';
import { validatePullRequest } from '../src/validate/pr.ts';
import { PROTECTED_ROOTS, checkChangedPaths, validateChangedPaths } from '../src/validate/paths.ts';
import { resolveEvidenceArtifact, verifyArtifactBytes } from '../src/validate/artifact.ts';
import { FakeGateway } from './support/fake-gateway.ts';
import { caseLabel, createPrng, type Prng } from './support/prng.ts';

const ITERATIONS = 200;
const HEX = '0123456789abcdef';
const WORD = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-';

const hex40 = (rng: Prng): string => rng.string(HEX, 40);
/** A hex40 SHA guaranteed to differ from `other`. */
const otherHex40 = (rng: Prng, other: string): string => {
  const sha = hex40(rng);
  if (sha !== other) return sha;
  const i = rng.int(0, 39);
  return sha.slice(0, i) + (sha[i] === '0' ? '1' : '0') + sha.slice(i + 1);
};
/** A string from `rng` that is not equal to any of `excluded`. */
const otherString = (rng: Prng, excluded: readonly string[]): string => {
  for (;;) {
    const s = rng.string(WORD + './ ', rng.int(0, 24));
    if (!excluded.includes(s)) return s;
  }
};
const otherInt = (rng: Prng, excluded: number): number => {
  for (;;) {
    const n = rng.int(1, 2_000_000_000);
    if (n !== excluded) return n;
  }
};

interface MetadataCase {
  run: WorkflowRun;
  expected: MetadataExpectations;
}

/** A random run conforming to random expectations in every field, with conclusion success. */
function conformingRun(rng: Prng): MetadataCase {
  const repositoryId = rng.int(1, 2_000_000_000);
  const owner = rng.string(WORD, rng.int(1, 12));
  const name = rng.string(WORD, rng.int(1, 12));
  const expected: MetadataExpectations = {
    repositoryId,
    repositoryFullName: `${owner}/${name}`,
    workflowPath: `.github/workflows/${rng.string(WORD, rng.int(1, 16))}.yml`,
  };
  const headSha = hex40(rng);
  const prNumber = rng.int(1, 100_000);
  const run: WorkflowRun = {
    id: rng.int(1, 2_000_000_000),
    run_attempt: rng.int(1, 50),
    event: 'pull_request',
    path: expected.workflowPath,
    status: 'completed',
    conclusion: 'success',
    head_sha: headSha,
    repository: { id: repositoryId, full_name: expected.repositoryFullName },
    head_repository: { id: repositoryId },
    pull_requests: [{ number: prNumber, head: { sha: headSha }, base: { sha: hex40(rng), ref: 'main' } }],
  };
  return { run, expected };
}

type MetadataMutation = { field: string; apply: (rng: Prng, c: MetadataCase) => void };

/** One single-field violation per Requirement 3.1 condition. */
const METADATA_MUTATIONS: readonly MetadataMutation[] = [
  {
    field: 'event',
    apply: (rng, c) => {
      c.run.event = rng.bool(0.5)
        ? rng.pick(['pull_request_target', 'workflow_run', 'push', 'workflow_dispatch', 'Pull_Request', 'pull_request ', ''])
        : otherString(rng, ['pull_request']);
    },
  },
  {
    field: 'path',
    apply: (rng, c) => {
      const near = [`${c.expected.workflowPath}x`, c.expected.workflowPath.toUpperCase(), `/${c.expected.workflowPath}`,
        `./${c.expected.workflowPath}`, c.expected.workflowPath.replace('.yml', '.yaml'), '']
        .filter(p => p !== c.expected.workflowPath);
      c.run.path = rng.bool(0.5) ? rng.pick(near) : otherString(rng, [c.expected.workflowPath]);
    },
  },
  {
    field: 'status',
    apply: (rng, c) => {
      c.run.status = rng.bool(0.5)
        ? rng.pick(['queued', 'in_progress', 'waiting', 'requested', 'pending', 'Completed', ''])
        : otherString(rng, ['completed']);
    },
  },
  {
    field: 'repository.id',
    apply: (rng, c) => {
      c.run.repository.id = otherInt(rng, c.expected.repositoryId);
      // Keep head_repository equal to repository so only the configured-id condition is violated.
      c.run.head_repository = { id: c.run.repository.id };
    },
  },
  {
    field: 'head_repository.id',
    apply: (rng, c) => {
      c.run.head_repository = rng.bool(0.2) ? null : { id: otherInt(rng, c.run.repository.id) };
    },
  },
];

describe('Property 2: Workflow metadata gate (Validates: Requirements 3.1)', () => {
  const SEED = 0x2_3101;

  test('a record conforming in all fields is accepted', () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const c = conformingRun(rng);
      const r = validateWorkflowRun(c.run, c.run.id, c.expected);
      assert.equal(r.ok, true, `${caseLabel(SEED, i, c)} ${r.ok ? '' : `${r.reason}: ${r.detail}`}`);
      if (r.ok) assert.deepEqual(r.value, c.run, caseLabel(SEED, i, c));
    }
  });

  test('any single-field violation is rejected with METADATA_INVALID', () => {
    const rng = createPrng(SEED + 1);
    // Table-driven: every mutation kind is exercised ITERATIONS times.
    for (const mutation of METADATA_MUTATIONS) {
      for (let i = 0; i < ITERATIONS; i++) {
        const c = conformingRun(rng);
        mutation.apply(rng, c);
        const r = validateWorkflowRun(c.run, c.run.id, c.expected);
        const label = `field=${mutation.field} ${caseLabel(SEED + 1, i, c)}`;
        assert.equal(r.ok, false, label);
        if (!r.ok) assert.equal(r.reason, 'METADATA_INVALID', `${label} detail=${r.detail}`);
      }
    }
  });
});

describe('Property 3: Conclusion gate blocks publication (Validates: Requirements 3.2, 5.1, 5.2)', () => {
  const SEED = 0x3_3205;
  const CONCLUSION_TABLE: readonly (string | null)[] = [
    'failure', 'cancelled', 'timed_out', 'action_required', 'neutral', 'skipped', 'stale', 'startup_failure',
    null, '', 'Success', 'SUCCESS', ' success', 'success ', 'succes',
  ];

  test('any non-success or null conclusion on a conforming run yields SCAN_FAILED', () => {
    const rng = createPrng(SEED);
    const conclusions: (string | null)[] = [...CONCLUSION_TABLE];
    for (let i = 0; i < ITERATIONS; i++) conclusions.push(otherString(rng, ['success']));
    conclusions.forEach((conclusion, i) => {
      const c = conformingRun(rng);
      c.run.conclusion = conclusion;
      const r = validateWorkflowRun(c.run, c.run.id, c.expected);
      const label = caseLabel(SEED, i, c);
      assert.equal(r.ok, false, label);
      if (!r.ok) {
        assert.equal(r.reason, 'SCAN_FAILED', `${label} detail=${r.detail}`);
        assert.ok(r.detail.includes(SCAN_FAILED_MESSAGE), `${label} detail=${r.detail}`);
      }
    });
  });

  test('a non-success conclusion never passes, even combined with a metadata violation', () => {
    const rng = createPrng(SEED + 1);
    for (let i = 0; i < ITERATIONS; i++) {
      const c = conformingRun(rng);
      c.run.conclusion = rng.bool(0.3) ? rng.pick(CONCLUSION_TABLE) : otherString(rng, ['success']);
      rng.pick(METADATA_MUTATIONS).apply(rng, c);
      const r = validateWorkflowRun(c.run, c.run.id, c.expected);
      const label = caseLabel(SEED + 1, i, c);
      assert.equal(r.ok, false, label);
      if (!r.ok) assert.ok(r.reason === 'METADATA_INVALID' || r.reason === 'SCAN_FAILED', `${label} reason=${r.reason}`);
    }
  });
});

interface PrCase {
  run: WorkflowRun;
  pr: PullRequest;
  mergeBaseSha: string;
  expectedPrNumber: number | undefined;
}

/** A random run plus PR satisfying every PR-state condition and with head.sha equal to run.head_sha. */
function conformingPr(rng: Prng): PrCase {
  const { run } = conformingRun(rng);
  const number = rng.int(1, 100_000);
  const baseSha = hex40(rng);
  // Sometimes list extra PRs and name the expected one explicitly.
  const explicit = rng.bool(0.5);
  const refs = [{ number, head: { sha: run.head_sha }, base: { sha: baseSha, ref: 'main' } }];
  if (explicit) {
    for (let k = rng.int(0, 3); k > 0; k--) {
      refs.push({ number: otherInt(rng, number), head: { sha: hex40(rng) }, base: { sha: hex40(rng), ref: 'main' } });
    }
    for (let k = refs.length - 1; k > 0; k--) {
      const j = rng.int(0, k);
      [refs[k], refs[j]] = [refs[j]!, refs[k]!];
    }
  }
  run.pull_requests = refs;
  const pr: PullRequest = { number, state: 'open', head: { sha: run.head_sha }, base: { sha: baseSha, ref: 'main' } };
  return { run, pr, mergeBaseSha: hex40(rng), expectedPrNumber: explicit ? number : undefined };
}

function prGateway(c: PrCase): FakeGateway {
  return new FakeGateway({
    pullRequests: { [c.pr.number]: c.pr },
    compares: { [`${c.pr.base.sha}...${c.pr.head.sha}`]: { mergeBaseSha: c.mergeBaseSha } },
  });
}

type PrMutation = { condition: string; apply: (rng: Prng, c: PrCase) => void };

const PR_MUTATIONS: readonly PrMutation[] = [
  {
    condition: 'not open',
    apply: (rng, c) => {
      c.pr.state = rng.bool(0.5) ? rng.pick(['closed', 'merged', 'Open', 'OPEN', '']) : otherString(rng, ['open']);
    },
  },
  {
    condition: 'number absent from run.pull_requests',
    apply: (rng, c) => {
      const listed = c.run.pull_requests.map(p => p.number);
      if (c.expectedPrNumber !== undefined || rng.bool(0.5)) {
        // Expected number named explicitly but not listed.
        let missing = otherInt(rng, c.pr.number);
        while (listed.includes(missing)) missing = otherInt(rng, missing);
        c.expectedPrNumber = missing;
      } else {
        // No expected number: run.pull_requests must list exactly one PR.
        c.run.pull_requests = rng.bool(0.5) ? [] : [
          ...c.run.pull_requests,
          { number: otherInt(rng, c.pr.number), head: { sha: hex40(rng) }, base: { sha: hex40(rng), ref: 'main' } },
        ];
      }
    },
  },
  {
    condition: 'base ref not main',
    apply: (rng, c) => {
      c.pr.base.ref = rng.bool(0.5) ? rng.pick(['master', 'Main', 'main ', 'refs/heads/main', 'develop', ''])
        : otherString(rng, ['main']);
    },
  },
];

describe('Property 4: Pull request state gate (Validates: Requirements 3.3)', () => {
  const SEED = 0x4_3303;

  test('a record satisfying all conditions is accepted with GitHub facts and the compare merge base', async () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const c = conformingPr(rng);
      const gateway = prGateway(c);
      const r = await validatePullRequest(gateway, c.run, c.expectedPrNumber);
      const label = caseLabel(SEED, i, c);
      assert.equal(r.ok, true, `${label} ${r.ok ? '' : `${r.reason}: ${r.detail}`}`);
      if (r.ok) {
        assert.deepEqual(r.value, {
          pullRequestNumber: c.pr.number, headSha: c.pr.head.sha, baseSha: c.pr.base.sha, mergeBaseSha: c.mergeBaseSha,
        }, label);
      }
      assert.ok(gateway.calls.includes(`compareCommits:${c.pr.base.sha}...${c.pr.head.sha}`), label);
    }
  });

  test('any single violated condition is rejected with PR_INVALID', async () => {
    const rng = createPrng(SEED + 1);
    for (const mutation of PR_MUTATIONS) {
      for (let i = 0; i < ITERATIONS; i++) {
        const c = conformingPr(rng);
        mutation.apply(rng, c);
        const r = await validatePullRequest(prGateway(c), c.run, c.expectedPrNumber);
        const label = `condition=${mutation.condition} ${caseLabel(SEED + 1, i, c)}`;
        assert.equal(r.ok, false, label);
        if (!r.ok) assert.equal(r.reason, 'PR_INVALID', `${label} detail=${r.detail}`);
      }
    }
  });
});

describe('Property 5: Staleness comparison (Validates: Requirements 3.4, 4.6)', () => {
  const SEED = 0x5_3406;

  test('unequal current head.sha and run.head_sha yields STALE before any compare call', async () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const c = conformingPr(rng);
      // Half the cases differ in a single hex digit, half are independent SHAs.
      if (rng.bool(0.5)) {
        const k = rng.int(0, 39);
        const digit = rng.pick([...HEX].filter(d => d !== c.run.head_sha[k]));
        c.pr.head.sha = c.run.head_sha.slice(0, k) + digit + c.run.head_sha.slice(k + 1);
      } else {
        c.pr.head.sha = otherHex40(rng, c.run.head_sha);
      }
      const gateway = prGateway(c);
      const r = await validatePullRequest(gateway, c.run, c.expectedPrNumber);
      const label = caseLabel(SEED, i, c);
      assert.equal(r.ok, false, label);
      if (!r.ok) assert.equal(r.reason, 'STALE', `${label} detail=${r.detail}`);
      assert.ok(!gateway.calls.some(call => call.startsWith('compareCommits:')), `${label} calls=${gateway.calls.join(',')}`);
    }
  });

  test('equal current head.sha and run.head_sha passes the stale check', async () => {
    const rng = createPrng(SEED + 1);
    for (let i = 0; i < ITERATIONS; i++) {
      const c = conformingPr(rng);
      const r = await validatePullRequest(prGateway(c), c.run, c.expectedPrNumber);
      const label = caseLabel(SEED + 1, i, c);
      assert.equal(r.ok, true, `${label} ${r.ok ? '' : `${r.reason}: ${r.detail}`}`);
      if (r.ok) assert.equal(r.value.headSha, c.run.head_sha, label);
    }
  });
});

// Property 6 generators produce well-formed paths only (non-empty segments, no ".", "..", backslash, NUL,
// or leading "/"). Malformed paths are rejected by design (fail closed) and are covered by a separate table.
const SEGMENT_ALPHABET = `${WORD}.`;
const protectedTopLevel = new Set(PROTECTED_ROOTS.map(r => r.split('/')[0]!));

function wellFormedSegment(rng: Prng): string {
  for (;;) {
    const s = rng.string(SEGMENT_ALPHABET, rng.int(1, 12));
    if (s !== '.' && s !== '..') return s;
  }
}

/** Well-formed path not under any protected root, including near misses of the roots. */
function unprotectedPath(rng: Prng): string {
  const kind = rng.int(0, 3);
  const tail = Array.from({ length: rng.int(0, 3) }, () => wellFormedSegment(rng));
  let head: string[];
  if (kind === 0) {
    head = [rng.pick(['.githubx', '.github-old', 'github', '.GitHub', 'x.github', 'docs/.github', 'src/.github'])];
  } else if (kind === 1) {
    head = ['Source', rng.pick(['scannerx', 'scanner-old', 'Scanner', 'contracts2', 'contract', 'Contracts', 'backend',
      'examples', 'tools'])];
  } else if (kind === 2) {
    head = [rng.pick(['source', 'Sources', 'SOURCE', 'lib']), rng.pick(['scanner', 'contracts'])];
  } else {
    let first = wellFormedSegment(rng);
    while (protectedTopLevel.has(first)) first = wellFormedSegment(rng);
    head = [first];
  }
  const path = [...head, ...tail].join('/');
  // Guard: the generator must never produce a protected path for the accepting half.
  if (PROTECTED_ROOTS.some(root => path === root || path.startsWith(`${root}/`))) {
    throw new Error(`generator produced protected path ${path}`);
  }
  return path;
}

function protectedPath(rng: Prng): string {
  const root = rng.pick(PROTECTED_ROOTS);
  if (rng.bool(0.1)) return root;
  return [root, ...Array.from({ length: rng.int(1, 4) }, () => wellFormedSegment(rng))].join('/');
}

const MALFORMED_PATHS: readonly string[] = [
  '', '/etc/passwd', '/README.md', 'a\\b', 'Source\\scanner\\x.ts', 'a\0b', './.github/x', 'docs/../.github/x',
  'a/./b', 'a//b', 'a/', '..', '.', 'Source//scanner/x',
];

describe('Property 6: Protected-path rejection (Validates: Requirements 3.5)', () => {
  const SEED = 0x6_3507;

  test('a set of well-formed paths with no protected path passes', async () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const paths = Array.from({ length: rng.int(0, 20) }, () => unprotectedPath(rng));
      const label = caseLabel(SEED, i, paths);
      const r = checkChangedPaths(paths);
      assert.equal(r.ok, true, `${label} ${r.ok ? '' : r.detail}`);
      if (r.ok) assert.equal(r.value, paths.length, label);
      if (i % 10 === 0) {
        const viaGateway = await validateChangedPaths(new FakeGateway({ changedFiles: { 7: paths } }), 7);
        assert.equal(viaGateway.ok, true, label);
      }
    }
  });

  test('a set containing at least one protected path is rejected with PROTECTED_PATH_CHANGED', async () => {
    const rng = createPrng(SEED + 1);
    for (let i = 0; i < ITERATIONS; i++) {
      const paths = Array.from({ length: rng.int(0, 20) }, () => unprotectedPath(rng));
      for (let k = rng.int(1, 3); k > 0; k--) paths.splice(rng.int(0, paths.length), 0, protectedPath(rng));
      const label = caseLabel(SEED + 1, i, paths);
      const r = checkChangedPaths(paths);
      assert.equal(r.ok, false, label);
      if (!r.ok) assert.equal(r.reason, 'PROTECTED_PATH_CHANGED', label);
      if (i % 10 === 0) {
        const viaGateway = await validateChangedPaths(new FakeGateway({ changedFiles: { 7: paths } }), 7);
        assert.equal(viaGateway.ok ? 'ok' : viaGateway.reason, 'PROTECTED_PATH_CHANGED', label);
      }
    }
  });

  test('malformed paths are rejected by design (fail closed)', () => {
    const rng = createPrng(SEED + 2);
    for (let i = 0; i < MALFORMED_PATHS.length * 8; i++) {
      const paths = Array.from({ length: rng.int(0, 10) }, () => unprotectedPath(rng));
      paths.splice(rng.int(0, paths.length), 0, MALFORMED_PATHS[i % MALFORMED_PATHS.length]!);
      const r = checkChangedPaths(paths);
      assert.equal(r.ok ? 'ok' : r.reason, 'PROTECTED_PATH_CHANGED', caseLabel(SEED + 2, i, paths));
    }
  });
});

const sha256Digest = (bytes: Uint8Array): string => `sha256:${createHash('sha256').update(bytes).digest('hex')}`;
const MAX_ARTIFACT_BYTES = 5 * 1024 * 1024;

function randomBytes(rng: Prng, length: number): Uint8Array {
  const bytes = new Uint8Array(length);
  for (let i = 0; i < length; i++) bytes[i] = rng.int(0, 255);
  return bytes;
}

function artifactFor(bytes: Uint8Array, runId: number, headSha: string): Artifact {
  return {
    id: 55, name: 'inclusiveci-evidence', size_in_bytes: bytes.byteLength, expired: false,
    digest: sha256Digest(bytes), workflow_run: { id: runId, head_sha: headSha },
  };
}

type ByteMutation = { kind: string; apply: (rng: Prng, artifact: Artifact, bytes: Uint8Array) => Uint8Array };

/** Each mutation keeps the artifact record well-formed and makes the downloaded bytes disagree with it. */
const BYTE_MUTATIONS: readonly ByteMutation[] = [
  {
    kind: 'flip one byte (same length, different sha256)',
    apply: (rng, _a, bytes) => {
      const out = bytes.slice();
      const k = rng.int(0, out.length - 1);
      out[k] = out[k]! ^ rng.int(1, 255);
      return out;
    },
  },
  {
    kind: 'truncate',
    apply: (rng, _a, bytes) => bytes.slice(0, rng.int(0, bytes.length - 1)),
  },
  {
    kind: 'append bytes',
    apply: (rng, _a, bytes) => {
      const extra = randomBytes(rng, rng.int(1, 64));
      const out = new Uint8Array(bytes.length + extra.length);
      out.set(bytes);
      out.set(extra, bytes.length);
      return out;
    },
  },
  {
    kind: 'declared digest of other bytes',
    apply: (rng, a, bytes) => {
      const other = bytes.slice();
      other[rng.int(0, other.length - 1)] ^= rng.int(1, 255);
      a.digest = sha256Digest(other);
      return bytes;
    },
  },
  {
    kind: 'declared size differs',
    apply: (rng, a, bytes) => {
      let size = rng.int(1, bytes.length + 64);
      if (size === bytes.length) size += 1;
      a.size_in_bytes = size;
      return bytes;
    },
  },
];

describe('Property 7: Artifact byte and digest integrity (Validates: Requirements 3.6)', () => {
  const SEED = 0x7_3606;

  test('bytes matching the declared size and digest are accepted', async () => {
    const rng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const bytes = randomBytes(rng, rng.int(1, 4096));
      const runId = rng.int(1, 2_000_000_000);
      const headSha = hex40(rng);
      const artifact = artifactFor(bytes, runId, headSha);
      const label = caseLabel(SEED, i, { length: bytes.length, digest: artifact.digest });
      const r = verifyArtifactBytes(artifact, bytes);
      assert.equal(r.ok, true, `${label} ${r.ok ? '' : r.detail}`);
      if (r.ok) assert.deepEqual(r.value, bytes, label);
      if (i % 10 === 0) {
        const gateway = new FakeGateway({ artifacts: { [runId]: [artifact] }, zips: { [artifact.id]: bytes } });
        const resolved = await resolveEvidenceArtifact(gateway, { id: runId, head_sha: headSha }, MAX_ARTIFACT_BYTES);
        assert.equal(resolved.ok, true, `${label} ${resolved.ok ? '' : resolved.detail}`);
        if (resolved.ok) assert.deepEqual(resolved.value.bytes, bytes, label);
      }
    }
  });

  test('bytes whose length or sha256 disagree with the declaration are rejected with DIGEST_MISMATCH', async () => {
    const rng = createPrng(SEED + 1);
    for (const mutation of BYTE_MUTATIONS) {
      for (let i = 0; i < ITERATIONS; i++) {
        const original = randomBytes(rng, rng.int(1, 4096));
        const runId = rng.int(1, 2_000_000_000);
        const headSha = hex40(rng);
        const artifact = artifactFor(original, runId, headSha);
        const downloaded = mutation.apply(rng, artifact, original);
        const label = `kind=${mutation.kind} ${caseLabel(SEED + 1, i, {
          length: original.length, downloadedLength: downloaded.length, size: artifact.size_in_bytes, digest: artifact.digest,
        })}`;
        const r = verifyArtifactBytes(artifact, downloaded);
        assert.equal(r.ok ? 'ok' : r.reason, 'DIGEST_MISMATCH', label);
        if (i % 10 === 0) {
          const gateway = new FakeGateway({ artifacts: { [runId]: [artifact] }, zips: { [artifact.id]: downloaded } });
          const resolved = await resolveEvidenceArtifact(gateway, { id: runId, head_sha: headSha }, MAX_ARTIFACT_BYTES);
          assert.equal(resolved.ok ? 'ok' : resolved.reason, 'DIGEST_MISMATCH', label);
        }
      }
    }
  });
});
