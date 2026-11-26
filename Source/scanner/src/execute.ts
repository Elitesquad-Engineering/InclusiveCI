// Per-state execution. States run sequentially in one launched browser, in manifest order. Every required check
// (AXE, then the declared keyboard scenarios, in manifest order) runs in its own fresh context and page:
// preparePage (navigation, readiness, presence), then the check.
// - A preparation failure marks that check NOT_RUN with the preparation error code and is recorded as the target's
//   preparation failure (TARGET_MISSING -> target TARGET_MISSING; anything else -> EXECUTION_ERROR).
// - After a preparation failure or an ERROR check, the remaining checks of the state are NOT_RUN with
//   SKIPPED_AFTER_FAILURE (the NOT_RUN skip rule).
// - Evidence is written before any reference to it is returned: evidence/<c>/<s>/axe.json (raw axe results) for every
//   completed axe analysis, and evidence/<c>/<s>/keyboard-<scenarioId>.json (plus a .png screenshot when the page is
//   still usable) for FAILED or ERROR scenarios.
// Target status itself is derived by the pure deriveTargetStatus in assemble.ts.
import { axeEvidencePath, runAxeCheck } from './axe.ts';
import type { LaunchedBrowser, CheckPage } from './browser.ts';
import { newCheckPage } from './browser.ts';
import { classifyCheckError } from './checks.ts';
import { SKIPPED_AFTER_FAILURE, requiredChecks } from './assemble.ts';
import type { CheckRun, ErrorRecord, TargetRun } from './assemble.ts';
import type { KeyboardFinding } from './finding.ts';
import { manifestStates } from './manifest.ts';
import type { Manifest, ManifestComponent, ManifestState } from './manifest.ts';
import type { EvidenceWriter } from './output.ts';
import { componentSelector, preparePage, stateUrl } from './prepare.ts';
import { stateKey } from './registry.ts';
import type { Registries, Timeouts } from './registry.ts';
import { runScenarioCheck } from './scenarios/index.ts';
import type { ScenarioCheckOutcome } from './scenarios/index.ts';

export interface ExecuteRequest {
  manifest: Readonly<Manifest>;
  registries: Registries;
  /** Base URL of the served application. */
  baseUrl: string;
  launched: LaunchedBrowser;
  evidence: EvidenceWriter;
  timeouts: Readonly<Timeouts>;
  tabBound: { extra: number; cap: number };
  /** Clock, injectable for tests. */
  now?: () => Date;
  /**
   * Per-state plan (self-tests). Default: every state runs at its manifest route. A state may instead run at another
   * same-origin path (the self-test url), or not be attempted (target NOT_RUN, every check NOT_RUN with the reason).
   */
  plan?: (component: ManifestComponent, state: ManifestState) => StatePlan;
}

export type StatePlan = { run: true; route: string } | { run: false; reason: ErrorRecord };

export interface ExecuteResult {
  targets: TargetRun[];
  /** results.testEngine.version of every completed axe analysis, in execution order. */
  axeVersions: string[];
}

function skipped(cause: ErrorRecord): ErrorRecord {
  return { code: SKIPPED_AFTER_FAILURE, message: `Skipped after an earlier failure of this target (${cause.code}).` };
}

async function openCheckPage(launched: LaunchedBrowser): Promise<CheckPage | ErrorRecord> {
  try {
    return await newCheckPage(launched);
  } catch (error) {
    return classifyCheckError(error, launched.browser.isConnected() ? 'ok' : 'disconnected');
  }
}

async function scenarioEvidence(req: ExecuteRequest, checkPage: CheckPage, component: ManifestComponent, state: ManifestState,
  scenarioId: string, outcome: Exclude<ScenarioCheckOutcome, { status: 'PASSED' }>): Promise<string[]> {
  const { componentId } = component;
  const { stateId } = state;
  const refs = [req.evidence.write(componentId, stateId, `keyboard-${scenarioId}.json`,
    `${JSON.stringify({ componentId, stateId, scenarioId, ...outcome }, null, 2)}\n`)];
  if (checkPage.health() === 'ok') {
    let png: Buffer | null = null;
    try {
      png = await checkPage.page.screenshot({ type: 'png', timeout: req.timeouts.observeMs });
    } catch {
      png = null; // A screenshot is optional evidence; its absence is not referenced.
    }
    if (png !== null) refs.push(req.evidence.write(componentId, stateId, `keyboard-${scenarioId}.png`, png));
  }
  return refs;
}

