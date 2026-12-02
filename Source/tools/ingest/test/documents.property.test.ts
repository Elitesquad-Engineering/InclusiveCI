// Property 10: Evidence document cross-field agreement.
// **Validates: Requirements 3.8**
//
// For any evidence document whose checked field disagrees with the ingester-computed value (runId, attempt, repository
// id or full name, pull request number, side, commitSha, comparison base or head, scanner.revision, manifest sha256,
// configurationHash, provenance mode, scanner.trustedTreeClean, or presence of runStatus), document validation rejects
// with DOC_MISMATCH; a document agreeing on every checked field is accepted.
//
// Generated fact sets are applied consistently to copies of the fixture documents in test/fixtures/evidence/. Each
// iteration then applies one single-field mutation per checked field and asserts that the failure detail is exactly
// "<document>: <field path>", which names the field but never carries document values.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { computeRunId } from '../src/runid.ts';
import {
  EVIDENCE_ENTRY_NAMES,
  RUN_STATUSES,
  validateEvidenceDocuments,
  type EvidenceEntry,
  type EvidenceEntryName,
  type ExpectedRunFacts,
  type Side,
} from '../src/validate/documents.ts';
import { caseLabel, createPrng, type Prng } from './support/prng.ts';

const SEED = 0x0d0c_3008;
const ITERATIONS = 150;

type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
type JsonObject = { [key: string]: Json };
type Docs = Record<EvidenceEntryName, JsonObject>;

const FIXTURES = new URL('./fixtures/evidence/', import.meta.url);
const FIXTURE_DOCS: Readonly<Docs> = Object.freeze(
  Object.fromEntries(
    EVIDENCE_ENTRY_NAMES.map(name => [name, JSON.parse(readFileSync(new URL(name, FIXTURES), 'utf8')) as JsonObject]),
  ) as Docs,
);

const HEX = '0123456789abcdef';
const NAME_ALPHABET = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_.';
const sha = (prng: Prng, length = 40): string => prng.string(HEX, length);

function generateFacts(prng: Prng): ExpectedRunFacts {
  const mergeBaseSha = sha(prng);
  let headSha = sha(prng);
  while (headSha === mergeBaseSha) headSha = sha(prng);
  return {
    repositoryId: prng.int(1, 2 ** 40),
    repositoryFullName: `${prng.string(NAME_ALPHABET, prng.int(1, 39))}/${prng.string(NAME_ALPHABET, prng.int(1, 60))}`,
    workflowRunId: prng.int(1, Number.MAX_SAFE_INTEGER),
    runAttempt: prng.int(1, 100),
    pullRequestNumber: prng.int(1, 1_000_000),
    // The PR base tip often differs from the merge base once the base branch moves on.
    pullRequestBaseSha: prng.bool() ? mergeBaseSha : sha(prng),
    mergeBaseSha,
    headSha,
    trustedRevision: sha(prng),
    trustedManifestSha256: sha(prng, 64),
    trustedConfigurationHash: sha(prng, 64),
  };
}

const clone = <T>(value: T): T => structuredClone(value);

function getPath(root: JsonObject, path: string): Json | undefined {
  let current: Json | undefined = root;
  for (const key of path.split('.')) {
    if (current === null || typeof current !== 'object' || Array.isArray(current) || !Object.hasOwn(current, key)) {
      return undefined;
    }
    current = current[key];
  }
  return current;
}

/** Set a dot-separated path; value undefined deletes the last key. Parents must exist. */
function setPath(root: JsonObject, path: string, value: Json | undefined): void {
  const keys = path.split('.');
  let target = root;
  for (const key of keys.slice(0, -1)) target = target[key] as JsonObject;
  const last = keys[keys.length - 1]!;
  if (value === undefined) delete target[last];
  else target[last] = value;
}

const commitFor = (side: Side, facts: ExpectedRunFacts): string => (side === 'BASE' ? facts.mergeBaseSha : facts.headSha);

