// Trusted manifest loading. The manifest is read once from the scanner's own checkout (never from the candidate),
// and the same in-memory bytes are hashed, decoded, parsed, and validated before any build or browser starts.
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { validateManifest } from './contract.ts';
import { ConfigurationError, deepFreeze } from './errors.ts';

/** Fixed trusted path, resolved relative to this module. There is no CLI override. */
export const TRUSTED_MANIFEST_PATH: string = fileURLToPath(new URL('../../contracts/target-manifest.json', import.meta.url));

// Scanner-side types for the manifest fields the scanner reads. Validation is done by the contract validator.
export interface KeyboardScenarioDecl { scenarioId: string; stableTargetId: string; description: string }
export interface ManifestState {
  stateId: string;
  description: string;
  route: string;
  axe: boolean;
  keyboardScenarios: KeyboardScenarioDecl[];
}
export interface ManifestComponent { componentId: string; description: string; stableTargets: string[]; states: ManifestState[] }
export interface StateRef { componentId: string; stateId: string }
export interface ExpectedFinding extends StateRef {
  findingType: 'AXE_RULE' | 'KEYBOARD_SCENARIO';
  ruleId?: string;
  scenarioId?: string;
  stableTargetId: string;
}
export interface SelfTest {
  selfTestId: string;
  url: string;
  description: string;
  scope: StateRef[];
  expectedFindings: ExpectedFinding[];
  expectedTargetStatuses: Array<StateRef & { status: string }>;
  expectNoOtherFindings: boolean;
}
export interface Manifest {
  schemaVersion: string;
  manifestId: string;
  manifestVersion: string;
  application: { path: string; readinessSelector: string };
  environment: { browser: { name: string }; viewport: { width: number; height: number }; locale: string };
  components: ManifestComponent[];
  selfTests: SelfTest[];
}

export interface LoadedManifest {
  /** Absolute path the bytes were read from (for diagnostics only; never written to results). */
  readonly path: string;
  /** sha256 (lowercase hex) of the exact bytes that were parsed. */
  readonly sha256: string;
  /** Deep-frozen parsed manifest. */
  readonly manifest: Readonly<Manifest>;
}

const SHA256_PATTERN = /^[0-9a-f]{64}$/;

export interface LoadManifestOptions {
  /** Defaults to TRUSTED_MANIFEST_PATH. Tests pass temporary copies. */
  path?: string;
  /** Value of --expect-manifest-sha256. A mismatch aborts. */
  expectedSha256?: string;
}

export function loadTrustedManifest(options: LoadManifestOptions = {}): LoadedManifest {
  const path = options.path ?? TRUSTED_MANIFEST_PATH;
  if (options.expectedSha256 !== undefined && !SHA256_PATTERN.test(options.expectedSha256)) {
    throw new ConfigurationError('INVALID_EXPECTED_MANIFEST_SHA256',
      '--expect-manifest-sha256 must be 64 lowercase hexadecimal characters.');
  }
  let bytes: Buffer;
  try {
    bytes = readFileSync(path);
  } catch {
    throw new ConfigurationError('MANIFEST_UNREADABLE', 'The trusted manifest could not be read.');
  }
  const sha256 = createHash('sha256').update(bytes).digest('hex');
  if (options.expectedSha256 !== undefined && sha256 !== options.expectedSha256) {
    throw new ConfigurationError('MANIFEST_SHA256_MISMATCH',
      `Trusted manifest sha256 is ${sha256}, expected ${options.expectedSha256}.`);
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
  } catch {
    throw new ConfigurationError('MANIFEST_UNPARSABLE', 'The trusted manifest is not valid UTF-8 JSON.');
  }
  const validation = validateManifest(parsed);
  if (!validation.valid) {
    throw new ConfigurationError('MANIFEST_INVALID', 'The trusted manifest failed contract validation.',
      validation.errors.map(e => `${e.layer} ${e.code ?? e.keyword ?? ''} at ${e.path || '/'}: ${e.message}`));
  }
  return deepFreeze({ path, sha256, manifest: parsed as Manifest });
}

/** All manifest states in manifest order. */
export function manifestStates(manifest: Readonly<Manifest>): Array<{ component: ManifestComponent; state: ManifestState }> {
  return manifest.components.flatMap(component => component.states.map(state => ({ component, state })));
}
