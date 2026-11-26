// Pure assembly of the 2.0.0 scan result from per-state execution records. No I/O, no browser, no clock.
// - One target record per manifest state, in manifest order, each with exactly the checks the manifest requires
//   (AXE when axe is enabled, then one KEYBOARD_SCENARIO check per declared scenario, in manifest order).
// - Target status: NOT_RUN when not attempted; TARGET_MISSING or EXECUTION_ERROR from a preparation failure;
//   EXECUTION_ERROR when any check is ERROR; COMPLETED only when every required check is PASSED or FAILED.
// - runStatus (provisional, open decision 10.4): COMPLETE when every target is COMPLETED; otherwise ERROR when any
//   target is EXECUTION_ERROR, else INCOMPLETE.
// - Findings on non-COMPLETED targets are withheld (the contract forbids them) and returned for provenance.json.
// - occurrence is reassigned as a 1-based ordinal per identity tuple, in input (DOM) order.
// The contract validator (src/contract.ts) stays the single authority on schema and semantic rules; this module only
// rejects execution records that are internally inconsistent (a scanner bug), so they can never be published.
import type { CheckError } from './checks.ts';
import type { RunContext } from './context.ts';
import { sideCommitSha } from './context.ts';
import { ConfigurationError } from './errors.ts';
import type { Finding } from './finding.ts';
import { manifestStates } from './manifest.ts';
import type { Manifest, ManifestState } from './manifest.ts';
import type { WithheldDiagnosis } from './provenance.ts';

export type CheckType = 'AXE' | 'KEYBOARD_SCENARIO';
export type CheckStatus = 'PASSED' | 'FAILED' | 'ERROR' | 'NOT_RUN';
export type TargetStatus = 'COMPLETED' | 'TARGET_MISSING' | 'EXECUTION_ERROR' | 'NOT_RUN';
export type RunStatus = 'COMPLETE' | 'INCOMPLETE' | 'ERROR';

/** A contract error object: stable UPPER_SNAKE code and a short message. */
export interface ErrorRecord {
  code: string;
  message: string;
}

/** Execution record of one check, as produced by the executor. occurrence on findings is reassigned here. */
export type CheckRun = { checkType: CheckType; scenarioId?: string } & (
  | { status: 'PASSED' }
  | { status: 'FAILED'; findings: Finding[] }
  | { status: 'ERROR'; error: CheckError | ErrorRecord }
  | { status: 'NOT_RUN'; error: ErrorRecord }
);

/** Execution record of one manifest state. */
export interface TargetRun {
  componentId: string;
  stateId: string;
  /** null when the state was not attempted (target NOT_RUN). */
  attempt: null | {
    startedAt: string;
    completedAt: string;
    /** Navigation, readiness, presence, or page failure before a check could run. */
    prepareFailure?: ErrorRecord;
  };
  /** Required when attempt is null: why the state was not attempted. */
  notRunReason?: ErrorRecord;
  checks: CheckRun[];
}

export interface CheckRecord {
  checkType: CheckType;
  scenarioId?: string;
  status: CheckStatus;
  error?: ErrorRecord;
}
export interface TargetRecord {
  componentId: string;
  stateId: string;
  status: TargetStatus;
  error?: ErrorRecord;
  startedAt?: string;
  completedAt?: string;
  checks: CheckRecord[];
}
export interface Toolchain {
  node: string;
  playwright: string;
  axeCore: string;
  browser: { name: string; version: string };
  lockfileSha256: string;
  executableOverride: boolean;
}
export interface ScanResult {
  schemaVersion: '2.0.0';
  runId: string;
  attempt: number;
  repository: { id: number; fullName: string };
  pullRequestNumber: number;
  side: 'BASE' | 'HEAD';
  commitSha: string;
  comparison: { baseSelection: string; baseSha: string; headSha: string };
  scanner: { name: string; version: string; revision: string };
  manifest: { manifestId: string; manifestVersion: string; sha256: string };
  configurationHash: string;
  toolchain: Toolchain;
  environment: { viewport: { width: number; height: number }; locale: string };
  startedAt: string;
  completedAt: string;
  runStatus: RunStatus;
  targets: TargetRecord[];
  findings: Finding[];
}

