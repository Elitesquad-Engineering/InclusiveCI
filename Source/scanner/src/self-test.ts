// `inclusiveci-scanner self-test`: builds the harness once at one commit through the canonical build path, then runs
// every manifest selfTests entry against that build and writes a suite report.
//
// Usage: node src/self-test.ts [--out <dir>] [--diagnostic] [--commit <sha>] [--expect-manifest-sha256 <hex>]
//
// Output layout (task 5.1 ownership rules, no new infrastructure):
// - <out> (default Source/scanner/out) passes the location and ownership checks (prepareOutputDir) and is not locked.
// - Each invocation creates a NEW suite directory <out>/self-tests/<suiteId>/ (UTC timestamp plus a random suffix),
//   non-recursively and exclusively. A previous suite is never reused or deleted.
// - The suite directory gets the ownership marker and the exclusive lock. Each self-test runs sequentially in its own
//   child output session <suite>/<selfTestId>/ (marker, lock, evidence digests, atomic publication through
//   openOutputSession). Locks are acquired suite first, then child; every child is released before the suite.
// - <suite>/report.json is written atomically only after every self-test was evaluated.
//
// Expectations are read from the trusted manifest only. States in a self-test's scope navigate to the self-test url;
// out-of-scope states are NOT_RUN with NOT_IN_SELF_TEST_SCOPE, so a self-test result is normally INCOMPLETE.
//
// Run context: test/fixtures/self-test-context.json. Its runId, repository, and pullRequestNumber are documented
// placeholders (self-tests are not pull-request scans); its baseSha and headSha placeholders are replaced at runtime
// with the real commit being built, so commitSha is that commit.
//
// Child errors (task 6.2, fail closed). An error while running one child self-test is fatal unless it is explicitly
// listed in RECOVERABLE_CHILD_ERROR_CODES, which is exactly RESULT_INVALID: the contract validator rejected the
// assembled record inside publishScanResult before anything was written. Even then it is recoverable (outcome
// SCANNER_ERROR, the suite continues) only if (1) the child's own cleanup stack completes without error, (2) the child
// directory then holds only the ownership marker, and (3) the shared browser is connected and the shared server
// serves index.html. Browser and server health alone never make an error recoverable.
// Everything else is fatal (exit 1, no report; child cleanup, then suite cleanup): every other ConfigurationError
// (OUTPUT_*, EVIDENCE_REF_INVALID, EVIDENCE_PATH_INVALID, CANONICAL_RESULT_PRESENT, OUTPUT_MODE_MISMATCH,
// TRUSTED_TREE_CHANGED, DIST_MODIFIED, AXE_VERSION_MISMATCH, ...), any non-ConfigurationError (reported as
// CHILD_UNEXPECTED_ERROR), a failed child cleanup (CHILD_CLEANUP_FAILED), leftover child files (CHILD_OUTPUT_NOT_CLEAN),
// a disconnected browser or unavailable server (also after a child that published), SIGINT/SIGTERM, and a failure to
// publish report.json. Internal errors are never converted into findings or expectation failures.
//
// Exit codes (every nonzero exit is unsuccessful): 0 every self-test PASSED; 1 fatal scanner or infrastructure error,
// no report; 2 report written and every non-passing self-test is an evaluated manifest expectation failure
// (EXPECTATION_FAILED); 3 report written and at least one self-test is a recoverable SCANNER_ERROR.
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { lstatSync, mkdirSync, readdirSync, readFileSync, realpathSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import type { ErrorRecord, ScanResult, TargetStatus } from './assemble.ts';
import { buildCandidate } from './build.ts';
import type { BuildOptions, CandidateBuild } from './build.ts';
import { CleanupStack, withInterruptCleanup } from './cleanup.ts';
import { DEFAULT_OUT_DIR, executeAndPublish, formatError, launchScanBrowser, scannerBuildProvenance } from './cli.ts';
import type { ExecuteAndPublishInput, PublishedScan } from './cli.ts';
import { SCANNER_NAME } from './config.ts';
import { parseRunContext } from './context.ts';
import type { RunContext } from './context.ts';
import { validateScanResult } from './contract.ts';
import { DEFAULT_REGISTRIES } from './default-registries.ts';
import { ConfigurationError } from './errors.ts';
import type { StatePlan } from './execute.ts';
import type { Finding } from './finding.ts';
import { loadTrustedManifest } from './manifest.ts';
import type { LoadedManifest, Manifest, ManifestComponent, ManifestState, SelfTest } from './manifest.ts';
import { resolveMode } from './mode.ts';
import type { ExecutionMode } from './mode.ts';
import {
  acquireOutputLock, atomicWriteFile, checkOutputDir, MARKER_FILE, openOutputSession, prepareOutputDir, PROVENANCE_FILE,
} from './output.ts';
import type { EvidenceWriter } from './output.ts';
import {
  findRepositoryRoot, GIT_HARDENING, gitEnv, inspectTrustedTree, measureStaticToolchain, scannerPackageVersion,
} from './provenance.ts';
import type { Provenance, TrustedTreeState } from './provenance.ts';
import { assertRegistriesComplete, stateKey } from './registry.ts';
import type { Registries } from './registry.ts';
import { startStaticServer } from './server.ts';

export const SELF_TEST_CONTEXT_PATH: string = fileURLToPath(new URL('../test/fixtures/self-test-context.json', import.meta.url));
export const SELF_TESTS_DIR = 'self-tests';
export const REPORT_FILE = 'report.json';
export const NOT_IN_SELF_TEST_SCOPE = 'NOT_IN_SELF_TEST_SCOPE';
export const EXIT_ALL_PASSED = 0;
export const EXIT_FAILURE = 1;
export const EXIT_SELF_TEST_FAILED = 2;
export const EXIT_SCANNER_ERROR = 3;

const USAGE = 'Usage: node src/self-test.ts [--out <dir>] [--diagnostic] [--commit <sha>] [--expect-manifest-sha256 <hex>]\n'
  + 'Exit codes: 0 all self-tests PASSED; 1 fatal scanner or infrastructure error (no report); '
  + '2 manifest expectation failures only (report written); 3 recoverable scanner error (truthful failure report written). '
  + 'Every nonzero exit is unsuccessful.';
const SHA40 = /^[0-9a-f]{40}$/;
const SUITE_ID = /^[0-9]{8}-[0-9]{6}-[0-9]{3}-[0-9a-f]{8}$/;

export interface SelfTestArgs {
  out: string;
  diagnostic: boolean;
  commit?: string;
  expectManifestSha256?: string;
}

export function parseSelfTestArgs(argv: readonly string[]): SelfTestArgs {
  let parsed;
  try {
    parsed = parseArgs({
      args: [...argv], allowPositionals: false, strict: true,
      options: {
        out: { type: 'string' },
        diagnostic: { type: 'boolean', default: false },
        commit: { type: 'string' },
        'expect-manifest-sha256': { type: 'string' },
      },
    });
  } catch (error) {
    throw new ConfigurationError('USAGE', `${error instanceof Error ? error.message : 'Invalid arguments.'}\n${USAGE}`);
  }
  const { values } = parsed;
  return {
    out: values.out ?? DEFAULT_OUT_DIR,
    diagnostic: values.diagnostic === true,
    ...(values.commit !== undefined ? { commit: values.commit } : {}),
    ...(values['expect-manifest-sha256'] !== undefined ? { expectManifestSha256: values['expect-manifest-sha256'] } : {}),
  };
}

/** UTC timestamp plus a random suffix: YYYYMMDD-HHMMSS-mmm-<8 hex>. Lowercase letters, digits, and hyphens only. */
export function newSuiteId(now: Date = new Date(), suffix: string = randomBytes(4).toString('hex')): string {
  const iso = now.toISOString();
  const id = `${iso.slice(0, 10).replaceAll('-', '')}-${iso.slice(11, 19).replaceAll(':', '')}-${iso.slice(20, 23)}-${suffix}`;
  if (!SUITE_ID.test(id)) throw new ConfigurationError('SUITE_ID_INVALID', 'The generated suite id is malformed.');
  return id;
}

/** The self-test run context: placeholder identity, baseSha and headSha set to the commit being built. */
export function loadSelfTestContext(commitSha: string, path: string = SELF_TEST_CONTEXT_PATH): RunContext {
  let template: unknown;
  try {
    template = JSON.parse(readFileSync(path, 'utf8'));
  } catch {
    throw new ConfigurationError('CONTEXT_UNREADABLE', 'The self-test run context could not be read.');
  }
  if (template === null || typeof template !== 'object' || Array.isArray(template)) {
    throw new ConfigurationError('CONTEXT_INVALID', 'The self-test run context must be a JSON object.');
  }
  const record = template as Record<string, unknown>;
  const comparison = record.comparison !== null && typeof record.comparison === 'object' ? record.comparison : {};
  return parseRunContext({ ...record, comparison: { ...comparison, baseSha: commitSha, headSha: commitSha } });
}

function resolveCommit(repoRoot: string, requested: string | undefined): string {
  if (requested !== undefined) {
    if (!SHA40.test(requested)) {
      throw new ConfigurationError('INVALID_COMMIT_SHA', '--commit must be a full 40-character lowercase hexadecimal SHA.');
    }
    return requested;
  }
  let head: string;
  try {
    head = execFileSync('git', [...GIT_HARDENING, 'rev-parse', '--verify', 'HEAD^{commit}'],
      { cwd: repoRoot, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], env: gitEnv() }).trim();
  } catch {
    throw new ConfigurationError('GIT_FAILED', 'git rev-parse HEAD failed.');
  }
  if (!SHA40.test(head)) throw new ConfigurationError('GIT_FAILED', 'HEAD is not a full commit SHA.');
  return head;
}

