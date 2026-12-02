// Evidence document cross-field validation (Requirement 3.8).
//
// Every claim in the five allowlisted evidence documents is compared against values the ingester computed itself from
// fresh GitHub API reads and the trusted configuration. Any disagreement yields DOC_MISMATCH. The failure detail names
// only the document and the field path; it never includes document contents, because artifact bytes are untrusted.
//
// Field names follow Source/scanner/src/assemble.ts (ScanResult) and Source/scanner/src/provenance.ts (Provenance).
// identity.json is written by the scan workflow template with exactly these fields:
//   { "run_id": <number>, "run_attempt": <number>, "pull_request_number": <number>,
//     "head_sha": "<40-hex>", "base_sha": "<40-hex>", "merge_base": "<40-hex>", "runId": "<lowercase uuid>" }
import type { ReasonCode } from '../config.ts';
import { computeRunId } from '../runid.ts';

export type Side = 'BASE' | 'HEAD';

export const EVIDENCE_ENTRY_NAMES = Object.freeze([
  'BASE/scan-result.json',
  'BASE/provenance.json',
  'HEAD/scan-result.json',
  'HEAD/provenance.json',
  'identity.json',
] as const);
export type EvidenceEntryName = (typeof EVIDENCE_ENTRY_NAMES)[number];

/** Structurally identical to the ZIP parser's entry type; kept local so this module has no dependency on it. */
export interface EvidenceEntry {
  name: string;
  data: Uint8Array;
}

/** Values the ingester computed from GitHub API facts and trusted configuration. Never taken from the artifact. */
export interface ExpectedRunFacts {
  repositoryId: number;
  repositoryFullName: string;
  workflowRunId: number;
  runAttempt: number;
  pullRequestNumber: number;
  /** Current pull request base.sha (identity.json base_sha). */
  pullRequestBaseSha: string;
  /** Merge base from the compare API: the BASE side commit and comparison.baseSha. */
  mergeBaseSha: string;
  /** Current pull request head.sha, equal to run.head_sha: the HEAD side commit and comparison.headSha. */
  headSha: string;
  trustedRevision: string;
  trustedManifestSha256: string;
  trustedConfigurationHash: string;
}

export const SCAN_RESULT_SCHEMA_VERSION = '2.0.0';
export const PROVENANCE_VERSION = '1.1.0';
export const BASE_SELECTION = 'MERGE_BASE';
export const RUN_STATUSES: readonly string[] = Object.freeze(['COMPLETE', 'INCOMPLETE', 'ERROR']);

export interface ValidatedSide {
  /** Original bytes, unchanged, for upload. */
  scanResultBytes: Uint8Array;
  provenanceBytes: Uint8Array;
  runStatus: string;
}

export interface ValidatedEvidence {
  runId: string;
  BASE: ValidatedSide;
  HEAD: ValidatedSide;
}

export type DocumentsResult =
  | { ok: true; evidence: ValidatedEvidence }
  | { ok: false; reason: ReasonCode; detail: string };

type JsonObject = Record<string, unknown>;

const isObject = (v: unknown): v is JsonObject => typeof v === 'object' && v !== null && !Array.isArray(v);

class Mismatch extends Error {}

/** Strict decode: valid UTF-8 (fatal), no BOM tolerance, JSON whose top level is an object. */
export function parseJsonObject(bytes: Uint8Array): JsonObject | undefined {
  let text: string;
  try {
    // ignoreBOM: true keeps a leading BOM in the text, so JSON.parse rejects it.
    text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
  } catch {
    return undefined;
  }
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch {
    return undefined;
  }
  return isObject(value) ? value : undefined;
}

/** Field reader that records the document name so mismatches report "<document>: <field path>" only. */
class Doc {
  readonly name: string;
  readonly root: JsonObject;
  constructor(name: string, root: JsonObject) {
    this.name = name;
    this.root = root;
  }

  private get(path: string): unknown {
    let current: unknown = this.root;
    for (const key of path.split('.')) {
      if (!isObject(current) || !Object.hasOwn(current, key)) return undefined;
      current = current[key];
    }
    return current;
  }

  private fail(path: string): never {
    throw new Mismatch(`${this.name}: ${path}`);
  }

  /** Strict equality against a string or number; type must match exactly. */
  expect(path: string, expected: string | number | boolean): void {
    if (this.get(path) !== expected) this.fail(path);
  }

  expectOneOf(path: string, allowed: readonly string[]): string {
    const value = this.get(path);
    if (typeof value !== 'string' || !allowed.includes(value)) this.fail(path);
    return value;
  }

  expectEmptyArray(path: string): void {
    const value = this.get(path);
    if (!Array.isArray(value) || value.length !== 0) this.fail(path);
  }
}