export interface AssembleInput {
  manifest: Readonly<Manifest>;
  manifestSha256: string;
  context: Readonly<RunContext>;
  scanner: { name: string; version: string; revision: string };
  configurationHash: string;
  toolchain: Toolchain;
  startedAt: string;
  completedAt: string;
  targets: readonly TargetRun[];
}
export interface Assembled {
  result: ScanResult;
  withheld: WithheldDiagnosis[];
}

export const SKIPPED_AFTER_FAILURE = 'SKIPPED_AFTER_FAILURE';

/** Required checks of a state, in deterministic manifest order. */
export function requiredChecks(state: Readonly<ManifestState>): Array<{ checkType: CheckType; scenarioId?: string }> {
  return [
    ...(state.axe ? [{ checkType: 'AXE' as const }] : []),
    ...state.keyboardScenarios.map(s => ({ checkType: 'KEYBOARD_SCENARIO' as const, scenarioId: s.scenarioId })),
  ];
}

function checkKey(check: { checkType: CheckType; scenarioId?: string }): string {
  return check.checkType === 'AXE' ? 'AXE' : `KEYBOARD_SCENARIO:${check.scenarioId ?? ''}`;
}

function inconsistent(message: string): never {
  throw new ConfigurationError('EXECUTION_RECORD_INCONSISTENT', `Scanner execution records are inconsistent: ${message}`);
}

/** Target status from one state's execution record. Pure; also used by the executor for reporting. */
export function deriveTargetStatus(run: Pick<TargetRun, 'attempt' | 'checks'>): { status: TargetStatus; error?: ErrorRecord } {
  if (run.attempt === null) return { status: 'NOT_RUN' };
  const failure = run.attempt.prepareFailure;
  if (failure !== undefined) return { status: failure.code === 'TARGET_MISSING' ? 'TARGET_MISSING' : 'EXECUTION_ERROR', error: failure };
  const errored = run.checks.find(c => c.status === 'ERROR');
  if (errored !== undefined && errored.status === 'ERROR') return { status: 'EXECUTION_ERROR', error: { ...errored.error } };
  const notRun = run.checks.find(c => c.status === 'NOT_RUN');
  if (notRun !== undefined && notRun.status === 'NOT_RUN') {
    // A skipped check without a preparation failure or an ERROR check has no cause: never COMPLETED.
    return { status: 'EXECUTION_ERROR', error: { ...notRun.error } };
  }
  return { status: 'COMPLETED' };
}

export function deriveRunStatus(statuses: readonly TargetStatus[]): RunStatus {
  if (statuses.every(s => s === 'COMPLETED')) return 'COMPLETE';
  return statuses.includes('EXECUTION_ERROR') ? 'ERROR' : 'INCOMPLETE';
}

function identityKey(f: Finding): string {
  return JSON.stringify([
    f.findingType, f.componentId, f.stateId,
    f.findingType === 'AXE_RULE' ? f.ruleId : f.scenarioId,
    f.targetMapping,
    f.targetMapping === 'DECLARED' ? f.stableTargetId : null,
  ]);
}

function withheldEntry(f: Finding, targetStatus: TargetStatus): WithheldDiagnosis {
  return {
    componentId: f.componentId,
    stateId: f.stateId,
    checkType: f.findingType === 'AXE_RULE' ? 'AXE' : 'KEYBOARD_SCENARIO',
    ...(f.findingType === 'AXE_RULE' ? { ruleId: f.ruleId } : { scenarioId: f.scenarioId }),
    targetMapping: f.targetMapping,
    ...(f.targetMapping === 'DECLARED' ? { stableTargetId: f.stableTargetId } : {}),
    occurrence: f.occurrence,
    targetStatus,
    evidenceRefs: [...f.evidenceRefs],
  };
}