/** States in scope run at the self-test url; all others are NOT_RUN with NOT_IN_SELF_TEST_SCOPE. */
export function selfTestPlan(selfTest: Readonly<SelfTest>): (component: ManifestComponent, state: ManifestState) => StatePlan {
  const scope = new Set(selfTest.scope.map(s => stateKey(s.componentId, s.stateId)));
  return (component, state) => scope.has(stateKey(component.componentId, state.stateId))
    ? { run: true, route: selfTest.url }
    : { run: false, reason: { code: NOT_IN_SELF_TEST_SCOPE, message: `Not in the scope of self-test ${selfTest.selfTestId}.` } };
}

/** Identity fields of a finding (no message, selector, or evidence). */
export interface FindingIdentity {
  findingType: Finding['findingType'];
  componentId: string;
  stateId: string;
  ruleId?: string;
  scenarioId?: string;
  targetMapping: Finding['targetMapping'];
  stableTargetId?: string;
  occurrence: number;
  impact: Finding['impact'];
}

export function findingIdentity(f: Finding): FindingIdentity {
  return {
    findingType: f.findingType, componentId: f.componentId, stateId: f.stateId,
    ...(f.findingType === 'AXE_RULE' ? { ruleId: f.ruleId } : { scenarioId: f.scenarioId }),
    targetMapping: f.targetMapping,
    ...(f.targetMapping === 'DECLARED' ? { stableTargetId: f.stableTargetId } : {}),
    occurrence: f.occurrence, impact: f.impact,
  };
}

