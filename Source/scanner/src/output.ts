// Scanner-owned output directory: safety checks, removal of previous scanner outputs, evidence files, contract
// validation, and atomic publication.
//
// The scanner owns only these names inside <out>: scan-result.json, diagnostic-scan-result.json, provenance.json,
// evidence/, and temporary files starting with TEMP_PREFIX. Nothing else is ever deleted.
// - Previous owned outputs are removed when a run starts, so a failed or interrupted run cannot leave an earlier
//   result or evidence behind. Until a result is published, an interruption or failure removes this run's outputs too.
// - The result is validated only through src/contract.ts (validateScanResult, canonical flag from the run's mode),
//   every evidenceRef is checked to be a file written by this run inside <out>, and then provenance.json and the
//   mode-specific result file are written atomically (temporary file in the same directory, fsync, rename).
// - The result file name is derived from the mode: canonical -> scan-result.json, diagnostic ->
//   diagnostic-scan-result.json. The scanner never writes or renames a diagnostic result to scan-result.json.
import { randomBytes } from 'node:crypto';
import {
  closeSync, constants, fsyncSync, lstatSync, mkdirSync, openSync, readdirSync, realpathSync, renameSync, rmSync,
  unlinkSync, writeSync,
} from 'node:fs';
import type { Stats } from 'node:fs';
import { isAbsolute, join, relative, resolve, sep } from 'node:path';
import type { CleanupStack } from './cleanup.ts';
import { validateScanResult } from './contract.ts';
import { ConfigurationError } from './errors.ts';
import type { Manifest } from './manifest.ts';
import type { ModeDecision } from './mode.ts';
import type { Provenance } from './provenance.ts';
import type { ScanResult } from './assemble.ts';

export const CANONICAL_RESULT_FILE = 'scan-result.json';
export const DIAGNOSTIC_RESULT_FILE = 'diagnostic-scan-result.json';
export const PROVENANCE_FILE = 'provenance.json';
export const EVIDENCE_DIR = 'evidence';
export const TEMP_PREFIX = '.inclusiveci-tmp-';
const OWNED_NAMES: readonly string[] = [CANONICAL_RESULT_FILE, DIAGNOSTIC_RESULT_FILE, PROVENANCE_FILE, EVIDENCE_DIR];
/** The only repository location an output directory may be in (repository-relative). */
export const IN_REPO_OUTPUT_ROOT = 'Source/scanner/out';

const KEBAB = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const EVIDENCE_FILE = /^[a-z0-9]+(?:-[a-z0-9]+)*\.(?:json|png)$/;
const NOFOLLOW = constants.O_NOFOLLOW ?? 0;
const CREATE_EXCLUSIVE = constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | NOFOLLOW;

/** Result file name for a mode. Derived from the canonical flag only. */
export function resultFileName(canonical: boolean): typeof CANONICAL_RESULT_FILE | typeof DIAGNOSTIC_RESULT_FILE {
  return canonical ? CANONICAL_RESULT_FILE : DIAGNOSTIC_RESULT_FILE;
}

function isWithin(parent: string, child: string): boolean {
  const rel = relative(parent, child);
  return rel === '' || (rel !== '..' && !rel.startsWith(`..${sep}`) && !isAbsolute(rel));
}

function refuse(reason: string): never {
  throw new ConfigurationError('OUTPUT_DIR_REFUSED', `The output directory is refused: ${reason}.`);
}

function checkLocation(dir: string, repoRoot: string): void {
  if (dir === repoRoot) refuse('it is the repository root');
  if (isWithin(dir, repoRoot)) refuse('it contains the repository');
  if (isWithin(repoRoot, dir) && !isWithin(join(repoRoot, ...IN_REPO_OUTPUT_ROOT.split('/')), dir)) {
    refuse(`inside the repository only ${IN_REPO_OUTPUT_ROOT}/ may be used (trusted source directories are never output)`);
  }
}

function lstatOrNull(path: string): Stats | null {
  try {
    return lstatSync(path);
  } catch {
    return null;
  }
}

/**
 * Validates and creates the output directory. Refuses the repository root, any ancestor of it, any location inside
 * the repository other than Source/scanner/out, and a symbolic link. Returns the real absolute path.
 */
export function prepareOutputDir(outDir: string, repoRoot: string): string {
  const realRepo = realpathSync(repoRoot);
  const abs = resolve(outDir);
  checkLocation(abs, resolve(repoRoot));
  checkLocation(abs, realRepo);
  const stat = lstatOrNull(abs);
  if (stat?.isSymbolicLink()) refuse('it is a symbolic link');
  if (stat !== null && !stat.isDirectory()) refuse('it is not a directory');
  if (stat === null) mkdirSync(abs, { recursive: true });
  const real = realpathSync(abs);
  checkLocation(real, realRepo);
  const after = lstatSync(abs);
  if (after.isSymbolicLink() || !after.isDirectory()) refuse('it is not a plain directory');
  return real;
}

