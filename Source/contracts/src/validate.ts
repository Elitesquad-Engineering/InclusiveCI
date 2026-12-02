// Validator for the InclusiveCI scanner evidence contract (scan result schemaVersion 2.0.0, target manifest 1.0.0).
// Layer 1: JSON Schema (Ajv 2020-12, strict mode, formats).
// Layer 2: semantic checks the schema cannot express. They run only when layer 1 passes.

import { readFileSync } from 'node:fs';
import { Ajv2020 } from 'ajv/dist/2020.js';
import type { ErrorObject, ValidateFunction } from 'ajv/dist/2020.js';
import addFormatsModule from 'ajv-formats';

export interface ValidationError {
  layer: 'schema' | 'semantic';
  /** Semantic rule code (semantic layer only). */
  code?: string;
  /** Ajv keyword (schema layer only). */
  keyword?: string;
  /** JSON Pointer into the validated document. */
  path: string;
  message: string;
  /** Ajv error params (schema layer only), e.g. missingProperty. */
  params?: Record<string, unknown>;
}

export interface ValidationResult {
  valid: boolean;
  errors: ValidationError[];
}

// Minimal shapes of the fields the semantic checks read. Only used after schema validation passed.
interface KeyboardScenario { scenarioId: string; stableTargetId: string }
interface ManifestState { stateId: string; axe: boolean; keyboardScenarios: KeyboardScenario[] }
interface ManifestComponent { componentId: string; stableTargets: string[]; states: ManifestState[] }
interface StateRef { componentId: string; stateId: string }
interface ExpectedFinding extends StateRef { findingType: string; stableTargetId: string; scenarioId?: string }
interface SelfTest {
  selfTestId: string;
  scope: StateRef[];
  expectedFindings: ExpectedFinding[];
  expectedTargetStatuses: StateRef[];
}
interface Manifest {
  manifestId: string;
  manifestVersion: string;
  environment: { browser: { name: string }; viewport: { width: number; height: number }; locale: string };
  components: ManifestComponent[];
  selfTests: SelfTest[];
}
interface Check {
  checkType: 'AXE' | 'KEYBOARD_SCENARIO';
  scenarioId?: string;
  status: 'PASSED' | 'FAILED' | 'ERROR' | 'NOT_RUN';
}
interface TargetExecution extends StateRef { status: string; startedAt?: string; completedAt?: string; checks: Check[] }
interface Finding extends StateRef {
  findingType: 'AXE_RULE' | 'KEYBOARD_SCENARIO';
  ruleId?: string;
  scenarioId?: string;
  targetMapping: 'DECLARED' | 'UNMAPPED';
  stableTargetId?: string;
  occurrence: number;
}
interface ScanResult {
  side: 'BASE' | 'HEAD';
  commitSha: string;
  comparison: { baseSha: string; headSha: string };
  manifest: { manifestId: string; manifestVersion: string; sha256: string };
  toolchain: { browser: { name: string }; executableOverride: boolean };
  environment: { viewport: { width: number; height: number }; locale: string };
  startedAt: string;
  completedAt: string;
  targets: TargetExecution[];
  findings: Finding[];
}

// ajv-formats is CommonJS; under Node ESM the default import is module.exports (the plugin itself).
type FormatsPlugin = (ajv: Ajv2020) => Ajv2020;
const addFormats: FormatsPlugin =
  (addFormatsModule as unknown as { default?: FormatsPlugin }).default ??
  (addFormatsModule as unknown as FormatsPlugin);

function loadSchema(file: string): object {
  return JSON.parse(readFileSync(new URL(`../${file}`, import.meta.url), 'utf8')) as object;
}

const ajv = new Ajv2020({ strict: true, allErrors: true });
addFormats(ajv);
const manifestSchema: ValidateFunction = ajv.compile(loadSchema('target-manifest.schema.json'));
const scanResultSchema: ValidateFunction = ajv.compile(loadSchema('scan-result.schema.json'));

function schemaErrors(errors: ErrorObject[] | null | undefined): ValidationError[] {
  return (errors ?? []).map(e => ({
    layer: 'schema',
    keyword: e.keyword,
    path: e.instancePath,
    message: e.message ?? e.keyword,
    params: e.params as Record<string, unknown>,
  }));
}