function matchesExpected(f: Finding, e: SelfTest['expectedFindings'][number]): boolean {
  if (f.findingType !== e.findingType || f.componentId !== e.componentId || f.stateId !== e.stateId) return false;
  if (f.targetMapping !== 'DECLARED' || f.stableTargetId !== e.stableTargetId) return false;
  return f.findingType === 'AXE_RULE' ? f.ruleId === e.ruleId : f.scenarioId === e.scenarioId;
}

function describeExpected(e: SelfTest['expectedFindings'][number]): string {
  return `${e.findingType} ${e.componentId}/${e.stateId} ${e.ruleId ?? e.scenarioId ?? ''} on ${e.stableTargetId}`;
}

export interface SelfTestEvaluation {
  passed: boolean;
  reasons: string[];
  additionalFindings: FindingIdentity[];
}

/** Pure evaluation of one published self-test result against the manifest expectations of that self-test. */
export function evaluateSelfTest(selfTest: Readonly<SelfTest>, result: Readonly<ScanResult>): SelfTestEvaluation {
  const reasons: string[] = [];
  const scope = new Set(selfTest.scope.map(s => stateKey(s.componentId, s.stateId)));
  const expectedStatus = new Map<string, string>(selfTest.expectedTargetStatuses.map(t => [stateKey(t.componentId, t.stateId), t.status]));
  const seen = new Set<string>();
  for (const target of result.targets) {
    const key = stateKey(target.componentId, target.stateId);
    seen.add(key);
    const code = target.error?.code;
    if (scope.has(key)) {
      const expected = expectedStatus.get(key) ?? 'COMPLETED';
      if (target.status !== expected) reasons.push(`target ${key} is ${target.status}${code ? ` (${code})` : ''}, expected ${expected}`);
    } else if (target.status !== 'NOT_RUN' || code !== NOT_IN_SELF_TEST_SCOPE) {
      reasons.push(`out-of-scope target ${key} is ${target.status}${code ? ` (${code})` : ''}, expected NOT_RUN (${NOT_IN_SELF_TEST_SCOPE})`);
    }
  }
  for (const key of scope) if (!seen.has(key)) reasons.push(`scoped state ${key} has no target record`);
  if (result.runStatus === 'ERROR') reasons.push('runStatus is ERROR');
  for (const expected of selfTest.expectedFindings) {
    if (!result.findings.some(f => matchesExpected(f, expected))) reasons.push(`expected finding missing: ${describeExpected(expected)}`);
  }
  const additional = result.findings.filter(f => !selfTest.expectedFindings.some(e => matchesExpected(f, e)));
  for (const f of additional) {
    if (!scope.has(stateKey(f.componentId, f.stateId))) reasons.push(`finding outside the self-test scope: ${f.componentId}/${f.stateId}`);
  }
  if (selfTest.expectNoOtherFindings && additional.length > 0) {
    reasons.push(`expectNoOtherFindings is true but ${additional.length} other finding(s) were reported`);
  }
  return { passed: reasons.length === 0, reasons, additionalFindings: additional.map(findingIdentity) };
}

export interface EvidenceVerification {
  verified: boolean;
  /** The published result file, read back from disk, passes validateScanResult for the run's mode. */
  resultValid: boolean;
  validationErrors: string[];
  /** Every evidence file (provenance evidenceFiles), with the sha256 persisted in provenance.json and re-checked on disk. */
  files: Array<{ path: string; sha256: string }>;
  problems: string[];
}