/** Removes only scanner-owned outputs (result files, provenance.json, evidence/, scanner temp files). */
export function removeOwnedOutputs(outDir: string): void {
  const names = [...OWNED_NAMES, ...readdirSync(outDir).filter(name => name.startsWith(TEMP_PREFIX))];
  for (const name of names) {
    const path = join(outDir, name);
    const stat = lstatOrNull(path);
    if (stat === null) continue;
    // A symbolic link is removed itself; its target is never followed.
    if (stat.isSymbolicLink() || !stat.isDirectory()) unlinkSync(path);
    else rmSync(path, { recursive: true, force: true, maxRetries: 3 });
  }
}

function writeAll(fd: number, data: Buffer): void {
  let offset = 0;
  while (offset < data.length) offset += writeSync(fd, data, offset, data.length - offset);
}

function fsyncDirectory(dir: string): void {
  let fd: number | undefined;
  try {
    fd = openSync(dir, constants.O_RDONLY);
    fsyncSync(fd);
  } catch {
    // Some platforms do not support fsync on a directory; the rename itself is still atomic.
  } finally {
    if (fd !== undefined) closeSync(fd);
  }
}

/** Writes dir/name atomically: exclusive temporary file in the same directory, fsync, rename, directory fsync. */
export function atomicWriteFile(dir: string, name: string, content: string | Buffer): void {
  const tmp = join(dir, `${TEMP_PREFIX}${randomBytes(8).toString('hex')}-${name}`);
  try {
    const fd = openSync(tmp, CREATE_EXCLUSIVE, 0o644);
    try {
      writeAll(fd, typeof content === 'string' ? Buffer.from(content, 'utf8') : content);
      fsyncSync(fd);
    } finally {
      closeSync(fd);
    }
    renameSync(tmp, join(dir, name));
  } catch (error) {
    rmSync(tmp, { force: true });
    throw error;
  }
  fsyncDirectory(dir);
}