export function assembleScanResult(input: AssembleInput): Assembled {
  const runs = new Map<string, TargetRun>();
  for (const run of input.targets) {
    const key = `${run.componentId}/${run.stateId}`;
    if (runs.has(key)) inconsistent(`duplicate execution record for ${key}`);
    runs.set(key, run);
  }
  const states = manifestStates(input.manifest);
  if (runs.size !== states.length) inconsistent(`expected ${states.length} execution records, got ${runs.size}`);

  const targets: TargetRecord[] = [];
  const published: Finding[] = [];
  const withheld: WithheldDiagnosis[] = [];
  const counters = new Map<string, number>();

  for (const { component, state } of states) {
    const key = `${component.componentId}/${state.stateId}`;
    const run = runs.get(key) ?? inconsistent(`no execution record for ${key}`);
    const required = requiredChecks(state);
    const byKey = new Map<string, CheckRun>();
    for (const check of run.checks) {
      const k = checkKey(check);
      if (byKey.has(k)) inconsistent(`duplicate check ${k} on ${key}`);
      if (!required.some(r => checkKey(r) === k)) inconsistent(`undeclared check ${k} on ${key}`);
      byKey.set(k, check);
    }
    if (byKey.size !== required.length) inconsistent(`missing checks on ${key}`);
    const ordered = required.map(r => byKey.get(checkKey(r))!);

    const { status, error } = deriveTargetStatus({ attempt: run.attempt, checks: ordered });
    const target: TargetRecord = { componentId: component.componentId, stateId: state.stateId, status, checks: [] };
    if (status === 'NOT_RUN') {
      target.error = run.notRunReason !== undefined ? { ...run.notRunReason }
        : inconsistent(`${key} was not attempted but has no reason`);
    } else {
      if (error !== undefined) target.error = { ...error };
      target.startedAt = run.attempt!.startedAt;
      target.completedAt = run.attempt!.completedAt;
    }

    for (const check of ordered) {
      const record: CheckRecord = { checkType: check.checkType, status: check.status };
      if (check.checkType === 'KEYBOARD_SCENARIO') record.scenarioId = check.scenarioId!;
      if (check.status === 'ERROR' || check.status === 'NOT_RUN') record.error = { code: check.error.code, message: check.error.message };
      target.checks.push(record);
      const findings = check.status === 'FAILED' ? check.findings : [];
      for (const finding of findings) {
        const ik = identityKey(finding);
        const occurrence = (counters.get(ik) ?? 0) + 1;
        counters.set(ik, occurrence);
        const numbered = { ...finding, occurrence, evidenceRefs: [...finding.evidenceRefs] } as Finding;
        if (status === 'COMPLETED') published.push(numbered);
        else withheld.push(withheldEntry(numbered, status));
      }
    }
    targets.push(target);
  }

  const { context, manifest } = input;
  const result: ScanResult = {
    schemaVersion: '2.0.0',
    runId: context.runId,
    attempt: context.attempt,
    repository: { id: context.repository.id, fullName: context.repository.fullName },
    pullRequestNumber: context.pullRequestNumber,
    side: context.side,
    commitSha: sideCommitSha(context),
    comparison: { ...context.comparison },
    scanner: { ...input.scanner },
    manifest: { manifestId: manifest.manifestId, manifestVersion: manifest.manifestVersion, sha256: input.manifestSha256 },
    configurationHash: input.configurationHash,
    toolchain: { ...input.toolchain, browser: { ...input.toolchain.browser } },
    environment: {
      viewport: { width: manifest.environment.viewport.width, height: manifest.environment.viewport.height },
      locale: manifest.environment.locale,
    },
    startedAt: input.startedAt,
    completedAt: input.completedAt,
    runStatus: deriveRunStatus(targets.map(t => t.status)),
    targets,
    findings: published,
  };
  return { result, withheld };
}