/**
 * Reads the published result and provenance.json back from the self-test directory and verifies them: contract
 * validation in the run's mode; every evidenceRef (findings and withheld diagnoses) is listed in evidenceFiles; the
 * listed files equal the files this run wrote; every file is a regular file inside the directory, with no symlink
 * or traversal on its path, whose bytes have the sha256 recorded at write (EvidenceWriter.assertOwnedFile) and the
 * sha256 persisted in the published provenance.json evidenceDigests.
 */
export function verifyPublishedEvidence(input: {
  outDir: string; resultFile: string; evidence: EvidenceWriter; manifest: Readonly<Manifest>; manifestSha256: string; canonical: boolean;
}): EvidenceVerification {
  const problems: string[] = [];
  const result = JSON.parse(readFileSync(join(input.outDir, input.resultFile), 'utf8')) as ScanResult;
  const provenance = JSON.parse(readFileSync(join(input.outDir, PROVENANCE_FILE), 'utf8')) as Provenance;
  const validation = validateScanResult(result, input.manifest, input.manifestSha256, { canonical: input.canonical });
  const validationErrors = validation.errors.slice(0, 50).map(e => `${e.layer} ${e.code ?? e.keyword ?? ''} at ${e.path || '/'}: ${e.message}`);
  const listed = [...provenance.evidenceFiles].sort();
  const written = input.evidence.files();
  if (listed.length !== written.length || listed.some((f, i) => f !== written[i])) {
    problems.push('provenance.json evidenceFiles does not match the evidence written by this run');
  }
  const referenced = [
    ...result.findings.flatMap(f => f.evidenceRefs),
    ...provenance.withheldDiagnoses.flatMap(w => w.evidenceRefs),
  ];
  for (const ref of referenced) if (!listed.includes(ref)) problems.push(`evidenceRef ${JSON.stringify(ref)} is not listed in evidenceFiles`);
  const persisted = new Map<string, string>();
  const digestPaths = Array.isArray(provenance.evidenceDigests) ? provenance.evidenceDigests.map(d => d.path) : [];
  if (!Array.isArray(provenance.evidenceDigests) || digestPaths.length !== listed.length || digestPaths.some((p, i) => p !== listed[i])) {
    problems.push('provenance.json evidenceDigests does not list exactly the evidenceFiles, sorted by path');
  }
  for (const d of Array.isArray(provenance.evidenceDigests) ? provenance.evidenceDigests : []) persisted.set(d.path, d.sha256);
  const files: Array<{ path: string; sha256: string }> = [];
  for (const path of [...new Set([...listed, ...referenced])].sort()) {
    try {
      input.evidence.assertOwnedFile(path);
      // Compare the on-disk bytes with the digest persisted in the published provenance.json.
      const onDisk = createHash('sha256').update(readFileSync(join(input.outDir, ...path.split('/')))).digest('hex');
      const recorded = persisted.get(path);
      if (recorded === undefined) problems.push(`evidence ${path} has no persisted digest`);
      else if (recorded !== onDisk) problems.push(`evidence ${path} does not match its persisted digest`);
      else files.push({ path, sha256: recorded });
    } catch (error) {
      problems.push(error instanceof Error ? error.message : `evidence ${path} could not be verified`);
    }
  }
  return { verified: validation.valid && problems.length === 0, resultValid: validation.valid, validationErrors, files, problems };
}

/**
 * Evidence integrity is fatal for the suite: a published child result whose evidence or contract validity cannot be
 * verified is never reported as an expectation failure. Any failure (including an unreadable file) becomes
 * EVIDENCE_REF_INVALID.
 */
function verifyPublishedEvidenceOrThrow(selfTestId: string, input: Parameters<typeof verifyPublishedEvidence>[0]): EvidenceVerification {
  let verification: EvidenceVerification;
  try {
    verification = verifyPublishedEvidence(input);
  } catch (error) {
    if (error instanceof ConfigurationError) throw error;
    throw new ConfigurationError('EVIDENCE_REF_INVALID', `The published output of self-test ${selfTestId} could not be read back for verification.`);
  }
  if (!verification.verified) {
    throw new ConfigurationError('EVIDENCE_REF_INVALID', `The published output of self-test ${selfTestId} failed verification.`,
      [...verification.problems, ...verification.validationErrors].slice(0, 20).map(p => p.slice(0, 300)));
  }
  return verification;
}

/**
 * PASSED: published, verified, and every manifest expectation met. EXPECTATION_FAILED: published and verified, but
 * at least one manifest expectation was not met. SCANNER_ERROR: a recoverable scanner error prevented a result for
 * this child (never converted into findings or an expectation failure).
 */
export type SelfTestOutcome = 'PASSED' | 'EXPECTATION_FAILED' | 'SCANNER_ERROR';

/**
 * Child error codes that may be isolated to one self-test (subject to the cleanup, directory, and shared-resource
 * conditions in runSelfTest). Fail closed: every other error stops the suite (exit 1, no report). Add a code only
 * together with a test that proves no output of the failed child can remain.
 */
