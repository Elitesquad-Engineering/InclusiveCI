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
  assert.equal(invalidFiles.length, 8);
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