/** Fixture documents with every checked field rewritten to agree with the given facts. */
function buildDocs(facts: ExpectedRunFacts, runStatuses: Record<Side, string>): Docs {
  const runId = computeRunId(facts.repositoryId, facts.workflowRunId);
  const docs = clone(FIXTURE_DOCS) as Docs;
  for (const side of ['BASE', 'HEAD'] as const) {
    const scan = docs[`${side}/scan-result.json`];
    setPath(scan, 'runId', runId);
    setPath(scan, 'attempt', facts.runAttempt);
    setPath(scan, 'repository.id', facts.repositoryId);
    setPath(scan, 'repository.fullName', facts.repositoryFullName);
    setPath(scan, 'pullRequestNumber', facts.pullRequestNumber);
    setPath(scan, 'side', side);
    setPath(scan, 'commitSha', commitFor(side, facts));
    setPath(scan, 'comparison.baseSha', facts.mergeBaseSha);
    setPath(scan, 'comparison.headSha', facts.headSha);
    setPath(scan, 'scanner.revision', facts.trustedRevision);
    setPath(scan, 'manifest.sha256', facts.trustedManifestSha256);
    setPath(scan, 'configurationHash', facts.trustedConfigurationHash);
    setPath(scan, 'runStatus', runStatuses[side]);

    const prov = docs[`${side}/provenance.json`];
    setPath(prov, 'scanner.revision', facts.trustedRevision);
    setPath(prov, 'build.commitSha', commitFor(side, facts));
    setPath(prov, 'configuration.manifestSha256', facts.trustedManifestSha256);
    setPath(prov, 'configurationHash', facts.trustedConfigurationHash);
  }
  const identity = docs['identity.json'];
  setPath(identity, 'run_id', facts.workflowRunId);
  setPath(identity, 'run_attempt', facts.runAttempt);
  setPath(identity, 'pull_request_number', facts.pullRequestNumber);
  setPath(identity, 'head_sha', facts.headSha);
  setPath(identity, 'base_sha', facts.pullRequestBaseSha);
  setPath(identity, 'merge_base', facts.mergeBaseSha);
  setPath(identity, 'runId', runId);
  return docs;
}

const encoder = new TextEncoder();
function toEntries(docs: Docs, prng: Prng): EvidenceEntry[] {
  const entries = EVIDENCE_ENTRY_NAMES.map(name => ({
    name: name as string,
    data: encoder.encode(JSON.stringify(docs[name], null, prng.pick([0, 2]))),
  }));
  // Entry order is not significant; shuffle to show that.
  for (let i = entries.length - 1; i > 0; i--) {
    const j = prng.int(0, i);
    [entries[i], entries[j]] = [entries[j]!, entries[i]!];
  }
  return entries;
}

type FieldKind = 'sha' | 'uuid' | 'name' | 'int' | 'constant' | 'true' | 'false' | 'emptyArray' | 'runStatus';
interface Field {
  doc: EvidenceEntryName;
  path: string;
  kind: FieldKind;
}

const SCAN_FIELDS: ReadonlyArray<[string, FieldKind]> = [
  ['schemaVersion', 'constant'],
  ['runId', 'uuid'],
  ['attempt', 'int'],
  ['repository.id', 'int'],
  ['repository.fullName', 'name'],
  ['pullRequestNumber', 'int'],
  ['side', 'constant'],
  ['commitSha', 'sha'],
  ['comparison.baseSelection', 'constant'],
  ['comparison.baseSha', 'sha'],
  ['comparison.headSha', 'sha'],
  ['scanner.revision', 'sha'],
  ['manifest.sha256', 'sha'],
  ['configurationHash', 'sha'],
  ['toolchain.executableOverride', 'false'],
  ['runStatus', 'runStatus'],
];
const PROVENANCE_FIELDS: ReadonlyArray<[string, FieldKind]> = [
  ['provenanceVersion', 'constant'],
  ['mode', 'constant'],
  ['relaxedCanonicalPreconditions', 'emptyArray'],
  ['scanner.revision', 'sha'],
  ['scanner.trustedTreeClean', 'true'],
  ['build.kind', 'constant'],
  ['build.commitSha', 'sha'],
  ['configuration.manifestSha256', 'sha'],
  ['configurationHash', 'sha'],
];
const IDENTITY_FIELDS: ReadonlyArray<[string, FieldKind]> = [
  ['run_id', 'int'],
  ['run_attempt', 'int'],
  ['pull_request_number', 'int'],
  ['head_sha', 'sha'],
  ['base_sha', 'sha'],
  ['merge_base', 'sha'],
  ['runId', 'uuid'],
];

