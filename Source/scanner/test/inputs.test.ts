// Trusted inputs, execution modes, provenance, configuration hash, and registry completeness. No browser is launched.
// Uses temporary directories and git repositories created here; never the real repository state.
import { after, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createHash } from 'node:crypto';
import { ConfigurationError } from '../src/errors.ts';
import { TRUSTED_MANIFEST_PATH, loadTrustedManifest, manifestStates } from '../src/manifest.ts';
import type { Manifest } from '../src/manifest.ts';
import { loadRunContext, parseRunContext, sideCommitSha } from '../src/context.ts';
import { resolveMode } from '../src/mode.ts';
import type { AppInput } from '../src/mode.ts';
import {
  detectExecutableOverride, inspectTrustedTree, measureStaticToolchain, resolveAxeCoreVersion, scannerPackageVersion,
} from '../src/provenance.ts';
import { buildEffectiveConfiguration, canonicalJson, configurationHash, DEFAULT_TIMEOUTS } from '../src/config.ts';
import { assertRegistriesComplete, stateKey } from '../src/registry.ts';
import type { KeyboardScenario, Registries, StatePreparation } from '../src/registry.ts';

const REAL_SHA256 = '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac';
const BASE_SHA = 'a'.repeat(40);
const HEAD_SHA = 'b'.repeat(40);

const tempRoot = mkdtempSync(join(tmpdir(), 'inclusiveci-scanner-inputs-'));
after(() => rmSync(tempRoot, { recursive: true, force: true }));
let counter = 0;
function tempDir(): string {
  const dir = join(tempRoot, String(counter++));
  mkdirSync(dir, { recursive: true });
  return dir;
}

function rejectsWith(fn: () => unknown, code: string): void {
  assert.throws(fn, (error: unknown) => {
    assert.ok(error instanceof ConfigurationError, `expected ConfigurationError, got ${String(error)}`);
    assert.equal(error.code, code, error.message);
    return true;
  });
}

const realBytes = readFileSync(TRUSTED_MANIFEST_PATH);
function manifestCopy(mutate?: (m: Manifest) => void): string {
  const path = join(tempDir(), 'target-manifest.json');
  if (mutate === undefined) {
    writeFileSync(path, realBytes);
  } else {
    const m = JSON.parse(realBytes.toString('utf8')) as Manifest;
    mutate(m);
    writeFileSync(path, JSON.stringify(m, null, 2));
  }
  return path;
}

function fullRegistries(manifest: Readonly<Manifest>): { preparations: Map<string, StatePreparation>; scenarios: Map<string, KeyboardScenario> } {
  const preparations = new Map<string, StatePreparation>();
  const scenarios = new Map<string, KeyboardScenario>();
  for (const { component, state } of manifestStates(manifest)) {
    preparations.set(stateKey(component.componentId, state.stateId), {
      componentId: component.componentId, stateId: state.stateId, description: 'test no-op',
      prepare: async () => ({ reached: true }),
    });
    for (const s of state.keyboardScenarios) {
      scenarios.set(s.scenarioId, { scenarioId: s.scenarioId, description: 'test no-op', run: async () => ({ status: 'passed' }) });
    }
  }
  return { preparations, scenarios };
}

function validContext(side: 'BASE' | 'HEAD' = 'HEAD'): Record<string, unknown> {
  return {
    runId: '00000000-0000-4000-8000-000000000001',
    attempt: 1,
    repository: { id: 1, fullName: 'example-owner/example-repo' },
    pullRequestNumber: 1,
    side,
    comparison: { baseSelection: 'TARGET_BRANCH_TIP', baseSha: BASE_SHA, headSha: HEAD_SHA },
  };
}