function semantic(code: string, path: string, message: string): ValidationError {
  return { layer: 'semantic', code, path, message };
}

function result(errors: ValidationError[]): ValidationResult {
  return { valid: errors.length === 0, errors };
}

const stateKey = (ref: StateRef): string => `${ref.componentId}/${ref.stateId}`;

/** Validate a target manifest against its schema and semantic rules. */
export function validateManifest(input: unknown): ValidationResult {
  if (!manifestSchema(input)) return result(schemaErrors(manifestSchema.errors));
  const manifest = input as Manifest;
  const errors: ValidationError[] = [];
  const duplicate = (path: string, what: string) =>
    errors.push(semantic('DUPLICATE_ID', path, `Duplicate ${what}.`));

  const components = new Map<string, ManifestComponent>();
  const states = new Map<string, ManifestState>();
  manifest.components.forEach((component, ci) => {
    const cPath = `/components/${ci}`;
    if (components.has(component.componentId)) duplicate(`${cPath}/componentId`, `componentId ${component.componentId}`);
    components.set(component.componentId, component);
    const stateIds = new Set<string>();
    component.states.forEach((state, si) => {
      const sPath = `${cPath}/states/${si}`;
      if (stateIds.has(state.stateId)) duplicate(`${sPath}/stateId`, `stateId ${state.stateId} in ${component.componentId}`);
      stateIds.add(state.stateId);
      states.set(stateKey({ componentId: component.componentId, stateId: state.stateId }), state);
      const scenarioIds = new Set<string>();
      state.keyboardScenarios.forEach((scenario, ki) => {
        const kPath = `${sPath}/keyboardScenarios/${ki}`;
        if (scenarioIds.has(scenario.scenarioId)) duplicate(`${kPath}/scenarioId`, `scenarioId ${scenario.scenarioId}`);
        scenarioIds.add(scenario.scenarioId);
        if (!component.stableTargets.includes(scenario.stableTargetId)) {
          errors.push(semantic('SCENARIO_UNDECLARED_TARGET', `${kPath}/stableTargetId`,
            `Scenario ${scenario.scenarioId} drives ${scenario.stableTargetId}, which is not a stable target of ${component.componentId}.`));
        }
      });
    });
  });

  const selfTestIds = new Set<string>();
  manifest.selfTests.forEach((selfTest, ti) => {
    const tPath = `/selfTests/${ti}`;
    if (selfTestIds.has(selfTest.selfTestId)) duplicate(`${tPath}/selfTestId`, `selfTestId ${selfTest.selfTestId}`);
    selfTestIds.add(selfTest.selfTestId);
    const scope = new Set<string>();
    selfTest.scope.forEach((ref, ri) => {
      if (!states.has(stateKey(ref))) {
        errors.push(semantic('SELF_TEST_UNDECLARED_STATE', `${tPath}/scope/${ri}`, `State ${stateKey(ref)} is not declared.`));
      }
      scope.add(stateKey(ref));
    });
    const outOfScope = (refs: StateRef[], field: string) => refs.forEach((ref, i) => {
      if (!scope.has(stateKey(ref))) {
        errors.push(semantic('SELF_TEST_OUT_OF_SCOPE', `${tPath}/${field}/${i}`, `State ${stateKey(ref)} is not in the self-test scope.`));
      }
    });
    outOfScope(selfTest.expectedFindings, 'expectedFindings');
    outOfScope(selfTest.expectedTargetStatuses, 'expectedTargetStatuses');
    selfTest.expectedFindings.forEach((expected, i) => {
      const component = components.get(expected.componentId);
      const state = states.get(stateKey(expected));
      const declaredTarget = component?.stableTargets.includes(expected.stableTargetId) ?? false;
      const declaredScenario = expected.findingType !== 'KEYBOARD_SCENARIO' ||
        (state?.keyboardScenarios.some(s => s.scenarioId === expected.scenarioId) ?? false);
      if (!declaredTarget || !declaredScenario) {
        errors.push(semantic('SELF_TEST_UNDECLARED_TARGET', `${tPath}/expectedFindings/${i}`,
          'Expected finding references an undeclared stable target or keyboard scenario.'));
      }
      if (expected.findingType === 'KEYBOARD_SCENARIO') {
        const scenario = state?.keyboardScenarios.find(s => s.scenarioId === expected.scenarioId);
        if (scenario && scenario.stableTargetId !== expected.stableTargetId) {
          errors.push(semantic('SELF_TEST_SCENARIO_TARGET_MISMATCH', `${tPath}/expectedFindings/${i}/stableTargetId`,
            `Scenario ${scenario.scenarioId} drives ${scenario.stableTargetId}, not ${expected.stableTargetId}.`));
        }
      }
      if (expected.findingType === 'AXE_RULE' && state && !state.axe) {
        errors.push(semantic('SELF_TEST_AXE_DISABLED', `${tPath}/expectedFindings/${i}`,
          `Expected AXE_RULE finding references ${stateKey(expected)}, which has axe disabled.`));
      }
    });
  });
  return result(errors);
}