const FIELDS: readonly Field[] = Object.freeze([
  ...(['BASE', 'HEAD'] as const).flatMap(side => [
    ...SCAN_FIELDS.map(([path, kind]) => ({ doc: `${side}/scan-result.json` as EvidenceEntryName, path, kind })),
    ...PROVENANCE_FIELDS.map(([path, kind]) => ({ doc: `${side}/provenance.json` as EvidenceEntryName, path, kind })),
  ]),
  ...IDENTITY_FIELDS.map(([path, kind]) => ({ doc: 'identity.json' as EvidenceEntryName, path, kind })),
]);

const CANARY = 'LEAK_CANARY_';

/** A value of the same JSON type as `current` that differs from it. */
function wrongValue(prng: Prng, field: Field, current: Json, facts: ExpectedRunFacts): Json {
  switch (field.kind) {
    case 'sha': {
      const s = current as string;
      const options = [
        () => sha(prng, s.length),
        () => s.toUpperCase(), // same hex, wrong case
        () => s.slice(0, -1), // truncated
        () => `${s}0`, // extended
      ];
      // Commit-like fields also try the other side's commit or the PR base tip.
      const others = [facts.mergeBaseSha, facts.headSha, facts.pullRequestBaseSha, facts.trustedRevision];
      options.push(() => prng.pick(others));
      for (;;) {
        const v = prng.pick(options)();
        if (v !== s) return v;
      }
    }
    case 'uuid': {
      const s = current as string;
      for (;;) {
        const v = prng.pick([
          () => computeRunId(prng.int(1, 2 ** 40), prng.int(1, Number.MAX_SAFE_INTEGER)),
          () => computeRunId(facts.workflowRunId, facts.repositoryId), // swapped name order
          () => computeRunId(facts.repositoryId, facts.workflowRunId > 1 ? facts.workflowRunId - 1 : 2),
          () => s.toUpperCase(),
          () => s.replaceAll('-', ''),
        ])();
        if (v !== s) return v;
      }
    }
    case 'name':
      return `${CANARY}${prng.string(NAME_ALPHABET, prng.int(1, 20))}/${prng.string(NAME_ALPHABET, prng.int(1, 20))}`;
    case 'int': {
      const n = current as number;
      for (;;) {
        const v = prng.pick([() => n + prng.int(1, 1000), () => n - prng.int(1, 1000), () => n + 0.5, () => -n, () => 0])();
        if (v !== n) return v;
      }
    }
    case 'constant': {
      const s = current as string;
      for (;;) {
        const v = prng.pick([
          () => `${CANARY}${prng.string(NAME_ALPHABET, prng.int(1, 12))}`,
          () => s.toLowerCase(),
          () => s.toUpperCase(),
          () => ` ${s}`,
          () => `${s} `,
          () => '',
          // Plausible neighbours: diagnostic mode, other side, other base selection, other versions/kinds.
          () => prng.pick(['diagnostic', 'relaxed', 'HEAD', 'BASE', 'BASE_TIP', '2.0.1', '1.0.0', '1.1.1', 'app-dist']),
        ])();
        if (v !== s) return v;
      }
    }
    case 'true':
      return false;
    case 'false':
      return true;
    case 'emptyArray':
      return [`${CANARY}${prng.string(NAME_ALPHABET, prng.int(1, 12))}`];
    case 'runStatus':
      for (;;) {
        const v = prng.pick([
          () => `${CANARY}${prng.string(NAME_ALPHABET, prng.int(1, 8))}`,
          () => (current as string).toLowerCase(),
          () => 'PASSED',
          () => '',
        ])();
        if (!RUN_STATUSES.includes(v)) return v;
      }
  }
}

