import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { validateManifest, validateScanResult } from '../src/validate.ts';
import type { ValidationResult } from '../src/validate.ts';

const root = new URL('../', import.meta.url);
const read = (path: string): string => readFileSync(new URL(path, root), 'utf8');
const readJson = (path: string): any => JSON.parse(read(path));

const manifestBytes = readFileSync(new URL('target-manifest.json', root));
const manifestSha256 = createHash('sha256').update(manifestBytes).digest('hex');
const manifest = JSON.parse(manifestBytes.toString('utf8'));

const jsonFiles = (dir: string): string[] =>
  readdirSync(new URL(dir, root)).filter(f => f.startsWith(dir.includes('invalid') ? 'invalid-' : 'valid-') && f.endsWith('.json'));
const validFiles = jsonFiles('examples/');
const invalidFiles = jsonFiles('examples/invalid/');
const expectations: Record<string, any> = readJson('examples/invalid/expectations.json');

const check = (scan: unknown, sha = manifestSha256): ValidationResult => validateScanResult(scan, manifest, sha);
const codes = (r: ValidationResult): string[] => r.errors.map(e => e.code ?? e.keyword ?? '');
const example = (name: string): any => structuredClone(readJson(`examples/${name}.json`));

test('target manifest is valid against its schema and semantic rules', () => {
  assert.deepEqual(validateManifest(manifest), { valid: true, errors: [] });
});

test('example sets are present', () => {
  assert.equal(validFiles.length, 4);
  assert.equal(invalidFiles.length, 11);
  assert.deepEqual([...invalidFiles].sort(), Object.keys(expectations).sort());
});

for (const file of validFiles) {
  test(`valid example ${file} passes with zero errors`, () => {
    assert.deepEqual(check(readJson(`examples/${file}`)), { valid: true, errors: [] });
  });
}

for (const file of invalidFiles) {
  test(`invalid example ${file} fails at the expected layer`, () => {
    const expected = expectations[file];
    const r = check(readJson(`examples/invalid/${file}`));
    assert.equal(r.valid, false);
    assert.ok(r.errors.every(e => e.layer === expected.layer), `only ${expected.layer} errors: ${JSON.stringify(r.errors)}`);
    if (expected.layer === 'semantic') {
      assert.deepEqual([...new Set(codes(r))], [expected.rule]);
    } else {
      const match = r.errors.find(e => e.path === expected.instancePath && e.keyword === expected.keyword);
      assert.ok(match, `expected ${expected.keyword} at "${expected.instancePath}": ${JSON.stringify(r.errors)}`);
      if (expected.missingProperty) assert.equal(match.params?.missingProperty, expected.missingProperty);
      if (expected.additionalProperty) assert.equal(match.params?.additionalProperty, expected.additionalProperty);
    }
  });
}