/**
 * Validate a scan result against its schema and against the trusted manifest it claims to use.
 * manifestSha256 is the sha256 of the exact trusted manifest file bytes.
 * options.canonical (default true) requires eligibility for a canonical comparison: no browser executable override.
 * Pass { canonical: false } for local diagnostic scans.
 * Throws if the supplied trusted manifest is itself invalid (a configuration error, not evidence).
 */
export function validateScanResult(
  input: unknown,
  manifestInput: unknown,
  manifestSha256: string,
  options: { canonical?: boolean } = {},
): ValidationResult {
  const canonical = options.canonical ?? true;
  const manifestCheck = validateManifest(manifestInput);
  if (!manifestCheck.valid) {
    throw new Error(`Trusted manifest is invalid: ${JSON.stringify(manifestCheck.errors)}`);
  }
  if (!scanResultSchema(input)) return result(schemaErrors(scanResultSchema.errors));
  const scan = input as ScanResult;
  const manifest = manifestInput as Manifest;
  const errors: ValidationError[] = [];

  // Provenance.
  const expectedSha = scan.side === 'BASE' ? scan.comparison.baseSha : scan.comparison.headSha;
  if (scan.commitSha !== expectedSha) {
    errors.push(semantic('COMMIT_SHA_MISMATCH', '/commitSha',
      `commitSha must equal comparison.${scan.side === 'BASE' ? 'baseSha' : 'headSha'} for side ${scan.side}.`));
  }
  const manifestFields: Array<[keyof ScanResult['manifest'], string]> = [
    ['manifestId', manifest.manifestId],
    ['manifestVersion', manifest.manifestVersion],
    ['sha256', manifestSha256],
  ];
  for (const [field, expected] of manifestFields) {
    if (scan.manifest[field] !== expected) {
      errors.push(semantic('MANIFEST_MISMATCH', `/manifest/${field}`,
        `manifest.${field} is ${scan.manifest[field]}, expected ${expected} from the trusted manifest.`));
    }
  }

  // Environment and toolchain must match the trusted manifest.
  const environmentFields: Array<[string, unknown, unknown]> = [
    ['/environment/viewport/width', scan.environment.viewport.width, manifest.environment.viewport.width],
    ['/environment/viewport/height', scan.environment.viewport.height, manifest.environment.viewport.height],
    ['/environment/locale', scan.environment.locale, manifest.environment.locale],
    ['/toolchain/browser/name', scan.toolchain.browser.name, manifest.environment.browser.name],
  ];
  for (const [path, actual, expected] of environmentFields) {
    if (actual !== expected) {
      errors.push(semantic('ENVIRONMENT_MISMATCH', path,
        `${path} is ${String(actual)}, expected ${String(expected)} from the trusted manifest.`));
    }
  }
  if (canonical && scan.toolchain.executableOverride === true) {
    errors.push(semantic('NON_CANONICAL_TOOLCHAIN', '/toolchain/executableOverride',
      'A browser executable override was used; the result is not eligible for a canonical comparison.'));
  }

  // Timestamps.
  const checkOrder = (path: string, startedAt?: string, completedAt?: string) => {
    if (startedAt && completedAt && Date.parse(startedAt) > Date.parse(completedAt)) {
      errors.push(semantic('TIMESTAMP_ORDER', path, 'startedAt is later than completedAt.'));
    }
  };
  checkOrder('', scan.startedAt, scan.completedAt);
  scan.targets.forEach((t, i) => checkOrder(`/targets/${i}`, t.startedAt, t.completedAt));

  // Coverage: exactly one execution record per manifest component state.
  const components = new Map(manifest.components.map(c => [c.componentId, c]));
  const declaredStates = new Map<string, ManifestState>();
  for (const c of manifest.components) {
    for (const s of c.states) declaredStates.set(stateKey({ componentId: c.componentId, stateId: s.stateId }), s);
  }
  const records = new Map<string, TargetExecution>();
  const recordIndex = new Map<string, number>();
  scan.targets.forEach((target, i) => {
    const key = stateKey(target);
    if (!declaredStates.has(key)) {
      errors.push(semantic('COVERAGE_UNDECLARED_TARGET', `/targets/${i}`, `Target ${key} is not declared in the manifest.`));
    } else if (records.has(key)) {
      errors.push(semantic('COVERAGE_DUPLICATE_TARGET', `/targets/${i}`, `Target ${key} has more than one execution record.`));
    } else {
      records.set(key, target);
      recordIndex.set(key, i);
    }
  });
  for (const key of declaredStates.keys()) {
    if (!records.has(key)) {
      errors.push(semantic('COVERAGE_MISSING_TARGET', '/targets', `Manifest state ${key} has no execution record.`));
    }
  }

  // Findings.
  const identities = new Set<string>();
  scan.findings.forEach((finding, i) => {
    const path = `/findings/${i}`;
    const key = stateKey(finding);
    const state = declaredStates.get(key);
    if (!state) {
      errors.push(semantic('FINDING_UNDECLARED_TARGET', path, `Finding references undeclared state ${key}.`));
    } else {
      if (records.get(key)?.status !== 'COMPLETED') {
        errors.push(semantic('FINDING_ON_NON_COMPLETED_TARGET', path, `Finding references ${key}, which is not COMPLETED.`));
      }
      if (finding.findingType === 'AXE_RULE' && !state.axe) {
        errors.push(semantic('FINDING_AXE_DISABLED', path, `AXE_RULE finding references ${key}, which has axe disabled.`));
      }
      const component = components.get(finding.componentId)!;
      if (finding.targetMapping === 'DECLARED' && !component.stableTargets.includes(finding.stableTargetId!)) {
        errors.push(semantic('FINDING_UNDECLARED_STABLE_TARGET', `${path}/stableTargetId`,
          `${finding.stableTargetId} is not a stable target of ${finding.componentId}.`));
      }
      if (finding.findingType === 'KEYBOARD_SCENARIO') {
        const scenario = state.keyboardScenarios.find(s => s.scenarioId === finding.scenarioId);
        if (!scenario) {
          errors.push(semantic('FINDING_UNDECLARED_SCENARIO', `${path}/scenarioId`,
            `Scenario ${finding.scenarioId} is not declared for ${key}.`));
        } else if (scenario.stableTargetId !== finding.stableTargetId) {
          errors.push(semantic('FINDING_SCENARIO_TARGET_MISMATCH', `${path}/stableTargetId`,
            `Scenario ${scenario.scenarioId} drives ${scenario.stableTargetId}, not ${finding.stableTargetId}.`));
        }
      }
    }
    // Identity excludes selector and message; UNMAPPED findings have no stable target in their identity.
    const identity = [
      finding.findingType, finding.componentId, finding.stateId,
      finding.ruleId ?? finding.scenarioId, finding.targetMapping, finding.stableTargetId ?? '',
      finding.occurrence,
    ].join('|');
    if (identities.has(identity)) {
      errors.push(semantic('DUPLICATE_FINDING_OCCURRENCE', path,
        `Another finding has the same identity and occurrence ${finding.occurrence}.`));
    }
    identities.add(identity);
  });

  // Per-check coverage, evaluated on the single execution record of each declared state.
  // Check key: "AXE" or "KEYBOARD_SCENARIO|<scenarioId>". Findings map to the same keys.
  const checkKey = (type: string, scenarioId?: string): string =>
    type === 'AXE' || type === 'AXE_RULE' ? 'AXE' : `KEYBOARD_SCENARIO|${scenarioId}`;
  const findingKeys = new Map<string, Set<string>>();
  for (const f of scan.findings) {
    const key = stateKey(f);
    if (!findingKeys.has(key)) findingKeys.set(key, new Set());
    findingKeys.get(key)!.add(checkKey(f.findingType, f.scenarioId));
  }
  const checkStatus = new Map<string, Map<string, Check['status']>>();
  for (const [key, target] of records) {
    const state = declaredStates.get(key)!;
    const tPath = `/targets/${recordIndex.get(key)!}`;
    const completed = target.status === 'COMPLETED';
    const required = new Set<string>(state.keyboardScenarios.map(s => checkKey('KEYBOARD_SCENARIO', s.scenarioId)));
    if (state.axe) required.add('AXE');
    const seen = new Map<string, Check['status']>();
    checkStatus.set(key, seen);
    target.checks.forEach((c, ci) => {
      const cPath = `${tPath}/checks/${ci}`;
      const ck = checkKey(c.checkType, c.scenarioId);
      const label = c.checkType === 'AXE' ? 'AXE check' : `KEYBOARD_SCENARIO check ${c.scenarioId}`;
      if (!required.has(ck)) {
        errors.push(semantic('CHECK_UNDECLARED', cPath, c.checkType === 'AXE'
          ? `AXE check on ${key}, which has axe disabled.`
          : `Keyboard scenario ${c.scenarioId} is not declared for ${key}.`));
        return;
      }
      if (seen.has(ck)) {
        errors.push(semantic('CHECK_DUPLICATE', cPath, `${label} appears more than once for ${key}.`));
        return;
      }
      seen.set(ck, c.status);
      if (!completed) return;
      if (c.status === 'ERROR' || c.status === 'NOT_RUN') {
        errors.push(semantic('CHECK_NOT_TERMINAL', `${cPath}/status`,
          `${label} on COMPLETED target ${key} has status ${c.status}; it must be PASSED or FAILED.`));
      }
      const hasFinding = findingKeys.get(key)?.has(ck) ?? false;
      if (c.status === 'FAILED' && !hasFinding) {
        errors.push(semantic('CHECK_FINDING_MISMATCH', `${cPath}/status`,
          `${label} on ${key} is FAILED but no matching finding was reported.`));
      } else if (c.status === 'PASSED' && hasFinding) {
        errors.push(semantic('CHECK_FINDING_MISMATCH', `${cPath}/status`,
          `${label} on ${key} is PASSED but a matching finding was reported.`));
      }
    });
    if (completed) {
      for (const ck of required) {
        if (!seen.has(ck)) {
          errors.push(semantic('CHECK_MISSING', `${tPath}/checks`,
            `COMPLETED target ${key} has no ${ck === 'AXE' ? 'AXE check' : `check for ${ck.split('|')[1]}`}.`));
        }
      }
    }
  }
  // A finding on a COMPLETED target needs a FAILED check of its type. PASSED is reported above at the check;
  // findings already rejected as undeclared, axe-disabled, or on non-COMPLETED targets are not re-reported here.
  scan.findings.forEach((f, i) => {
    const key = stateKey(f);
    const state = declaredStates.get(key);
    if (!state || records.get(key)?.status !== 'COMPLETED') return;
    if (f.findingType === 'AXE_RULE' && !state.axe) return;
    if (f.findingType === 'KEYBOARD_SCENARIO' && !state.keyboardScenarios.some(s => s.scenarioId === f.scenarioId)) return;
    const status = checkStatus.get(key)?.get(checkKey(f.findingType, f.scenarioId));
    if (status !== 'FAILED' && status !== 'PASSED') {
      errors.push(semantic('CHECK_FINDING_MISMATCH', `/findings/${i}`,
        `Finding on ${key} has no FAILED ${f.findingType === 'AXE_RULE' ? 'AXE' : `KEYBOARD_SCENARIO ${f.scenarioId}`} check.`));
    }
  });

  return result(errors);
}
