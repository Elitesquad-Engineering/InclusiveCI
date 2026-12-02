// Synthetic execution records for unit tests of assemble and output (no browser). Run identity, revisions, hashes,
// and versions below are documented placeholders in valid contract formats; they are not measurements.
import type { AssembleInput, CheckRun, TargetRun } from '../src/assemble.ts';
import { requiredChecks } from '../src/assemble.ts';
import type { RunContext } from '../src/context.ts';
import type { AxeFinding, KeyboardFinding } from '../src/finding.ts';
import { loadTrustedManifest, manifestStates } from '../src/manifest.ts';

export const loaded = loadTrustedManifest();
export const { manifest, sha256: manifestSha256 } = loaded;

export const CONTEXT: RunContext = {
  runId: '00000000-0000-4000-8000-000000000001',
  attempt: 1,
  repository: { id: 1, fullName: 'example-org/example-repo' },
  pullRequestNumber: 1,
  side: 'HEAD',
  comparison: { baseSelection: 'MERGE_BASE', baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40) },
};

const T0 = Date.parse('2026-01-01T00:00:00.000Z');
const at = (seconds: number): string => new Date(T0 + seconds * 1000).toISOString();

/** Every required check PASSED, for one state. */
export function healthy(componentId: string, stateId: string, index = 0): TargetRun {
  const state = manifest.components.find(c => c.componentId === componentId)!.states.find(s => s.stateId === stateId)!;
  return {
    componentId, stateId,
    attempt: { startedAt: at(index * 10 + 1), completedAt: at(index * 10 + 5) },
    checks: requiredChecks(state).map(c => ({ ...c, status: 'PASSED' }) as CheckRun),
  };
}

/** One healthy record per manifest state, with optional per-state replacements. */
export function runs(overrides: Record<string, (base: TargetRun) => TargetRun> = {}): TargetRun[] {
  return manifestStates(manifest).map(({ component, state }, i) => {
    const base = healthy(component.componentId, state.stateId, i);
    const override = overrides[`${component.componentId}/${state.stateId}`];
    return override ? override(base) : base;
  });
}

export function input(targets: TargetRun[]): AssembleInput {
  return {
    manifest, manifestSha256, context: CONTEXT,
    scanner: { name: 'inclusiveci-scanner', version: '0.1.0', revision: 'c'.repeat(40) },
    configurationHash: 'd'.repeat(64),
    toolchain: {
      node: '22.18.0', playwright: '1.65.1', axeCore: '4.14.1', browser: { name: 'chromium', version: '140.0.0.0' },
      lockfileSha256: 'e'.repeat(64), executableOverride: false,
    },
    startedAt: at(0),
    completedAt: at(1000),
    targets,
  };
}

export function axeFinding(componentId: string, stateId: string, ruleId: string, stableTargetId: string, occurrence = 1): AxeFinding {
  return {
    findingType: 'AXE_RULE', componentId, stateId, ruleId, targetMapping: 'DECLARED', stableTargetId,
    selector: `[data-testid="${stableTargetId}"]`, occurrence, impact: 'critical', message: `${ruleId} help`,
    helpUrl: `https://dequeuniversity.com/rules/axe/4.14/${ruleId}`,
    evidenceRefs: [`evidence/${componentId}/${stateId}/axe.json`],
  };
}

export function keyboardFinding(componentId: string, stateId: string, scenarioId: string, stableTargetId: string): KeyboardFinding {
  return {
    findingType: 'KEYBOARD_SCENARIO', componentId, stateId, scenarioId, targetMapping: 'DECLARED', stableTargetId,
    occurrence: 1, impact: 'unknown', message: `Keyboard scenario ${scenarioId} did not behave as expected.`,
    expected: 'expected behavior', observed: 'observed behavior',
    evidenceRefs: [`evidence/${componentId}/${stateId}/keyboard-${scenarioId}.json`],
  };
}