describe('trusted manifest', () => {
  test('the fixed trusted manifest loads, validates, and has the expected sha256', () => {
    const loaded = loadTrustedManifest({ expectedSha256: REAL_SHA256 });
    assert.equal(loaded.sha256, REAL_SHA256);
    assert.equal(loaded.manifest.manifestId, 'component-harness');
    assert.ok(Object.isFrozen(loaded.manifest.components[0]));
  });

  test('a tampered copy fails --expect-manifest-sha256', () => {
    const path = manifestCopy(m => { m.manifestVersion = '1.0.1'; });
    assert.notEqual(loadTrustedManifest({ path }).sha256, REAL_SHA256); // still a valid manifest
    rejectsWith(() => loadTrustedManifest({ path, expectedSha256: REAL_SHA256 }), 'MANIFEST_SHA256_MISMATCH');
  });

  test('a malformed expected sha256 is rejected', () => {
    rejectsWith(() => loadTrustedManifest({ expectedSha256: REAL_SHA256.toUpperCase() }), 'INVALID_EXPECTED_MANIFEST_SHA256');
  });

  test('an invalid manifest aborts', () => {
    rejectsWith(() => loadTrustedManifest({ path: manifestCopy(m => { (m as unknown as Record<string, unknown>).extra = 1; }) }), 'MANIFEST_INVALID');
    const notJson = join(tempDir(), 'target-manifest.json');
    writeFileSync(notJson, '{ not json');
    rejectsWith(() => loadTrustedManifest({ path: notJson }), 'MANIFEST_UNPARSABLE');
    rejectsWith(() => loadTrustedManifest({ path: join(tempDir(), 'missing.json') }), 'MANIFEST_UNREADABLE');
  });

  test('changing the manifest file after it is loaded does not change the loaded hash or contents', () => {
    const path = manifestCopy();
    const loaded = loadTrustedManifest({ path });
    const before = JSON.stringify(loaded.manifest);
    const m = JSON.parse(realBytes.toString('utf8')) as Manifest;
    m.environment.viewport.width = 640;
    writeFileSync(path, JSON.stringify(m));
    assert.notEqual(createHash('sha256').update(readFileSync(path)).digest('hex'), REAL_SHA256);
    assert.equal(loaded.sha256, REAL_SHA256);
    assert.equal(JSON.stringify(loaded.manifest), before);
    assert.equal(loaded.manifest.environment.viewport.width, 1280);
  });
});

describe('run context', () => {
  test('a valid context loads from a file and yields the side SHA', () => {
    const path = join(tempDir(), 'context.json');
    writeFileSync(path, JSON.stringify(validContext('BASE')));
    const context = loadRunContext(path);
    assert.equal(context.side, 'BASE');
    assert.equal(sideCommitSha(context), BASE_SHA);
    assert.equal(sideCommitSha(parseRunContext(validContext('HEAD'))), HEAD_SHA);
  });

  const cases: Array<[string, (c: Record<string, any>) => void]> = [
    ['missing runId', c => { delete c.runId; }],
    ['non-UUID runId', c => { c.runId = 'run-1'; }],
    ['attempt 0', c => { c.attempt = 0; }],
    ['string attempt', c => { c.attempt = '1'; }],
    ['missing repository', c => { delete c.repository; }],
    ['repository id 0', c => { c.repository.id = 0; }],
    ['malformed fullName', c => { c.repository.fullName = 'no-slash'; }],
    ['missing pullRequestNumber', c => { delete c.pullRequestNumber; }],
    ['lowercase side', c => { c.side = 'head'; }],
    ['missing comparison', c => { delete c.comparison; }],
    ['missing baseSelection', c => { delete c.comparison.baseSelection; }],
    ['short headSha', c => { c.comparison.headSha = 'abc123'; }],
    ['uppercase baseSha', c => { c.comparison.baseSha = 'A'.repeat(40); }],
    ['unknown top-level field', c => { c.commitSha = HEAD_SHA; }],
  ];
  for (const [name, mutate] of cases) {
    test(`context aborts on ${name}`, () => {
      const c = structuredClone(validContext()) as Record<string, any>;
      mutate(c);
      rejectsWith(() => parseRunContext(c), 'CONTEXT_INVALID');
    });
  }

  test('an unparsable or missing context file aborts', () => {
    const path = join(tempDir(), 'context.json');
    writeFileSync(path, '{');
    rejectsWith(() => loadRunContext(path), 'CONTEXT_UNPARSABLE');
    rejectsWith(() => loadRunContext(join(tempDir(), 'none.json')), 'CONTEXT_UNREADABLE');
  });
});