export const RECOVERABLE_CHILD_ERROR_CODES: readonly string[] = Object.freeze(['RESULT_INVALID']);
const MAX_REASON_LENGTH = 1000;

/** A child self-test that published a verified result and was evaluated against the manifest. */
export interface EvaluatedSelfTestEntry {
  selfTestId: string;
  url: string;
  outcome: 'PASSED' | 'EXPECTATION_FAILED';
  passed: boolean;
  reasons: string[];
  /** Relative to the suite directory. */
  outputDir: string;
  resultFile: string;
  runStatus: ScanResult['runStatus'];
  targets: Array<{
    componentId: string; stateId: string; inScope: boolean; status: TargetStatus; errorCode?: string;
    checks: Array<{ checkType: string; scenarioId?: string; status: string; errorCode?: string }>;
  }>;
  findings: FindingIdentity[];
  additionalFindings: FindingIdentity[];
  withheldDiagnoses: number;
  evidence: EvidenceVerification;
}

/** A child self-test stopped by a recoverable scanner error: no result file, no findings, no evaluation. */
export interface ScannerErrorSelfTestEntry {
  selfTestId: string;
  url: string;
  outcome: 'SCANNER_ERROR';
  passed: false;
  /** Stable code from RECOVERABLE_CHILD_ERROR_CODES. */
  errorCode: string;
  /** Short and bounded; no absolute paths or page dumps. */
  reason: string;
  /** Relative to the suite directory; holds only the ownership marker (unpublished outputs are removed). */
  outputDir: string;
}

export type SelfTestReportEntry = EvaluatedSelfTestEntry | ScannerErrorSelfTestEntry;

/** Recoverable or fatal decision for an error thrown while running one child self-test. */
export type ChildErrorDecision = { recoverable: true; errorCode: string; reason: string } | { recoverable: false };

function errorName(error: unknown): string {
  return error instanceof Error && /^[A-Za-z]{1,60}$/.test(error.name) ? error.name : 'Error';
}

/**
 * Classifies an error thrown while running one child self-test. Fail closed: only a ConfigurationError whose code is
 * listed in RECOVERABLE_CHILD_ERROR_CODES (exactly RESULT_INVALID) is a recoverable candidate; every other error,
 * including an unknown code and any non-ConfigurationError, is fatal. A recoverable decision is necessary but not
 * sufficient: runSelfTest also requires a successful child cleanup, a child directory holding only the ownership
 * marker, and a healthy shared browser and server.
 */
export function classifyChildError(error: unknown): ChildErrorDecision {
  if (!(error instanceof ConfigurationError) || !RECOVERABLE_CHILD_ERROR_CODES.includes(error.code)) return { recoverable: false };
  const firstLine = error.message.split('\n')[0] ?? '';
  const details = error.details.slice(0, 5).map(d => d.slice(0, 200));
  const reason = [firstLine, ...details].join(' | ').slice(0, MAX_REASON_LENGTH);
  return { recoverable: true, errorCode: error.code, reason };
}

/**
 * The error a fatal child failure is rethrown as: a ConfigurationError keeps its code; anything else becomes
 * CHILD_UNEXPECTED_ERROR (stderr diagnostic only; no report is written).
 */
export function fatalChildError(error: unknown, selfTestId: string): ConfigurationError {
  if (error instanceof ConfigurationError) return error;
  const message = error instanceof Error ? (error.message.split('\n')[0] ?? '').slice(0, 300) : '';
  return new ConfigurationError('CHILD_UNEXPECTED_ERROR',
    `Unexpected ${errorName(error)} while running self-test ${selfTestId}; the suite stopped and no report was written.${message !== '' ? ` (${message})` : ''}`);
}

/** True only when dir holds exactly the ownership marker, as a regular file (not a symbolic link or directory). */
export function childDirHoldsOnlyMarker(dir: string): boolean {
  try {
    const names = readdirSync(dir);
    return names.length === 1 && names[0] === MARKER_FILE && lstatSync(join(dir, MARKER_FILE)).isFile();
  } catch {
    return false;
  }
}

/** 0 every child PASSED; 2 every non-passing child is EXPECTATION_FAILED; 3 at least one SCANNER_ERROR. */
export function suiteExitCode(outcomes: readonly SelfTestOutcome[]): number {
  if (outcomes.includes('SCANNER_ERROR')) return EXIT_SCANNER_ERROR;
  if (outcomes.includes('EXPECTATION_FAILED')) return EXIT_SELF_TEST_FAILED;
  return EXIT_ALL_PASSED;
}

/**
 * Throws a fatal ConfigurationError unless the shared browser is connected and the shared static server answers
 * GET index.html with 200 within a bounded time.
 */
export async function assertSharedResourcesHealthy(isBrowserConnected: () => boolean, serverUrl: string): Promise<void> {
  if (!isBrowserConnected()) {
    throw new ConfigurationError('SHARED_BROWSER_DISCONNECTED', 'The shared browser is no longer connected; the suite stopped.');
  }
  let status: number;
  try {
    const response = await fetch(new URL('index.html', serverUrl), { signal: AbortSignal.timeout(5000) });
    await response.arrayBuffer();
    status = response.status;
  } catch {
    status = 0;
  }
  if (status !== 200) {
    throw new ConfigurationError('SHARED_SERVER_UNAVAILABLE', 'The shared static server no longer serves index.html; the suite stopped.');
  }
}

