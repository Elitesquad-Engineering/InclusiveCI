// Effective scanner configuration and configurationHash = sha256(canonical JSON with sorted keys).
// Run identity, revisions, mode, and timestamps are excluded, so BASE and HEAD scans with the same scanner match.
import { createHash } from 'node:crypto';
import type { Manifest } from './manifest.ts';
import type { Registries, Timeouts } from './registry.ts';

export const SCANNER_NAME = 'inclusiveci-scanner';

export const DEFAULT_TIMEOUTS: Readonly<Timeouts> = Object.freeze({
  navigationMs: 30_000,
  readinessMs: 10_000,
  observeMs: 2_000,
  checkMs: 60_000,
});

/** Tab bound = focusable elements at start + extra, capped at cap. */
export const TAB_BOUND = Object.freeze({ extra: 2, cap: 100 });

/** Fixed axe options: violations only. Scope is include('[data-component-id="<componentId>"]') per state. */
export const AXE_OPTIONS = Object.freeze({ resultTypes: Object.freeze(['violations']) });

export interface EffectiveConfiguration {
  scanner: { name: string; version: string };
  manifestSha256: string;
  environment: { browser: string; viewport: { width: number; height: number }; locale: string };
  axe: { options: unknown; scope: string };
  timeouts: Timeouts;
  tabBound: { extra: number; cap: number };
  preparations: Array<{ key: string; description: string }>;
  scenarios: Array<{ scenarioId: string; description: string }>;
}

export interface ConfigurationInputs {
  scannerVersion: string;
  manifest: Readonly<Manifest>;
  manifestSha256: string;
  registries: Registries;
  timeouts?: Readonly<Timeouts>;
}

export function buildEffectiveConfiguration(inputs: ConfigurationInputs): EffectiveConfiguration {
  const { manifest } = inputs;
  return {
    scanner: { name: SCANNER_NAME, version: inputs.scannerVersion },
    manifestSha256: inputs.manifestSha256,
    environment: {
      browser: manifest.environment.browser.name,
      viewport: { width: manifest.environment.viewport.width, height: manifest.environment.viewport.height },
      locale: manifest.environment.locale,
    },
    axe: { options: AXE_OPTIONS, scope: 'component-root' },
    timeouts: { ...(inputs.timeouts ?? DEFAULT_TIMEOUTS) },
    tabBound: { ...TAB_BOUND },
    preparations: [...inputs.registries.preparations.entries()]
      .map(([key, p]) => ({ key, description: p.description }))
      .sort((a, b) => (a.key < b.key ? -1 : a.key > b.key ? 1 : 0)),
    scenarios: [...inputs.registries.scenarios.entries()]
      .map(([scenarioId, s]) => ({ scenarioId, description: s.description }))
      .sort((a, b) => (a.scenarioId < b.scenarioId ? -1 : a.scenarioId > b.scenarioId ? 1 : 0)),
  };
}

/** Canonical JSON: object keys sorted by code unit, no whitespace. Rejects values JSON cannot represent exactly. */
export function canonicalJson(value: unknown): string {
  if (value === null || typeof value === 'boolean' || typeof value === 'string') return JSON.stringify(value);
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) throw new TypeError('canonicalJson: non-finite number');
    return JSON.stringify(value);
  }
  if (Array.isArray(value)) return `[${value.map(canonicalJson).join(',')}]`;
  if (typeof value === 'object') {
    const record = value as Record<string, unknown>;
    const keys = Object.keys(record).sort();
    return `{${keys.map(k => {
      if (record[k] === undefined) throw new TypeError(`canonicalJson: undefined at key ${k}`);
      return `${JSON.stringify(k)}:${canonicalJson(record[k])}`;
    }).join(',')}}`;
  }
  throw new TypeError(`canonicalJson: unsupported type ${typeof value}`);
}

export function configurationHash(configuration: EffectiveConfiguration): string {
  return createHash('sha256').update(canonicalJson(configuration), 'utf8').digest('hex');
}