describe('execution modes and trusted tree', () => {
  const gitArgs = ['-c', 'user.name=InclusiveCI Test', '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false'];
  function makeRepo(): string {
    const repo = tempDir();
    execFileSync('git', ['init', '-q'], { cwd: repo });
    for (const p of ['Source/scanner', 'Source/contracts', 'Source/other']) mkdirSync(join(repo, p), { recursive: true });
    writeFileSync(join(repo, 'Source/scanner/a.ts'), 'a\n');
    writeFileSync(join(repo, 'Source/contracts/b.json'), '{}\n');
    writeFileSync(join(repo, 'Source/other/c.txt'), 'c\n');
    writeFileSync(join(repo, '.gitignore'), 'out/\n');
    execFileSync('git', ['add', '.'], { cwd: repo });
    execFileSync('git', [...gitArgs, 'commit', '-q', '-m', 'init'], { cwd: repo });
    return repo;
  }

  test('trusted tree is clean after commit and records HEAD', () => {
    const repo = makeRepo();
    const state = inspectTrustedTree(repo);
    const head = execFileSync('git', ['rev-parse', 'HEAD'], { cwd: repo, encoding: 'utf8' }).trim();
    assert.deepEqual(state, { revision: head, clean: true, problems: [] });
    writeFileSync(join(repo, 'Source/other/c.txt'), 'changed\n');
    mkdirSync(join(repo, 'Source/scanner/out'));
    writeFileSync(join(repo, 'Source/scanner/out/x.json'), '{}');
    assert.equal(inspectTrustedTree(repo).clean, true, 'changes outside trusted paths and ignored files do not count');
  });

  test('modified, untracked, and staged trusted files make the tree dirty', () => {
    const modified = makeRepo();
    writeFileSync(join(modified, 'Source/contracts/b.json'), '{"x":1}\n');
    assert.equal(inspectTrustedTree(modified).clean, false);
    const untracked = makeRepo();
    writeFileSync(join(untracked, 'Source/scanner/new.ts'), 'n\n');
    assert.equal(inspectTrustedTree(untracked).clean, false);
    const staged = makeRepo();
    writeFileSync(join(staged, 'Source/scanner/a.ts'), 'staged\n');
    execFileSync('git', ['add', 'Source/scanner/a.ts'], { cwd: staged });
    assert.equal(inspectTrustedTree(staged).clean, false);
  });

  // Ignore configuration must not hide trusted source. Each case adds a scanner source file hidden by an ignore rule.
  function hiddenSource(repo: string): string {
    mkdirSync(join(repo, 'Source/scanner/src'), { recursive: true });
    writeFileSync(join(repo, 'Source/scanner/src/hidden.ts'), 'export const injected = 1;\n');
    return 'Source/scanner/src/hidden.ts';
  }
  function assertCanonicalRejects(repo: string, ...expectedPaths: string[]): void {
    const state = inspectTrustedTree(repo);
    assert.equal(state.clean, false);
    for (const p of expectedPaths) assert.ok(state.problems.some(x => x.endsWith(`: ${p}`)), `${p} not in ${state.problems.join(' | ')}`);
    assert.throws(() => resolveMode({ ...clean, trustedTreeClean: state.clean, trustedTreeProblems: state.problems, diagnostic: false }),
      (error: unknown) => {
        assert.ok(error instanceof ConfigurationError);
        assert.equal(error.code, 'CANONICAL_PRECONDITION_FAILED');
        for (const p of expectedPaths) assert.ok(error.message.includes(p), `error does not name ${p}`);
        return true;
      });
  }

  test('(a) a root .gitignore change hiding a new scanner source file is rejected in canonical mode', () => {
    const repo = makeRepo();
    const hidden = hiddenSource(repo);
    writeFileSync(join(repo, '.gitignore'), 'out/\nSource/scanner/src/hidden.ts\n');
    assert.equal(execFileSync('git', ['status', '--porcelain', '--', 'Source/scanner'], { cwd: repo, encoding: 'utf8' }), '',
      'precondition: plain git status hides the file');
    assertCanonicalRejects(repo, '.gitignore', hidden);
    // Even once the ignore rule is committed (root .gitignore clean), the hidden file is still found.
    execFileSync('git', ['add', '.gitignore'], { cwd: repo });
    execFileSync('git', [...gitArgs, 'commit', '-q', '-m', 'ignore'], { cwd: repo });
    assertCanonicalRejects(repo, hidden);
  });

  test('(b) .git/info/exclude or core.excludesFile hiding a scanner source file is rejected', () => {
    const viaExclude = makeRepo();
    const hidden = hiddenSource(viaExclude);
    writeFileSync(join(viaExclude, '.git/info/exclude'), 'hidden.ts\n');
    assertCanonicalRejects(viaExclude, hidden);
    const viaConfig = makeRepo();
    hiddenSource(viaConfig);
    const excludesFile = join(tempDir(), 'global-ignore');
    writeFileSync(excludesFile, '*.ts\n');
    execFileSync('git', ['config', 'core.excludesFile', excludesFile], { cwd: viaConfig });
    assertCanonicalRejects(viaConfig, hidden);
  });

  test('(c) a nested .gitignore inside Source/scanner hiding a source file is rejected', () => {
    const repo = makeRepo();
    const hidden = hiddenSource(repo);
    writeFileSync(join(repo, 'Source/scanner/.gitignore'), '.gitignore\nsrc/hidden.ts\n');
    assertCanonicalRejects(repo, 'Source/scanner/.gitignore', hidden);
  });

  test('(d) allowlisted generated directories do not make the tree dirty; look-alikes elsewhere do', () => {
    const repo = makeRepo();
    writeFileSync(join(repo, '.git/info/exclude'), 'node_modules/\n');
    for (const dir of ['Source/scanner/node_modules/pkg', 'Source/scanner/out', 'Source/contracts/node_modules/ajv']) {
      mkdirSync(join(repo, dir), { recursive: true });
      writeFileSync(join(repo, dir, 'index.js'), 'x\n');
    }
    assert.deepEqual(inspectTrustedTree(repo).problems, []);
    mkdirSync(join(repo, 'Source/scanner/src/node_modules'), { recursive: true });
    writeFileSync(join(repo, 'Source/scanner/src/node_modules/x.ts'), 'x\n');
    mkdirSync(join(repo, 'Source/contracts/out'));
    writeFileSync(join(repo, 'Source/contracts/out/y.json'), '{}\n');
    assertCanonicalRejects(repo, 'Source/scanner/src/node_modules/x.ts', 'Source/contracts/out/y.json');
  });

  test('(e) diagnostic mode still allows a dirty (ignore-hidden) tree and records mode diagnostic', () => {
    const repo = makeRepo();
    hiddenSource(repo);
    writeFileSync(join(repo, '.git/info/exclude'), 'hidden.ts\n');
    const state = inspectTrustedTree(repo);
    const d = resolveMode({ ...clean, trustedTreeClean: state.clean, trustedTreeProblems: state.problems, diagnostic: true });
    assert.equal(d.mode, 'diagnostic');
    assert.equal(d.resultFileName, 'diagnostic-scan-result.json');
    assert.equal(d.relaxed.length, 1);
    assert.ok(d.relaxed[0]?.includes('Source/scanner/src/hidden.ts'));
  });

  test('assume-unchanged and skip-worktree flags hiding a trusted modification are rejected', () => {
    for (const flag of ['--assume-unchanged', '--skip-worktree']) {
      const repo = makeRepo();
      writeFileSync(join(repo, 'Source/scanner/a.ts'), 'tampered\n');
      execFileSync('git', ['update-index', flag, 'Source/scanner/a.ts'], { cwd: repo });
      assert.equal(execFileSync('git', ['status', '--porcelain'], { cwd: repo, encoding: 'utf8' }), '', 'precondition: status hides it');
      assertCanonicalRejects(repo, 'Source/scanner/a.ts');
    }
  });

  test('a repository without commits is a configuration error', () => {
    const repo = tempDir();
    execFileSync('git', ['init', '-q'], { cwd: repo });
    rejectsWith(() => inspectTrustedTree(repo), 'GIT_FAILED');
  });

  test('executable override detection reads the environment', () => {
    assert.equal(detectExecutableOverride({}), false);
    assert.equal(detectExecutableOverride({ PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH: '' }), false);
    assert.equal(detectExecutableOverride({ PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH: '/x/chrome' }), true);
  });

  const clean: { trustedTreeClean: boolean; executableOverride: boolean; appInput: AppInput } =
    { trustedTreeClean: true, executableOverride: false, appInput: { kind: 'scanner-build' } };

  test('canonical mode with all preconditions met', () => {
    const repo = makeRepo();
    const decision = resolveMode({ ...clean, diagnostic: false, trustedTreeClean: inspectTrustedTree(repo).clean });
    assert.deepEqual(decision, { mode: 'canonical', canonical: true, resultFileName: 'scan-result.json', relaxed: [] });
  });

  test('canonical mode aborts on a dirty trusted tree; diagnostic allows it', () => {
    const repo = makeRepo();
    writeFileSync(join(repo, 'Source/scanner/a.ts'), 'dirty\n');
    const trustedTreeClean = inspectTrustedTree(repo).clean;
    rejectsWith(() => resolveMode({ ...clean, trustedTreeClean, diagnostic: false }), 'CANONICAL_PRECONDITION_FAILED');
    const d = resolveMode({ ...clean, trustedTreeClean, diagnostic: true });
    assert.equal(d.mode, 'diagnostic');
    assert.equal(d.canonical, false);
    assert.equal(d.resultFileName, 'diagnostic-scan-result.json');
    assert.equal(d.relaxed.length, 1);
  });

  const nonCanonical: Array<[string, Partial<typeof clean>]> = [
    ['an executable override', { executableOverride: detectExecutableOverride({ PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH: '/x/chrome' }) }],
    ['--app-dist', { appInput: { kind: 'app-dist', dir: '/tmp/dist' } }],
    ['--base-url', { appInput: { kind: 'base-url', url: 'http://127.0.0.1:1' } }],
  ];
  for (const [name, change] of nonCanonical) {
    test(`canonical mode aborts on ${name}; diagnostic allows it and records mode diagnostic`, () => {
      rejectsWith(() => resolveMode({ ...clean, ...change, diagnostic: false }), 'CANONICAL_PRECONDITION_FAILED');
      const d = resolveMode({ ...clean, ...change, diagnostic: true });
      assert.equal(d.mode, 'diagnostic');
      assert.equal(d.resultFileName, 'diagnostic-scan-result.json');
      assert.equal(d.relaxed.length, 1);
    });
  }

  test('diagnostic with all canonical preconditions met is still recorded as diagnostic', () => {
    assert.deepEqual(resolveMode({ ...clean, diagnostic: true }),
      { mode: 'diagnostic', canonical: false, resultFileName: 'diagnostic-scan-result.json', relaxed: [] });
  });
});

