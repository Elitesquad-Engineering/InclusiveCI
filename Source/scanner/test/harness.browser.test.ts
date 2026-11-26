// Real Chromium against the production harness built by src/build.ts from the current HEAD commit.
// Runs `npm ci` for the harness from a fresh npm cache (network access to the npm registry is required).
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildCandidate } from '../src/build.ts';
import type { CandidateBuild } from '../src/build.ts';
import { launchBrowser, newCheckPage, withBrowser } from '../src/browser.ts';
import type { LaunchedBrowser } from '../src/browser.ts';
import { DEFAULT_TIMEOUTS } from '../src/config.ts';
import { loadTrustedManifest, manifestStates } from '../src/manifest.ts';
import { preparePage, stateUrl } from '../src/prepare.ts';
import type { PrepareOutcome } from '../src/prepare.ts';
import { findRepositoryRoot, gitEnv } from '../src/provenance.ts';
import { startStaticServer } from '../src/server.ts';
import type { StaticServer } from '../src/server.ts';

const { manifest, sha256 } = loadTrustedManifest();
const repoRoot = findRepositoryRoot();
const headSha = execFileSync('git', ['rev-parse', '--verify', 'HEAD^{commit}'], { cwd: repoRoot, encoding: 'utf8', env: gitEnv() }).trim();
const fixturePages = fileURLToPath(new URL('./fixtures/pages/', import.meta.url));
const component = (id: string) => manifest.components.find(c => c.componentId === id)!;

let build: CandidateBuild;
let harness: StaticServer;
let fixtures: StaticServer;
let launched: LaunchedBrowser;

before(async () => {
  const started = Date.now();
  build = await buildCandidate({ repoRoot, commitSha: headSha, applicationPath: manifest.application.path });
  console.log(`build: ${((Date.now() - started) / 1000).toFixed(1)} s`);
  harness = await startStaticServer(build.distDir);
  fixtures = await startStaticServer(fixturePages);
  launched = await launchBrowser(manifest.environment);
});

after(async () => {
  await launched?.close();
  await harness?.close();
  await fixtures?.close();
  if (build !== undefined) {
    const workDir = dirname(build.exportRoot);
    await build.cleanup();
    assert.equal(existsSync(workDir), false, 'build work directory removed');
  }
});

async function prepare(baseUrl: string, route: string, componentId: string, timeouts = DEFAULT_TIMEOUTS): Promise<PrepareOutcome> {
  const checkPage = await newCheckPage(launched);
  try {
    return await preparePage(checkPage, {
      url: stateUrl(baseUrl, route),
      readinessSelector: manifest.application.readinessSelector,
      componentId,
      stableTargets: component(componentId).stableTargets,
      timeouts,
    });
  } finally {
    await checkPage.close();
  }
}

describe('build from HEAD', () => {
  test('ran npm ci and npm run build in <tmp>/<application.path>; nothing at the export root', () => {
    const expected = join(build.exportRoot, ...manifest.application.path.split('/'));
    assert.equal(build.appDir, expected);
    for (const c of build.commands) assert.equal(c.cwd, expected);
    assert.ok(existsSync(join(expected, 'dist', 'index.html')));
    assert.ok(existsSync(join(expected, 'node_modules')), 'npm ci installed into the application directory');
    assert.deepEqual(readdirSync(build.exportRoot), ['Source']);
    assert.equal(existsSync(join(build.exportRoot, 'package.json')), false);
    assert.equal(existsSync(join(build.exportRoot, 'node_modules')), false);
    assert.equal(build.commitSha, headSha);
    assert.equal(build.treeId, execFileSync('git', ['rev-parse', `${headSha}:${manifest.application.path}`],
      { cwd: repoRoot, encoding: 'utf8', env: gitEnv() }).trim());
    console.log(`recorded: commit=${build.commitSha} treeId=${build.treeId} distTreeHash=${build.distTreeHash}`);
    console.log(`recorded: commands=${JSON.stringify(build.commands.map(c => ({ argv: c.argv, cwd: `<tmp>/${c.relativeCwd}` })))}`);
    console.log(`recorded: manifestSha256=${sha256} server=${harness.host}:${harness.port} browser=${launched.version}`);
  });
  test('servers bind only to 127.0.0.1', () => {
    assert.equal(harness.host, '127.0.0.1');
    assert.equal(fixtures.host, '127.0.0.1');
    assert.match(launched.version, /^\d+\.\d+\.\d+\.\d+$/);
  });
});