export interface SelfTestReport {
  reportVersion: '1.0.0';
  suiteId: string;
  passed: boolean;
  mode: ExecutionMode;
  relaxedCanonicalPreconditions: string[];
  /** failed = expectationFailed + scannerErrors. */
  totals: { selfTests: number; passed: number; failed: number; expectationFailed: number; scannerErrors: number };
  scanner: { name: string; version: string; revision: string; trustedTreeClean: boolean };
  manifest: { manifestId: string; manifestVersion: string; sha256: string };
  candidate: { commitSha: string; applicationPath: string; treeId: string; distTreeHash: string };
  toolchain: { node: string; playwright: string; axeCore: string[]; npm: string; browser: { name: string; version: string } };
  startedAt: string;
  completedAt: string;
  selfTests: SelfTestReportEntry[];
}

function errorCode(error: ErrorRecord | undefined): { errorCode?: string } {
  return error !== undefined ? { errorCode: error.code } : {};
}

function reportEntry(selfTest: Readonly<SelfTest>, resultFile: string, result: ScanResult, provenance: Provenance,
  evaluation: SelfTestEvaluation, evidence: EvidenceVerification): EvaluatedSelfTestEntry {
  const scope = new Set(selfTest.scope.map(s => stateKey(s.componentId, s.stateId)));
  const reasons = [...evaluation.reasons];
  return {
    selfTestId: selfTest.selfTestId,
    url: selfTest.url,
    outcome: reasons.length === 0 ? 'PASSED' : 'EXPECTATION_FAILED',
    passed: reasons.length === 0,
    reasons,
    outputDir: selfTest.selfTestId,
    resultFile,
    runStatus: result.runStatus,
    targets: result.targets.map(t => ({
      componentId: t.componentId, stateId: t.stateId, inScope: scope.has(stateKey(t.componentId, t.stateId)), status: t.status,
      ...errorCode(t.error),
      checks: t.checks.map(c => ({ checkType: c.checkType, ...(c.scenarioId !== undefined ? { scenarioId: c.scenarioId } : {}), status: c.status, ...errorCode(c.error) })),
    })),
    findings: result.findings.map(findingIdentity),
    additionalFindings: evaluation.additionalFindings,
    withheldDiagnoses: provenance.withheldDiagnoses.length,
    evidence,
  };
}

/** Creates dir if missing (non-recursively) and requires a plain directory (not a symbolic link). */
function ensurePlainDirectory(dir: string): void {
  try {
    mkdirSync(dir);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== 'EEXIST') {
      throw new ConfigurationError('OUTPUT_DIR_REFUSED', `The output directory is refused: ${SELF_TESTS_DIR}/ could not be created.`);
    }
  }
  const stat = lstatSync(dir);
  if (stat.isSymbolicLink() || !stat.isDirectory()) {
    throw new ConfigurationError('OUTPUT_DIR_REFUSED', `The output directory is refused: ${SELF_TESTS_DIR}/ is not a plain directory.`);
  }
}

/** Creates <suitesRoot>/<suiteId> exclusively; an existing directory is never reused. */
function createSuiteDirectory(suitesRoot: string, suiteId: string): string {
  const dir = join(suitesRoot, suiteId);
  try {
    mkdirSync(dir);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'EEXIST') {
      throw new ConfigurationError('OUTPUT_DIR_NOT_OWNED', `Suite directory ${SELF_TESTS_DIR}/${suiteId} already exists; it is never reused.`);
    }
    throw new ConfigurationError('OUTPUT_DIR_REFUSED', `Suite directory ${SELF_TESTS_DIR}/${suiteId} could not be created.`);
  }
  return dir;
}

/** Injectable dependencies (tests only). */
export interface SelfTestDeps {
  inspectTree: (repoRoot: string) => TrustedTreeState;
  /** Default: the trusted manifest. Tests pass a tampered copy to force a failing self-test. */
  loadManifest?: () => LoadedManifest;
  /** Default: buildCandidate. */
  build?: (options: BuildOptions) => Promise<CandidateBuild>;
  registries?: Registries;
  /** Default: newSuiteId(). */
  suiteId?: () => string;
  /**
   * Default: executeAndPublish. Tests wrap the real function to inject a failure into one child; childCleanup is that
   * child's cleanup stack (tests register a failing action to prove a failed child cleanup is fatal).
   */
  executeChild?: (input: ExecuteAndPublishInput, selfTest: Readonly<SelfTest>, childCleanup: CleanupStack) => Promise<PublishedScan>;
}
const DEFAULT_DEPS: SelfTestDeps = { inspectTree: inspectTrustedTree };