describe('measured toolchain', () => {
  test('static toolchain is measured from the installed scanner packages', () => {
    const t = measureStaticToolchain(undefined, {});
    assert.equal(t.node, process.versions.node);
    assert.equal(t.playwright, '1.65.1');
    assert.equal(t.installedAxeCore, '4.14.1');
    assert.match(t.lockfileSha256, /^[0-9a-f]{64}$/);
    assert.match(t.npm, /^\d+\.\d+\.\d+/);
    assert.equal(t.executableOverride, false);
  });

  test('axe version comes from testEngine, must be consistent, and falls back to the installed package', () => {
    assert.deepEqual(resolveAxeCoreVersion(['4.14.1', '4.14.1'], '4.14.1'), { version: '4.14.1', source: 'testEngine' });
    assert.deepEqual(resolveAxeCoreVersion([], '4.14.1'), { version: '4.14.1', source: 'installed-package' });
    rejectsWith(() => resolveAxeCoreVersion(['4.14.1', '4.14.0'], '4.14.1'), 'AXE_VERSION_MISMATCH');
    rejectsWith(() => resolveAxeCoreVersion(['4.14.0'], '4.14.1'), 'AXE_VERSION_MISMATCH');
  });
});

describe('configuration hash', () => {
  const loaded = loadTrustedManifest();
  const registries = fullRegistries(loaded.manifest);
  const scannerVersion = scannerPackageVersion();
  function hashFor(manifest: Readonly<Manifest>, sha: string, reg: Registries = registries, timeouts = DEFAULT_TIMEOUTS): string {
    return configurationHash(buildEffectiveConfiguration({ scannerVersion, manifest, manifestSha256: sha, registries: reg, timeouts }));
  }

  test('identical across two runs and across BASE and HEAD contexts', () => {
    const base = parseRunContext(validContext('BASE'));
    const head = parseRunContext(validContext('HEAD'));
    assert.notEqual(sideCommitSha(base), sideCommitSha(head));
    // The configuration takes no run context, revision, mode, or timestamp input; BASE and HEAD runs build it identically.
    const first = hashFor(loaded.manifest, loaded.sha256);
    const second = hashFor(loadTrustedManifest().manifest, loadTrustedManifest().sha256, fullRegistries(loaded.manifest));
    assert.match(first, /^[0-9a-f]{64}$/);
    assert.equal(first, second);
  });

  test('changes when the viewport or a timeout changes', () => {
    const baseline = hashFor(loaded.manifest, loaded.sha256);
    const path = manifestCopy(m => { m.environment.viewport.width = 1024; });
    const narrow = loadTrustedManifest({ path });
    assert.notEqual(hashFor(narrow.manifest, narrow.sha256), baseline);
    assert.notEqual(hashFor(narrow.manifest, loaded.sha256), baseline, 'viewport alone changes the hash');
    assert.notEqual(hashFor(loaded.manifest, loaded.sha256, registries, { ...DEFAULT_TIMEOUTS, readinessMs: DEFAULT_TIMEOUTS.readinessMs + 1 }), baseline);
  });

  test('canonical JSON sorts keys recursively and rejects non-JSON values', () => {
    assert.equal(canonicalJson({ b: 1, a: { d: [2, { z: 0, y: null }], c: 'x' } }), '{"a":{"c":"x","d":[2,{"y":null,"z":0}]},"b":1}');
    assert.throws(() => canonicalJson({ a: undefined }), TypeError);
    assert.throws(() => canonicalJson(Number.NaN), TypeError);
  });
});

describe('registry completeness (fail closed)', () => {
  const loaded = loadTrustedManifest();

  test('complete registries for the real manifest pass', () => {
    assert.doesNotThrow(() => assertRegistriesComplete(loaded.manifest, fullRegistries(loaded.manifest)));
  });

  test('a manifest state without a preparation action is a configuration error', () => {
    const reg = fullRegistries(loaded.manifest);
    reg.preparations.delete(stateKey('help-tooltip', 'tooltip-open'));
    rejectsWith(() => assertRegistriesComplete(loaded.manifest, reg), 'REGISTRY_INCOMPLETE');
  });

  test('a scenario without an implementation is a configuration error', () => {
    const reg = fullRegistries(loaded.manifest);
    reg.scenarios.delete('modal-focus-contained');
    rejectsWith(() => assertRegistriesComplete(loaded.manifest, reg), 'REGISTRY_INCOMPLETE');
  });

  test('a manifest browser other than chromium is a configuration error', () => {
    const firefox = loadTrustedManifest({ path: manifestCopy(m => { m.environment.browser.name = 'firefox'; }) });
    rejectsWith(() => assertRegistriesComplete(firefox.manifest, fullRegistries(firefox.manifest)), 'REGISTRY_INCOMPLETE');
  });
});