test('manifest preserves harness component IDs, test IDs, and fixture URLs', () => {
  const source = read('../examples/component-harness/src/main.tsx');
  const readme = read('../examples/component-harness/README.md');
  const extract = (text: string, re: RegExp): Set<string> => new Set([...text.matchAll(re)].map(m => m[1]));

  const sourceComponents = extract(source, /data-component-id="([^"]+)"/g);
  const sourceTestIds = extract(source, /data-testid="([^"]+)"/g);
  // Harness chrome, not part of any component under test.
  const chromeTestIds = ['active-fixture', 'harness'];
  for (const id of chromeTestIds) assert.ok(sourceTestIds.has(id), `chrome test ID ${id} still exists`);
  const componentTestIds = new Set([...sourceTestIds].filter(id => !chromeTestIds.includes(id)));

  const manifestComponents = new Set<string>(manifest.components.map((c: any) => c.componentId));
  const manifestTargets = new Set<string>(manifest.components.flatMap((c: any) => c.stableTargets));
  assert.deepEqual(manifestComponents, sourceComponents);
  assert.deepEqual(manifestTargets, componentTestIds);

  const fixtureList = source.match(/const fixtures: Fixture\[\] = \[([^\]]+)\]/);
  assert.ok(fixtureList, 'fixtures array found in main.tsx');
  const fixtureNames = extract(fixtureList[1], /'([^']+)'/g);
  assert.ok(fixtureNames.size >= 7);
  assert.match(source, /get\('legacy'\) === '1'/);

  const readmeUrls = extract(readme, /^\| `(\/\?[^`]+)`/gm);
  assert.ok(readmeUrls.size >= 9);
  const selfTestUrls = new Set<string>(manifest.selfTests.map((t: any) => t.url));
  for (const name of fixtureNames) assert.ok(selfTestUrls.has(`/?fixture=${name}`), `self-test for fixture ${name}`);
  for (const url of readmeUrls) assert.ok(selfTestUrls.has(url), `self-test for README URL ${url}`);
  assert.ok(selfTestUrls.has('/?legacy=1'));

  assert.equal(manifest.application.readinessSelector, 'html[data-harness-ready="true"]');
  assert.match(source, /dataset\.harnessReady = 'true'/);
});

test('every example records the sha256 of the actual manifest bytes', () => {
  const all = [...validFiles.map(f => `examples/${f}`), ...invalidFiles.map(f => `examples/invalid/${f}`)];
  for (const path of all) assert.equal(readJson(path).manifest.sha256, manifestSha256, path);
});

test('commitSha must match the comparison SHA for its side', () => {
  const scan = example('valid-clean-base');
  scan.commitSha = scan.comparison.headSha;
  assert.deepEqual(codes(check(scan)), ['COMMIT_SHA_MISMATCH']);
});

test('manifest identity and hash must match the trusted manifest', () => {
  const scan = example('valid-clean-base');
  scan.manifest.manifestVersion = '1.0.1';
  assert.deepEqual(codes(check(scan)), ['MANIFEST_MISMATCH']);
  assert.deepEqual(codes(check(example('valid-clean-base'), 'f'.repeat(64))), ['MANIFEST_MISMATCH']);
});

test('UNMAPPED finding without a selector is rejected; with a selector it is accepted', () => {
  const scan = example('valid-button-regression');
  const finding = scan.findings[1];
  finding.targetMapping = 'UNMAPPED';
  delete finding.stableTargetId;
  assert.equal(check(scan).valid, true);
  delete finding.selector;
  const r = check(scan);
  assert.equal(r.valid, false);
  assert.ok(r.errors.some(e => e.keyword === 'required' && e.params?.missingProperty === 'selector'));
});

test('KEYBOARD_SCENARIO finding without expected/observed is rejected', () => {
  for (const field of ['expected', 'observed']) {
    const scan = example('valid-keyboard-failure');
    delete scan.findings[1][field];
    const r = check(scan);
    assert.equal(r.valid, false);
    assert.ok(r.errors.some(e => e.keyword === 'required' && e.params?.missingProperty === field), field);
  }
});

test('impact null is rejected; it must be "unknown"', () => {
  const scan = example('valid-button-regression');
  scan.findings[1].impact = null;
  const r = check(scan);
  assert.equal(r.valid, false);
  assert.ok(r.errors.some(e => e.path === '/findings/1/impact' && e.keyword === 'enum'));
});

test('COMPLETED target with zero findings is valid and distinct from TARGET_MISSING', () => {
  const clean = example('valid-clean-base');
  const missing = example('valid-incomplete-missing-target');
  const status = (scan: any) => scan.targets.find((t: any) => t.componentId === 'payment-button' && t.stateId === 'default').status;
  assert.equal(check(clean).valid, true);
  assert.equal(status(clean), 'COMPLETED');
  assert.equal(clean.findings.filter((f: any) => f.componentId === 'payment-button').length, 0);
  assert.equal(check(missing).valid, true);
  assert.equal(status(missing), 'TARGET_MISSING');
  assert.equal(missing.runStatus, 'INCOMPLETE');

  const claimedComplete = example('valid-incomplete-missing-target');
  claimedComplete.runStatus = 'COMPLETE';
  assert.equal(check(claimedComplete).valid, false);
});

test('coverage rejects undeclared and duplicate execution records', () => {
  const undeclared = example('valid-clean-base');
  undeclared.targets.push({ ...undeclared.targets[0], componentId: 'unknown-component' });
  assert.deepEqual(codes(check(undeclared)), ['COVERAGE_UNDECLARED_TARGET']);
  const duplicate = example('valid-clean-base');
  duplicate.targets.push({ ...duplicate.targets[0] });
  assert.deepEqual(codes(check(duplicate)), ['COVERAGE_DUPLICATE_TARGET']);
});

test('manifest semantic rules reject duplicate IDs and undeclared references', () => {
  const m = structuredClone(manifest);
  m.components.push(structuredClone(m.components[0]));
  m.components[1].states[0].keyboardScenarios.push({ scenarioId: 'stray', stableTargetId: 'payment-button', description: 'x' });
  m.selfTests[0].scope.push({ componentId: 'payment-button', stateId: 'nope' });
  const r = validateManifest(m);
  assert.deepEqual([...new Set(codes(r))].sort(), ['DUPLICATE_ID', 'SCENARIO_UNDECLARED_TARGET', 'SELF_TEST_UNDECLARED_STATE']);
});

test('environment and browser name must match the trusted manifest environment', () => {
  const mutations: Array<[string, (scan: any) => void]> = [
    ['/environment/viewport/width', s => { s.environment.viewport.width = 1024; }],
    ['/environment/viewport/height', s => { s.environment.viewport.height = 600; }],
    ['/environment/locale', s => { s.environment.locale = 'en-GB'; }],
    ['/toolchain/browser/name', s => { s.toolchain.browser.name = 'firefox'; }],
  ];
  for (const [path, mutate] of mutations) {
    const scan = example('valid-clean-base');
    mutate(scan);
    const r = check(scan);
    assert.deepEqual(codes(r), ['ENVIRONMENT_MISMATCH'], path);
    assert.equal(r.errors[0].path, path);
  }
});

test('executableOverride is non-canonical by default and allowed for local diagnostic scans', () => {
  const scan = example('valid-clean-base');
  scan.toolchain.executableOverride = true;
  const r = check(scan);
  assert.deepEqual(codes(r), ['NON_CANONICAL_TOOLCHAIN']);
  assert.equal(r.errors[0].path, '/toolchain/executableOverride');
  assert.deepEqual(validateScanResult(scan, manifest, manifestSha256, { canonical: false }), { valid: true, errors: [] });
  assert.equal(scan.toolchain.executableOverride, true);
});

test('self-test keyboard expectation must use the target its scenario drives', () => {
  const m = structuredClone(manifest);
  const selfTest = m.selfTests.find((t: any) => t.selfTestId === 'modal-focus');
  selfTest.expectedFindings[0].stableTargetId = 'outside-dialog';
  assert.deepEqual(codes(validateManifest(m)), ['SELF_TEST_SCENARIO_TARGET_MISMATCH']);
});

// Manifest clone with axe disabled on confirmation-modal/modal-open (it keeps keyboard scenario modal-focus-contained).
// Scan records used with it must drop the AXE check on that state, which is no longer declared.
const axeDisabledManifest = (): any => {
  const m = structuredClone(manifest);
  m.components.find((c: any) => c.componentId === 'confirmation-modal')
    .states.find((s: any) => s.stateId === 'modal-open').axe = false;
  return m;
};
const target = (scan: any, componentId: string, stateId: string): any =>
  scan.targets.find((t: any) => t.componentId === componentId && t.stateId === stateId);
const modalOpen = (scan: any): any => target(scan, 'confirmation-modal', 'modal-open');
const withoutModalOpenAxeCheck = (scan: any): any => {
  modalOpen(scan).checks = modalOpen(scan).checks.filter((c: any) => c.checkType !== 'AXE');
  return scan;
};
const sha256Of = (value: unknown): string => createHash('sha256').update(JSON.stringify(value)).digest('hex');

test('self-test AXE_RULE expectation on an axe-disabled state is rejected', () => {
  const m = axeDisabledManifest();
  assert.deepEqual(validateManifest(m), { valid: true, errors: [] });
  m.selfTests.find((t: any) => t.selfTestId === 'modal-focus').expectedFindings.push({
    findingType: 'AXE_RULE', componentId: 'confirmation-modal', stateId: 'modal-open', ruleId: 'aria-dialog-name', stableTargetId: 'modal-trigger',
  });
  assert.deepEqual(codes(validateManifest(m)), ['SELF_TEST_AXE_DISABLED']);
});

test('AXE_RULE finding on an axe-disabled state is rejected; a keyboard finding there is valid', () => {
  const m = axeDisabledManifest();
  const sha = sha256Of(m);
  const keyboard = withoutModalOpenAxeCheck(example('valid-keyboard-failure'));
  keyboard.manifest.sha256 = sha;
  modalOpen(keyboard).checks[0].status = 'FAILED';
  keyboard.findings.push({
    findingType: 'KEYBOARD_SCENARIO', componentId: 'confirmation-modal', stateId: 'modal-open', scenarioId: 'modal-focus-contained',
    targetMapping: 'DECLARED', stableTargetId: 'modal-trigger', occurrence: 1, impact: 'unknown',
    message: 'Focus escaped the dialog.', expected: 'Tab keeps focus inside the dialog.', observed: 'Tab moved focus to outside-dialog.',
    evidenceRefs: [],
  });
  assert.deepEqual(validateScanResult(keyboard, m, sha), { valid: true, errors: [] });

  const axe = withoutModalOpenAxeCheck(example('valid-keyboard-failure'));
  axe.manifest.sha256 = sha;
  axe.findings.push({
    findingType: 'AXE_RULE', componentId: 'confirmation-modal', stateId: 'modal-open', ruleId: 'aria-dialog-name',
    targetMapping: 'DECLARED', stableTargetId: 'modal-trigger', occurrence: 1, impact: 'serious',
    message: 'Dialog must have an accessible name.', selector: '[data-testid="modal-trigger"]', evidenceRefs: [],
  });
  const r = validateScanResult(axe, m, sha);
  assert.deepEqual(codes(r), ['FINDING_AXE_DISABLED']);
  assert.equal(r.errors[0].path, `/findings/${axe.findings.length - 1}`);
});

test('checks must be declared for their state', () => {
  const m = axeDisabledManifest();
  const sha = sha256Of(m);
  const axe = example('valid-clean-base');
  axe.manifest.sha256 = sha;
  const r = validateScanResult(axe, m, sha);
  assert.deepEqual(codes(r), ['CHECK_UNDECLARED']);
  assert.equal(r.errors[0].path, `/targets/${axe.targets.indexOf(modalOpen(axe))}/checks/0`);

  const scenario = example('valid-clean-base');
  target(scenario, 'email-field', 'default').checks.push({ checkType: 'KEYBOARD_SCENARIO', scenarioId: 'tooltip-keyboard-open', status: 'PASSED' });
  assert.deepEqual(codes(check(scenario)), ['CHECK_UNDECLARED']);
});

test('a check type and scenario may appear only once per target', () => {
  const scan = example('valid-clean-base');
  const t = target(scan, 'payment-button', 'default');
  t.checks.push({ ...t.checks[1] });
  const r = check(scan);
  assert.deepEqual(codes(r), ['CHECK_DUPLICATE']);
  assert.equal(r.errors[0].path, '/targets/0/checks/2');
});

test('a PASSED check with a matching finding is a mismatch', () => {
  const scan = example('valid-button-regression');
  target(scan, 'payment-button', 'default').checks[0].status = 'PASSED';
  const r = check(scan);
  assert.deepEqual(codes(r), ['CHECK_FINDING_MISMATCH']);
  assert.equal(r.errors[0].path, '/targets/0/checks/0/status');
});

test('a finding without a FAILED check is a mismatch', () => {
  const scan = example('valid-keyboard-failure');
  const t = target(scan, 'help-tooltip', 'tooltip-open');
  t.checks = t.checks.filter((c: any) => c.checkType === 'AXE');
  const r = check(scan);
  assert.deepEqual(codes(r).sort(), ['CHECK_FINDING_MISMATCH', 'CHECK_MISSING']);
  assert.equal(r.errors.find(e => e.code === 'CHECK_FINDING_MISMATCH')!.path, '/findings/1');
});

test('a non-COMPLETED target may have partial checks, including ERROR and NOT_RUN', () => {
  const scan = example('valid-incomplete-missing-target');
  target(scan, 'payment-button', 'default').checks = [
    { checkType: 'AXE', status: 'NOT_RUN', error: { code: 'TARGET_MISSING', message: 'Skipped because the target is missing.' } },
  ];
  assert.deepEqual(check(scan), { valid: true, errors: [] });
});

test('schema requires error on ERROR checks and forbids it on PASSED checks', () => {
  const withError = example('valid-clean-base');
  withError.targets[1].checks[0].error = { code: 'UNEXPECTED_ERROR', message: 'An error on a passed check.' };
  const r1 = check(withError);
  assert.equal(r1.valid, false);
  assert.ok(r1.errors.every(e => e.layer === 'schema'));
  assert.ok(r1.errors.some(e => e.path === '/targets/1/checks/0/error' && e.keyword === 'false schema'), JSON.stringify(r1.errors));

  const withoutError = example('valid-clean-base');
  withoutError.targets[1].checks[0].status = 'ERROR';
  const r2 = check(withoutError);
  assert.equal(r2.valid, false);
  assert.ok(r2.errors.every(e => e.layer === 'schema'));
  assert.ok(r2.errors.some(e => e.path === '/targets/1/checks/0' && e.keyword === 'required' && e.params?.missingProperty === 'error'),
    JSON.stringify(r2.errors));
});

test('a 1.0.0 scan result is rejected at the schema layer', () => {
  const scan = example('valid-clean-base');
  scan.schemaVersion = '1.0.0';
  for (const t of scan.targets) delete t.checks;
  const r = check(scan);
  assert.equal(r.valid, false);
  assert.ok(r.errors.every(e => e.layer === 'schema'));
  assert.ok(r.errors.some(e => e.path === '/schemaVersion' && e.keyword === 'const'), JSON.stringify(r.errors));
});