/** A value of a different JSON type that could plausibly be confused with `current`. */
function wrongType(prng: Prng, current: Json): Json {
  const candidates: Json[] = [null, {}, [current]];
  if (typeof current === 'string') candidates.push(prng.int(0, 1000), true, { value: current });
  if (typeof current === 'number') candidates.push(String(current), current === 1, [current]);
  if (typeof current === 'boolean') candidates.push(String(current), current ? 1 : 0);
  if (Array.isArray(current)) candidates.push('', 0, false);
  return prng.pick(candidates);
}

type MutationKind = 'wrongValue' | 'wrongType' | 'missing';
const MUTATION_KINDS: readonly MutationKind[] = ['wrongValue', 'wrongType', 'missing'];

const assertRejected = (
  entries: EvidenceEntry[],
  facts: ExpectedRunFacts,
  expectedDetail: string,
  label: string,
  injected?: Json,
): void => {
  const result = validateEvidenceDocuments(entries, facts);
  assert.equal(result.ok, false, `${label}: expected DOC_MISMATCH but documents were accepted`);
  if (result.ok) return;
  assert.equal(result.reason, 'DOC_MISMATCH', label);
  assert.equal(result.detail, expectedDetail, label);
  assert.ok(!result.detail.includes(CANARY), `${label}: detail echoes document contents`);
  if (typeof injected === 'string' && injected.length >= 8) {
    assert.ok(!result.detail.includes(injected), `${label}: detail echoes the mutated value`);
  }
};

