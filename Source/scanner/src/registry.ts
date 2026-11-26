// Registries for axe state preparation and keyboard scenarios (filled in task 4), and the fail-closed
// completeness check that runs before any build or browser launch.
import type { Page } from 'playwright';
import { ConfigurationError } from './errors.ts';
import { manifestStates } from './manifest.ts';
import type { Manifest } from './manifest.ts';

export const SUPPORTED_BROWSER = 'chromium';

export interface Timeouts {
  navigationMs: number;
  readinessMs: number;
  observeMs: number;
  checkMs: number;
}

/** Result of a deterministic, non-diagnostic action that puts the page in a state before axe runs. */
export type PreparationOutcome = { reached: true } | { reached: false; reason: string };

export interface PreparationContext {
  componentId: string;
  stateId: string;
  /** '[data-component-id="<componentId>"]' */
  componentSelector: string;
  timeouts: Timeouts;
}

export interface StatePreparation {
  componentId: string;
  stateId: string;
  /** Short, recorded description of the action and postcondition. */
  description: string;
  prepare(page: Page, context: PreparationContext): Promise<PreparationOutcome>;
}

/** Diagnosis of the behavior under test. Execution errors are thrown, never returned. */
export type ScenarioOutcome = { status: 'passed' } | { status: 'failed'; expected: string; observed: string };

export interface ScenarioContext {
  componentId: string;
  stateId: string;
  stableTargetId: string;
  componentSelector: string;
  timeouts: Timeouts;
  tabBound: { extra: number; cap: number };
}

export interface KeyboardScenario {
  scenarioId: string;
  description: string;
  run(page: Page, context: ScenarioContext): Promise<ScenarioOutcome>;
}

export interface Registries {
  /** Keyed by stateKey(componentId, stateId). */
  preparations: ReadonlyMap<string, StatePreparation>;
  /** Keyed by scenarioId. */
  scenarios: ReadonlyMap<string, KeyboardScenario>;
}

export function stateKey(componentId: string, stateId: string): string {
  return `${componentId}/${stateId}`;
}

/** Throws a ConfigurationError listing every gap. Must pass before any build or browser launch. */
export function assertRegistriesComplete(manifest: Readonly<Manifest>, registries: Registries): void {
  const gaps: string[] = [];
  if (manifest.environment.browser.name !== SUPPORTED_BROWSER) {
    gaps.push(`manifest browser '${manifest.environment.browser.name}' is not supported (only ${SUPPORTED_BROWSER})`);
  }
  for (const { component, state } of manifestStates(manifest)) {
    const key = stateKey(component.componentId, state.stateId);
    const preparation = registries.preparations.get(key);
    if (preparation === undefined) {
      gaps.push(`state ${key} has no registered preparation action`);
    } else if (preparation.componentId !== component.componentId || preparation.stateId !== state.stateId) {
      gaps.push(`preparation registered under ${key} declares ${stateKey(preparation.componentId, preparation.stateId)}`);
    }
    for (const scenario of state.keyboardScenarios) {
      const impl = registries.scenarios.get(scenario.scenarioId);
      if (impl === undefined) {
        gaps.push(`scenario ${scenario.scenarioId} (${key}) has no registered implementation`);
      } else if (impl.scenarioId !== scenario.scenarioId) {
        gaps.push(`scenario registered under ${scenario.scenarioId} declares ${impl.scenarioId}`);
      }
    }
  }
  if (gaps.length > 0) {
    throw new ConfigurationError('REGISTRY_INCOMPLETE', 'Scanner configuration does not cover the trusted manifest.', gaps);
  }
}