/** Writes evidence files under <out>/evidence/<componentId>/<stateId>/ and records every path it wrote. */
export class EvidenceWriter {
  readonly outDir: string;
  readonly #written = new Set<string>();
  constructor(outDir: string) {
    this.outDir = outDir;
  }
  /** Relative path (evidence/<componentId>/<stateId>/<fileName>) built only from validated IDs. */
  static relativePath(componentId: string, stateId: string, fileName: string): string {
    if (!KEBAB.test(componentId) || !KEBAB.test(stateId) || !EVIDENCE_FILE.test(fileName)) {
      throw new ConfigurationError('EVIDENCE_PATH_INVALID', 'Evidence paths must be built from kebab-case manifest IDs.');
    }
    return `${EVIDENCE_DIR}/${componentId}/${stateId}/${fileName}`;
  }
  /** Writes one new file (never overwrites, never follows a symbolic link) and returns its relative path. */
  write(componentId: string, stateId: string, fileName: string, content: string | Buffer): string {
    const rel = EvidenceWriter.relativePath(componentId, stateId, fileName);
    let dir = this.outDir;
    for (const segment of rel.split('/').slice(0, -1)) {
      dir = join(dir, segment);
      if (lstatOrNull(dir) === null) mkdirSync(dir);
      const stat = lstatSync(dir);
      if (stat.isSymbolicLink() || !stat.isDirectory()) {
        throw new ConfigurationError('EVIDENCE_PATH_INVALID', `Evidence directory ${relative(this.outDir, dir)} is not a plain directory.`);
      }
    }
    const fd = openSync(join(this.outDir, ...rel.split('/')), CREATE_EXCLUSIVE, 0o644);
    try {
      writeAll(fd, typeof content === 'string' ? Buffer.from(content, 'utf8') : content);
      fsyncSync(fd);
    } finally {
      closeSync(fd);
    }
    this.#written.add(rel);
    return rel;
  }
  /** Relative paths written by this run, sorted. */
  files(): string[] {
    return [...this.#written].sort();
  }
  /**
   * Throws unless rel was written by this run and is still a regular file inside the output directory,
   * with no symbolic link on its path.
   */
  assertOwnedFile(rel: string): void {
    const fail = (why: string): never => {
      throw new ConfigurationError('EVIDENCE_REF_INVALID', `Evidence reference ${JSON.stringify(rel.slice(0, 200))} ${why}.`);
    };
    if (!this.#written.has(rel)) fail('was not written by this run');
    if (isAbsolute(rel) || rel.split('/').some(s => s === '..' || s === '.' || s === '')) fail('is not a plain relative path');
    const abs = resolve(this.outDir, ...rel.split('/'));
    if (!isWithin(this.outDir, abs) || abs === this.outDir) fail('escapes the output directory');
    let current = this.outDir;
    const segments = rel.split('/');
    for (const [i, segment] of segments.entries()) {
      current = join(current, segment);
      const stat = lstatOrNull(current);
      if (stat === null) fail('does not exist');
      if (stat!.isSymbolicLink()) fail('passes through a symbolic link');
      if (i < segments.length - 1 ? !stat!.isDirectory() : !stat!.isFile()) fail('is not a regular file');
    }
    if (!isWithin(this.outDir, realpathSync(abs))) fail('resolves outside the output directory');
  }
}

export interface PublishInput {
  outDir: string;
  mode: Pick<ModeDecision, 'canonical' | 'resultFileName'>;
  result: ScanResult;
  provenance: Provenance;
  manifest: Readonly<Manifest>;
  manifestSha256: string;
  evidence: EvidenceWriter;
}

/**
 * Validates and publishes. Throws ConfigurationError (CLI exit 1) and leaves no result or provenance file when the
 * contract validator rejects the record, an evidence reference is not an owned file, or a write fails.
 */
export function publishScanResult(input: PublishInput): { resultFile: string } {
  const name = resultFileName(input.mode.canonical);
  if (input.mode.resultFileName !== name) {
    throw new ConfigurationError('OUTPUT_MODE_MISMATCH', 'The result file name does not match the execution mode.');
  }
  const validation = validateScanResult(input.result, input.manifest, input.manifestSha256, { canonical: input.mode.canonical });
  if (!validation.valid) {
    throw new ConfigurationError('RESULT_INVALID', 'The assembled scan result failed contract validation; nothing was published.',
      validation.errors.slice(0, 50).map(e => `${e.layer} ${e.code ?? e.keyword ?? ''} at ${e.path || '/'}: ${e.message}`));
  }
  if (input.evidence.outDir !== input.outDir) {
    throw new ConfigurationError('EVIDENCE_REF_INVALID', 'Evidence was written to a different output directory.');
  }
  for (const finding of input.result.findings) for (const ref of finding.evidenceRefs) input.evidence.assertOwnedFile(ref);
  for (const entry of input.provenance.withheldDiagnoses) for (const ref of entry.evidenceRefs) input.evidence.assertOwnedFile(ref);
  if (!input.mode.canonical && lstatOrNull(join(input.outDir, CANONICAL_RESULT_FILE)) !== null) {
    throw new ConfigurationError('CANONICAL_RESULT_PRESENT', `A ${CANONICAL_RESULT_FILE} appeared during a diagnostic run; nothing was published.`);
  }
  try {
    atomicWriteFile(input.outDir, PROVENANCE_FILE, `${JSON.stringify(input.provenance, null, 2)}\n`);
    atomicWriteFile(input.outDir, name, `${JSON.stringify(input.result, null, 2)}\n`);
  } catch (error) {
    for (const file of [PROVENANCE_FILE, name]) rmSync(join(input.outDir, file), { force: true });
    if (error instanceof ConfigurationError) throw error;
    throw new ConfigurationError('OUTPUT_WRITE_FAILED', 'The scan result could not be written.');
  }
  return { resultFile: name };
}

export interface OutputSession {
  readonly outDir: string;
  readonly evidence: EvidenceWriter;
  /** Validates and publishes; afterwards cleanup no longer removes the outputs. */
  publish(input: Omit<PublishInput, 'outDir' | 'evidence'>): { resultFile: string };
}

/**
 * Prepares the output directory, removes previous scanner outputs, and registers a cleanup action that removes
 * this run's outputs unless a result was published (failure, validation rejection, or SIGINT/SIGTERM).
 */
export function openOutputSession(outDir: string, repoRoot: string, stack: CleanupStack): OutputSession {
  const dir = prepareOutputDir(outDir, repoRoot);
  removeOwnedOutputs(dir);
  const evidence = new EvidenceWriter(dir);
  let published = false;
  stack.add(() => {
    if (!published) removeOwnedOutputs(dir);
  });
  return {
    outDir: dir,
    evidence,
    publish(input) {
      const written = publishScanResult({ ...input, outDir: dir, evidence });
      published = true;
      return written;
    },
  };
}