describe('Property 10: evidence document cross-field agreement', () => {
  test(`documents built from generated facts are accepted (${ITERATIONS} cases)`, () => {
    const prng = createPrng(SEED);
    for (let i = 0; i < ITERATIONS; i++) {
      const facts = generateFacts(prng);
      const statuses = { BASE: prng.pick(RUN_STATUSES), HEAD: prng.pick(RUN_STATUSES) };
      const entries = toEntries(buildDocs(facts, statuses), prng);
      const label = caseLabel(SEED, i, facts);
      const result = validateEvidenceDocuments(entries, facts);
      assert.equal(result.ok, true, `${label}: ${result.ok ? '' : result.detail}`);
      if (!result.ok) continue;
      assert.equal(result.evidence.runId, computeRunId(facts.repositoryId, facts.workflowRunId), label);
      assert.equal(result.evidence.BASE.runStatus, statuses.BASE, label);
      assert.equal(result.evidence.HEAD.runStatus, statuses.HEAD, label);
      const byName = new Map(entries.map(e => [e.name, e.data]));
      assert.equal(result.evidence.BASE.scanResultBytes, byName.get('BASE/scan-result.json'), label);
      assert.equal(result.evidence.HEAD.provenanceBytes, byName.get('HEAD/provenance.json'), label);
    }
  });

  test(`any single checked-field mutation yields DOC_MISMATCH naming only that field (${ITERATIONS} x ${FIELDS.length} cases)`, () => {
    const prng = createPrng(SEED + 1);
    for (let i = 0; i < ITERATIONS; i++) {
      const facts = generateFacts(prng);
      const statuses = { BASE: prng.pick(RUN_STATUSES), HEAD: prng.pick(RUN_STATUSES) };
      const valid = buildDocs(facts, statuses);
      for (const field of FIELDS) {
        const current = getPath(valid[field.doc], field.path);
        assert.notEqual(current, undefined, `fixture lacks ${field.doc}: ${field.path}`);
        const kind = prng.pick(MUTATION_KINDS);
        const value =
          kind === 'missing' ? undefined : kind === 'wrongType' ? wrongType(prng, current!) : wrongValue(prng, field, current!, facts);
        const docs = clone(valid);
        setPath(docs[field.doc], field.path, value);
        const label = caseLabel(SEED + 1, i, { field: `${field.doc}: ${field.path}`, kind, value: value ?? '<deleted>', facts });
        assertRejected(toEntries(docs, prng), facts, `${field.doc}: ${field.path}`, label, value);
      }
    }
  });

  test(`targeted mutations from the requirement yield DOC_MISMATCH (${ITERATIONS} cases each)`, () => {
    const prng = createPrng(SEED + 2);
    for (let i = 0; i < ITERATIONS; i++) {
      const facts = generateFacts(prng);
      const valid = buildDocs(facts, { BASE: prng.pick(RUN_STATUSES), HEAD: prng.pick(RUN_STATUSES) });
      const side = prng.pick(['BASE', 'HEAD'] as const);
      const other: Side = side === 'BASE' ? 'HEAD' : 'BASE';
      const label = (name: string) => caseLabel(SEED + 2, i, { mutation: name, side, facts });
      const run = (name: string, change: (docs: Docs) => void, detail: string, f = facts): void => {
        const docs = clone(valid);
        change(docs);
        assertRejected(toEntries(docs, prng), f, detail, label(name));
      };

      // side field claims the other side.
      run('side swap', d => setPath(d[`${side}/scan-result.json`], 'side', other), `${side}/scan-result.json: side`);
      // commitSha is the other side's commit.
      run('commitSha swap', d => setPath(d[`${side}/scan-result.json`], 'commitSha', commitFor(other, facts)), `${side}/scan-result.json: commitSha`);
      // comparison base and head exchanged.
      run(
        'comparison swap',
        d => {
          setPath(d[`${side}/scan-result.json`], 'comparison.baseSha', facts.headSha);
          setPath(d[`${side}/scan-result.json`], 'comparison.headSha', facts.mergeBaseSha);
        },
        `${side}/scan-result.json: comparison.baseSha`,
      );
      // Whole BASE and HEAD documents stored under each other's names.
      run(
        'BASE/HEAD scan-result swap',
        d => ([d['BASE/scan-result.json'], d['HEAD/scan-result.json']] = [d['HEAD/scan-result.json'], d['BASE/scan-result.json']]),
        'BASE/scan-result.json: side',
      );
      run(
        'BASE/HEAD provenance swap',
        d => ([d['BASE/provenance.json'], d['HEAD/provenance.json']] = [d['HEAD/provenance.json'], d['BASE/provenance.json']]),
        'BASE/provenance.json: build.commitSha',
      );
      // Scanner revision differs from the trusted revision.
      let revision = sha(prng);
      while (revision === facts.trustedRevision) revision = sha(prng);
      run('scan-result scanner revision', d => setPath(d[`${side}/scan-result.json`], 'scanner.revision', revision), `${side}/scan-result.json: scanner.revision`);
      run('provenance scanner revision', d => setPath(d[`${side}/provenance.json`], 'scanner.revision', revision), `${side}/provenance.json: scanner.revision`);
      // Non-canonical provenance mode.
      run('non-canonical mode', d => setPath(d[`${side}/provenance.json`], 'mode', prng.pick(['diagnostic', 'Canonical', 'CANONICAL', 'relaxed'])), `${side}/provenance.json: mode`);
      // Untrusted scanner tree.
      run('trustedTreeClean false', d => setPath(d[`${side}/provenance.json`], 'scanner.trustedTreeClean', false), `${side}/provenance.json: scanner.trustedTreeClean`);
      // runStatus absent.
      run('runStatus missing', d => setPath(d[`${side}/scan-result.json`], 'runStatus', undefined), `${side}/scan-result.json: runStatus`);
      // runId computed from a different repository/run pair, written consistently into every document.
      let otherRunId = facts.workflowRunId;
      while (otherRunId === facts.workflowRunId) otherRunId = prng.int(1, Number.MAX_SAFE_INTEGER);
      const wrongRunId = computeRunId(facts.repositoryId, otherRunId);
      run(
        'consistent wrong runId',
        d => {
          for (const s of ['BASE', 'HEAD'] as const) setPath(d[`${s}/scan-result.json`], 'runId', wrongRunId);
          setPath(d['identity.json'], 'runId', wrongRunId);
        },
        'BASE/scan-result.json: runId',
      );
      // Documents agree with each other but the GitHub-reported run id differs, so the recomputed runId differs.
      run('facts run id differs', () => {}, 'BASE/scan-result.json: runId', { ...facts, workflowRunId: otherRunId });
      // Attempt differs from the GitHub-reported run_attempt.
      run('facts attempt differs', () => {}, 'BASE/scan-result.json: attempt', { ...facts, runAttempt: facts.runAttempt === 100 ? 99 : facts.runAttempt + 1 });
    }
  });
});