describe('page preparation against the real harness', () => {
  test('every route state reaches readiness and passes the presence check', async () => {
    const states = manifestStates(manifest);
    assert.equal(states.length, 7);
    for (const { component: c, state } of states) {
      assert.deepEqual(await prepare(harness.url, state.route, c.componentId), { ok: true }, `${c.componentId}/${state.stateId}`);
    }
  });
  test('/?fixture=missing-target: payment-button/default is TARGET_MISSING; other components are ready and present', async () => {
    const missing = await prepare(harness.url, '/?fixture=missing-target', 'payment-button');
    assert.equal(missing.ok, false);
    assert.equal(missing.ok === false && missing.code, 'TARGET_MISSING');
    assert.deepEqual(missing.ok === false && missing.missingTargets, ['payment-button']);
    for (const id of ['email-field', 'help-tooltip', 'confirmation-modal']) {
      assert.deepEqual(await prepare(harness.url, '/?fixture=missing-target', id), { ok: true }, id);
    }
  });
  test('a page that never sets the readiness attribute gives READINESS_TIMEOUT', async () => {
    const outcome = await prepare(fixtures.url, '/never-ready/index.html', 'payment-button', { ...DEFAULT_TIMEOUTS, readinessMs: 1_500 });
    assert.equal(outcome.ok === false && outcome.code, 'READINESS_TIMEOUT');
  });
  test('a ready page missing a declared stable target gives TARGET_MISSING naming it', async () => {
    const outcome = await prepare(fixtures.url, '/missing-stable-target/index.html', 'payment-button');
    assert.equal(outcome.ok === false && outcome.code, 'TARGET_MISSING');
    assert.deepEqual(outcome.ok === false && outcome.missingTargets, ['payment-status']);
  });
  test('an unreachable base URL gives NAVIGATION_FAILED', async () => {
    const closed = await startStaticServer(fixturePages);
    const url = closed.url;
    await closed.close();
    const outcome = await prepare(url, '/', 'payment-button');
    assert.equal(outcome.ok === false && outcome.code, 'NAVIGATION_FAILED');
    assert.match(outcome.ok === false ? outcome.message : '', /ERR_CONNECTION_REFUSED/);
  });
  test('an HTTP error response gives NAVIGATION_FAILED', async () => {
    const outcome = await prepare(harness.url, '/does-not-exist.html', 'payment-button');
    assert.equal(outcome.ok === false && outcome.code, 'NAVIGATION_FAILED');
  });
  test('a page closed before preparation is PAGE_CRASHED, not a target result', async () => {
    const checkPage = await newCheckPage(launched);
    await checkPage.page.close();
    const outcome = await preparePage(checkPage, {
      url: harness.url, readinessSelector: manifest.application.readinessSelector, componentId: 'payment-button',
      stableTargets: component('payment-button').stableTargets, timeouts: DEFAULT_TIMEOUTS,
    });
    await checkPage.close();
    assert.equal(outcome.ok === false && outcome.code, 'PAGE_CRASHED');
    assert.equal(checkPage.health(), 'closed');
  });
});

describe('resource cleanup', () => {
  test('withBrowser closes the browser when the callback throws', async () => {
    let captured: LaunchedBrowser | undefined;
    await assert.rejects(withBrowser(manifest.environment, async b => {
      captured = b;
      throw new Error('boom');
    }), /boom/);
    assert.equal(captured?.browser.isConnected(), false);
  });
  test('the served dist tree is unchanged after the scan', () => {
    const { before: b, after: a } = build.verifyDistUnchanged();
    assert.equal(a, b);
  });
});