function sideCommit(side: Side, facts: ExpectedRunFacts): string {
  return side === 'BASE' ? facts.mergeBaseSha : facts.headSha;
}

function checkScanResult(doc: Doc, side: Side, runId: string, facts: ExpectedRunFacts): string {
  doc.expect('schemaVersion', SCAN_RESULT_SCHEMA_VERSION);
  doc.expect('runId', runId);
  doc.expect('attempt', facts.runAttempt);
  doc.expect('repository.id', facts.repositoryId);
  doc.expect('repository.fullName', facts.repositoryFullName);
  doc.expect('pullRequestNumber', facts.pullRequestNumber);
  doc.expect('side', side);
  doc.expect('commitSha', sideCommit(side, facts));
  doc.expect('comparison.baseSelection', BASE_SELECTION);
  doc.expect('comparison.baseSha', facts.mergeBaseSha);
  doc.expect('comparison.headSha', facts.headSha);
  doc.expect('scanner.revision', facts.trustedRevision);
  doc.expect('manifest.sha256', facts.trustedManifestSha256);
  doc.expect('configurationHash', facts.trustedConfigurationHash);
  doc.expect('toolchain.executableOverride', false);
  return doc.expectOneOf('runStatus', RUN_STATUSES);
}

function checkProvenance(doc: Doc, side: Side, facts: ExpectedRunFacts): void {
  doc.expect('provenanceVersion', PROVENANCE_VERSION);
  doc.expect('mode', 'canonical');
  doc.expectEmptyArray('relaxedCanonicalPreconditions');
  doc.expect('scanner.revision', facts.trustedRevision);
  doc.expect('scanner.trustedTreeClean', true);
  doc.expect('build.kind', 'scanner-build');
  doc.expect('build.commitSha', sideCommit(side, facts));
  doc.expect('configuration.manifestSha256', facts.trustedManifestSha256);
  doc.expect('configurationHash', facts.trustedConfigurationHash);
}

function checkIdentity(doc: Doc, runId: string, facts: ExpectedRunFacts): void {
  doc.expect('run_id', facts.workflowRunId);
  doc.expect('run_attempt', facts.runAttempt);
  doc.expect('pull_request_number', facts.pullRequestNumber);
  doc.expect('head_sha', facts.headSha);
  doc.expect('base_sha', facts.pullRequestBaseSha);
  doc.expect('merge_base', facts.mergeBaseSha);
  doc.expect('runId', runId);
}

const mismatch = (detail: string): DocumentsResult => ({ ok: false, reason: 'DOC_MISMATCH', detail });

/**
 * Validate the five evidence documents against ingester-computed facts. Never throws for untrusted input.
 * Requires exactly the allowlisted entry names, each once.
 */
export function validateEvidenceDocuments(entries: readonly EvidenceEntry[], facts: ExpectedRunFacts): DocumentsResult {
  const byName = new Map<string, Uint8Array>();
  for (const entry of entries) {
    if (!(EVIDENCE_ENTRY_NAMES as readonly string[]).includes(entry.name)) return mismatch('unexpected evidence entry');
    if (byName.has(entry.name)) return mismatch(`${entry.name}: duplicate entry`);
    byName.set(entry.name, entry.data);
  }
  const docs = new Map<EvidenceEntryName, Doc>();
  for (const name of EVIDENCE_ENTRY_NAMES) {
    const bytes = byName.get(name);
    if (bytes === undefined) return mismatch(`${name}: missing`);
    const root = parseJsonObject(bytes);
    if (root === undefined) return mismatch(`${name}: not a JSON object`);
    docs.set(name, new Doc(name, root));
  }

  const runId = computeRunId(facts.repositoryId, facts.workflowRunId);
  try {
    const baseStatus = checkScanResult(docs.get('BASE/scan-result.json')!, 'BASE', runId, facts);
    checkProvenance(docs.get('BASE/provenance.json')!, 'BASE', facts);
    const headStatus = checkScanResult(docs.get('HEAD/scan-result.json')!, 'HEAD', runId, facts);
    checkProvenance(docs.get('HEAD/provenance.json')!, 'HEAD', facts);
    checkIdentity(docs.get('identity.json')!, runId, facts);
    return {
      ok: true,
      evidence: {
        runId,
        BASE: { scanResultBytes: byName.get('BASE/scan-result.json')!, provenanceBytes: byName.get('BASE/provenance.json')!, runStatus: baseStatus },
        HEAD: { scanResultBytes: byName.get('HEAD/scan-result.json')!, provenanceBytes: byName.get('HEAD/provenance.json')!, runStatus: headStatus },
      },
    };
  } catch (error) {
    if (error instanceof Mismatch) return mismatch(error.message);
    throw error;
  }
}