async function runState(req: ExecuteRequest, component: ManifestComponent, state: ManifestState, route: string,
  versions: string[]): Promise<TargetRun> {
  const now = req.now ?? (() => new Date());
  const { componentId } = component;
  const { stateId } = state;
  const startedAt = now().toISOString();
  const checks: CheckRun[] = [];
  let prepareFailure: ErrorRecord | undefined;
  let failure: ErrorRecord | undefined;

  for (const spec of requiredChecks(state)) {
    const head = spec.checkType === 'AXE' ? { checkType: 'AXE' as const } : { checkType: 'KEYBOARD_SCENARIO' as const, scenarioId: spec.scenarioId! };
    if (failure !== undefined) {
      checks.push({ ...head, status: 'NOT_RUN', error: skipped(failure) });
      continue;
    }
    const opened = await openCheckPage(req.launched);
    if (!('page' in opened)) {
      checks.push({ ...head, status: 'ERROR', error: opened });
      failure = opened;
      continue;
    }
    const checkPage = opened;
    try {
      const prepared = await preparePage(checkPage, {
        url: stateUrl(req.baseUrl, route),
        readinessSelector: req.manifest.application.readinessSelector,
        componentId,
        stableTargets: component.stableTargets,
        timeouts: req.timeouts,
      });
      if (!prepared.ok) {
        prepareFailure = { code: prepared.code, message: prepared.message };
        failure = prepareFailure;
        checks.push({ ...head, status: 'NOT_RUN', error: { ...prepareFailure } });
        continue;
      }
      if (head.checkType === 'AXE') {
        const outcome = await runAxeCheck(checkPage, {
          componentId, stateId, stableTargets: component.stableTargets,
          preparation: req.registries.preparations.get(stateKey(componentId, stateId))!, timeouts: req.timeouts,
        });
        if (outcome.status === 'ERROR') {
          checks.push({ ...head, status: 'ERROR', error: outcome.error });
          failure = outcome.error;
          continue;
        }
        versions.push(outcome.testEngineVersion);
        const written = req.evidence.write(componentId, stateId, 'axe.json', `${JSON.stringify(outcome.results, null, 2)}\n`);
        if (written !== axeEvidencePath(componentId, stateId)) throw new Error('axe evidence path mismatch');
        checks.push(outcome.status === 'FAILED' ? { ...head, status: 'FAILED', findings: outcome.findings } : { ...head, status: 'PASSED' });
        continue;
      }
      const decl = state.keyboardScenarios.find(s => s.scenarioId === head.scenarioId)!;
      const outcome = await runScenarioCheck(checkPage, req.registries.scenarios.get(head.scenarioId)!, {
        componentId, stateId, stableTargetId: decl.stableTargetId, componentSelector: componentSelector(componentId),
        timeouts: req.timeouts, tabBound: { ...req.tabBound },
      });
      if (outcome.status === 'PASSED') {
        checks.push({ ...head, status: 'PASSED' });
        continue;
      }
      const refs = await scenarioEvidence(req, checkPage, component, state, head.scenarioId, outcome);
      if (outcome.status === 'ERROR') {
        checks.push({ ...head, status: 'ERROR', error: outcome.error });
        failure = outcome.error;
        continue;
      }
      const finding: KeyboardFinding = {
        findingType: 'KEYBOARD_SCENARIO', componentId, stateId, scenarioId: head.scenarioId,
        targetMapping: 'DECLARED', stableTargetId: decl.stableTargetId, occurrence: 1, impact: 'unknown',
        message: `Keyboard scenario ${head.scenarioId} did not behave as expected.`,
        expected: outcome.expected, observed: outcome.observed, evidenceRefs: refs,
      };
      checks.push({ ...head, status: 'FAILED', findings: [finding] });
    } finally {
      await checkPage.close();
    }
  }
  return {
    componentId, stateId,
    attempt: { startedAt, completedAt: now().toISOString(), ...(prepareFailure !== undefined ? { prepareFailure } : {}) },
    checks,
  };
}

/** Runs every manifest state in manifest order. Evidence write failures propagate (exit 1, nothing published). */
export async function executeStates(req: ExecuteRequest): Promise<ExecuteResult> {
  const targets: TargetRun[] = [];
  const axeVersions: string[] = [];
  for (const { component, state } of manifestStates(req.manifest)) {
    const plan: StatePlan = req.plan?.(component, state) ?? { run: true, route: state.route };
    if (!plan.run) {
      targets.push({
        componentId: component.componentId, stateId: state.stateId, attempt: null, notRunReason: { ...plan.reason },
        checks: requiredChecks(state).map(c => ({ ...c, status: 'NOT_RUN' as const, error: { ...plan.reason } })),
      });
      continue;
    }
    targets.push(await runState(req, component, state, plan.route, axeVersions));
  }
  return { targets, axeVersions };
}