export interface SelfTestSummary {
  exitCode: number;
  suiteDir: string;
  reportFile: string;
  report: SelfTestReport;
}

export async function runSelfTest(args: SelfTestArgs, log: (line: string) => void = () => undefined,
  deps: SelfTestDeps = DEFAULT_DEPS): Promise<SelfTestSummary> {
  const stack = new CleanupStack();
  const registries = deps.registries ?? DEFAULT_REGISTRIES;
  return withInterruptCleanup(stack, async () => {
    const repoRoot = findRepositoryRoot();
    // Nothing is created until the manifest, the context, the output path, the registries, and the mode are valid.
    const loaded = deps.loadManifest?.()
      ?? loadTrustedManifest(args.expectManifestSha256 !== undefined ? { expectedSha256: args.expectManifestSha256 } : {});
    const { manifest, sha256: manifestSha256 } = loaded;
    const commitSha = resolveCommit(repoRoot, args.commit);
    const context = loadSelfTestContext(commitSha);
    checkOutputDir(args.out, repoRoot);
    assertRegistriesComplete(manifest, registries);
    const tree = deps.inspectTree(repoRoot);
    const toolchain = measureStaticToolchain();
    const mode = resolveMode({
      diagnostic: args.diagnostic, trustedTreeClean: tree.clean, trustedTreeProblems: tree.problems,
      executableOverride: toolchain.executableOverride, appInput: { kind: 'scanner-build' },
    });
    const scannerVersion = scannerPackageVersion();

    const outDir = prepareOutputDir(args.out, repoRoot);
    const suitesRoot = join(outDir, SELF_TESTS_DIR);
    ensurePlainDirectory(suitesRoot);
    const suiteId = (deps.suiteId ?? newSuiteId)();
    const suiteDir = realpathSync(prepareOutputDir(createSuiteDirectory(suitesRoot, suiteId), repoRoot));
    const suiteLock = acquireOutputLock(suiteDir);
    stack.add(() => suiteLock.release());
    // The active child session is cleaned up (outputs, then its lock) before the suite lock is released, also on
    // SIGINT/SIGTERM: this action runs after every later-registered action and before the suite lock release.
    let activeChild: CleanupStack | undefined;
    stack.add(() => activeChild?.run());
    log(`mode=${mode.mode} commit=${commitSha} suite=${suiteDir}`);

    const startedAt = new Date().toISOString();
    const candidate = await (deps.build ?? buildCandidate)({ repoRoot, commitSha, applicationPath: manifest.application.path });
    stack.add(() => candidate.cleanup());
    const server = await startStaticServer(candidate.distDir);
    stack.add(() => server.close());
    log(`built commit=${candidate.commitSha} treeId=${candidate.treeId} distTreeHash=${candidate.distTreeHash}`);
    const launched = await launchScanBrowser(manifest, toolchain);
    stack.add(() => launched.close());
    // Registered last, so it runs first on SIGINT/SIGTERM: once set, no child error is treated as recoverable and no
    // report is written.
    let interrupted = false;
    stack.add(() => {
      interrupted = true;
    });
    log(`browser=${launched.version}`);

    const executeChild = deps.executeChild ?? ((input: ExecuteAndPublishInput) => executeAndPublish(input));
    const entries: SelfTestReportEntry[] = [];
    const axeVersions = new Set<string>();
    for (const selfTest of manifest.selfTests) {
      const childStack = new CleanupStack();
      activeChild = childStack;
      const childDir = join(suiteDir, selfTest.selfTestId);
      let entry: SelfTestReportEntry;
      let failure: { error: unknown } | undefined;
      let evaluated: EvaluatedSelfTestEntry | undefined;
      try {
        // Output ownership/lock errors here are ConfigurationErrors and therefore fatal.
        const output = openOutputSession(childDir, repoRoot, childStack);
        const published = await executeChild({
          manifest, manifestSha256, context, mode, tree, toolchain, registries, scannerVersion,
          baseUrl: server.url, launched, output, repoRoot, inspectTree: deps.inspectTree,
          build: () => scannerBuildProvenance(candidate), plan: selfTestPlan(selfTest),
        }, selfTest, childStack);
        const evaluation = evaluateSelfTest(selfTest, published.result);
        const evidence = verifyPublishedEvidenceOrThrow(selfTest.selfTestId, {
          outDir: output.outDir, resultFile: published.resultFile, evidence: output.evidence, manifest, manifestSha256,
          canonical: mode.canonical,
        });
        axeVersions.add(published.result.toolchain.axeCore);
        evaluated = reportEntry(selfTest, published.resultFile, published.result, published.provenance, evaluation, evidence);
      } catch (error) {
        failure = { error };
      }
      // Child cleanup first (unpublished outputs removed, then the child lock released), before any decision, so a
      // fatal error still releases child then suite. On a fatal throw below, the suite stack's activeChild action
      // re-runs this stack, which is a no-op once every action has run.
      let cleanupFailed = false;
      try {
        await childStack.run();
      } catch {
        cleanupFailed = true;
      }
      activeChild = undefined;
      if (interrupted) {
        throw failure?.error ?? new ConfigurationError('INTERRUPTED', 'The self-test suite was interrupted; no report was written.');
      }
      if (failure !== undefined) {
        // Fail closed: anything not explicitly recoverable stops the suite.
        const decision = classifyChildError(failure.error);
        if (!decision.recoverable) throw fatalChildError(failure.error, selfTest.selfTestId);
        if (cleanupFailed) {
          throw new ConfigurationError('CHILD_CLEANUP_FAILED',
            `The cleanup of self-test ${selfTest.selfTestId} failed after ${decision.errorCode}; the suite stopped and no report was written.`);
        }
        if (!childDirHoldsOnlyMarker(childDir)) {
          throw new ConfigurationError('CHILD_OUTPUT_NOT_CLEAN',
            `Self-test ${selfTest.selfTestId} left files besides the ownership marker after ${decision.errorCode}; the suite stopped and no report was written.`);
        }
        // Required in addition to the conditions above; health alone never makes an error recoverable.
        await assertSharedResourcesHealthy(() => launched.browser.isConnected(), server.url);
        entry = {
          selfTestId: selfTest.selfTestId, url: selfTest.url, outcome: 'SCANNER_ERROR', passed: false,
          errorCode: decision.errorCode, reason: decision.reason, outputDir: selfTest.selfTestId,
        };
      } else {
        if (cleanupFailed) {
          throw new ConfigurationError('CHILD_CLEANUP_FAILED',
            `The cleanup of self-test ${selfTest.selfTestId} failed; the suite stopped and no report was written.`);
        }
        // A disconnected browser or a dead server is fatal, also after a child that published: results produced
        // with lost shared resources must not be evaluated as expectation failures.
        await assertSharedResourcesHealthy(() => launched.browser.isConnected(), server.url);
        entry = evaluated!;
      }
      entries.push(entry);
      log(`self-test ${selfTest.selfTestId}: ${entry.outcome === 'PASSED' ? 'passed'
        : entry.outcome === 'SCANNER_ERROR' ? `SCANNER_ERROR ${entry.errorCode} (${entry.reason})`
        : `EXPECTATION_FAILED (${entry.reasons.join('; ')})`}`);
    }
    const completedAt = new Date().toISOString();
    if (interrupted) throw new ConfigurationError('INTERRUPTED', 'The self-test suite was interrupted; no report was written.');

    const outcomes = entries.map(e => e.outcome);
    const passedCount = outcomes.filter(o => o === 'PASSED').length;
    const expectationFailed = outcomes.filter(o => o === 'EXPECTATION_FAILED').length;
    const scannerErrors = outcomes.filter(o => o === 'SCANNER_ERROR').length;
    const report: SelfTestReport = {
      reportVersion: '1.0.0',
      suiteId,
      passed: passedCount === entries.length,
      mode: mode.mode,
      relaxedCanonicalPreconditions: [...mode.relaxed],
      totals: { selfTests: entries.length, passed: passedCount, failed: expectationFailed + scannerErrors, expectationFailed, scannerErrors },
      scanner: { name: SCANNER_NAME, version: scannerVersion, revision: tree.revision, trustedTreeClean: tree.clean },
      manifest: { manifestId: manifest.manifestId, manifestVersion: manifest.manifestVersion, sha256: manifestSha256 },
      candidate: { commitSha: candidate.commitSha, applicationPath: candidate.applicationPath, treeId: candidate.treeId, distTreeHash: candidate.distTreeHash },
      toolchain: {
        node: toolchain.node, playwright: toolchain.playwright, axeCore: [...axeVersions].sort(), npm: toolchain.npm,
        browser: { name: manifest.environment.browser.name, version: launched.version },
      },
      startedAt,
      completedAt,
      selfTests: entries,
    };
    try {
      atomicWriteFile(suiteDir, REPORT_FILE, `${JSON.stringify(report, null, 2)}\n`);
    } catch {
      throw new ConfigurationError('OUTPUT_WRITE_FAILED', `${REPORT_FILE} could not be written; no report was published.`);
    }
    return {
      exitCode: suiteExitCode(outcomes),
      suiteDir, reportFile: join(suiteDir, REPORT_FILE), report,
    };
  });
}

export async function main(argv: readonly string[]): Promise<number> {
  try {
    const args = parseSelfTestArgs(argv);
    const summary = await runSelfTest(args, line => process.stderr.write(`inclusiveci-scanner: ${line}\n`));
    process.stdout.write(`${JSON.stringify({
      passed: summary.report.passed, totals: summary.report.totals, reportFile: summary.reportFile, exitCode: summary.exitCode,
    })}\n`);
    return summary.exitCode;
  } catch (error) {
    process.stderr.write(`${formatError(error)}\nNo self-test report was written.\n`);
    return EXIT_FAILURE;
  }
}

if (process.argv[1] !== undefined && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = await main(process.argv.slice(2));
}
