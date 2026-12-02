// Build inputs, dist tree hash, and the source-to-build binding against temporary git repositories created here.
// The temporary app has no dependencies, so `npm ci` runs offline; no browser is launched.
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { ConfigurationError } from '../src/errors.ts';
import { assertApplicationPath, assertCommitSha, buildCandidate, BuildError, distTreeHash, resolveSource } from '../src/build.ts';

const tempRoot = mkdtempSync(join(tmpdir(), 'inclusiveci-build-test-'));
after(() => rmSync(tempRoot, { recursive: true, force: true }));
let counter = 0;
function tempDir(): string {
  const dir = join(tempRoot, String(counter++));
  mkdirSync(dir, { recursive: true });
  return dir;
}

async function rejectsCode(promise: Promise<unknown> | (() => unknown), code: string): Promise<void> {
  try {
    await (typeof promise === 'function' ? promise() : promise);
  } catch (error) {
    assert.ok(error instanceof ConfigurationError, `expected ConfigurationError, got ${String(error)}`);
    assert.equal(error.code, code, error.message);
    return;
  }
  assert.fail(`expected ${code}`);
}

const APP_PATH = 'apps/demo';
const BUILD_SCRIPT = [
  "const fs = require('node:fs');",
  "fs.mkdirSync('dist', { recursive: true });",
  "fs.copyFileSync('source.txt', 'dist/source.txt');",
  "fs.writeFileSync('dist/index.html', '<!doctype html><title>demo</title>');",
  "fs.writeFileSync('dist/build-info.json', JSON.stringify({ cwd: process.cwd(), env: process.env }));",
].join(' ');

function gitIn(cwd: string, args: string[]): string {
  return execFileSync('git', args, { cwd, encoding: 'utf8', env: { PATH: process.env.PATH ?? '', HOME: cwd } }).trim();
}

/** A repository whose apps/demo builds with a dependency-free script; buildScript overrides `npm run build`. */
function makeRepo(buildScript: string): { repo: string; sha: string } {
  const repo = tempDir();
  const app = join(repo, APP_PATH);
  mkdirSync(app, { recursive: true });
  writeFileSync(join(app, 'package.json'), JSON.stringify({ name: 'demo', version: '1.0.0', private: true, scripts: { build: buildScript } }));
  writeFileSync(join(app, 'package-lock.json'), JSON.stringify({
    name: 'demo', version: '1.0.0', lockfileVersion: 3, requires: true, packages: { '': { name: 'demo', version: '1.0.0' } },
  }));
  writeFileSync(join(app, 'source.txt'), 'committed');
  writeFileSync(join(repo, 'README.md'), 'root file outside application.path');
  gitIn(repo, ['init', '-q']);
  gitIn(repo, ['add', '.']);
  gitIn(repo, ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', 'commit', '-q', '-m', 'init']);
  return { repo, sha: gitIn(repo, ['rev-parse', 'HEAD']) };
}

describe('build inputs', () => {
  let repo: string;
  let sha: string;
  before(() => ({ repo, sha } = makeRepo(`node -e "${BUILD_SCRIPT}"`)));

  test('commit must be a full lowercase 40-hex SHA', async () => {
    for (const bad of ['', 'abc123', 'A'.repeat(40), 'a'.repeat(39), 'a'.repeat(41), `${'a'.repeat(39)}g`, 'HEAD', `-${'a'.repeat(39)}`]) {
      await rejectsCode(() => assertCommitSha(bad), 'INVALID_COMMIT_SHA');
    }
  });
  test('an unknown commit is rejected before extraction', async () => {
    await rejectsCode(() => resolveSource(repo, '0'.repeat(40), APP_PATH), 'COMMIT_NOT_FOUND');
  });
  test('application.path must be relative and normalized', async () => {
    for (const bad of ['', '..', '../x', 'apps/../demo', 'apps/demo/..', '/apps/demo', '/etc', 'apps\\demo', 'apps/de\0mo',
      'apps/', './apps', 'apps//demo', 'apps/./demo', 'C:/apps', 'apps/*', ':(glob)apps', 'apps/de mo']) {
      await rejectsCode(() => assertApplicationPath(bad), 'INVALID_APPLICATION_PATH');
    }
    assertApplicationPath('Source/examples/component-harness');
  });
  test('a path that is not a tree at the commit is rejected', async () => {
    await rejectsCode(() => resolveSource(repo, sha, `${APP_PATH}/package.json`), 'APPLICATION_PATH_NOT_A_TREE');
    await rejectsCode(() => resolveSource(repo, sha, 'apps/missing'), 'APPLICATION_PATH_NOT_A_TREE');
  });
  test('the tree ID is recorded', () => {
    assert.equal(resolveSource(repo, sha, APP_PATH).treeId, gitIn(repo, ['rev-parse', `${sha}:${APP_PATH}`]));
  });
});

describe('dist tree hash', () => {
  function tree(files: Record<string, string>): string {
    const dir = tempDir();
    for (const [rel, content] of Object.entries(files)) {
      mkdirSync(join(dir, rel, '..'), { recursive: true });
      writeFileSync(join(dir, rel), content);
    }
    return dir;
  }
  const files = { 'index.html': '<html></html>', 'assets/a.js': 'a', 'assets/b.css': 'b' };
  test('stable for identical trees', () => {
    assert.equal(distTreeHash(tree(files)), distTreeHash(tree(files)));
    assert.match(distTreeHash(tree(files)), /^[0-9a-f]{64}$/);
  });
  test('changes when one file changes, is renamed, or is added', () => {
    const base = distTreeHash(tree(files));
    assert.notEqual(distTreeHash(tree({ ...files, 'assets/a.js': 'A' })), base);
    assert.notEqual(distTreeHash(tree({ 'index.html': '<html></html>', 'assets/a2.js': 'a', 'assets/b.css': 'b' })), base);
    assert.notEqual(distTreeHash(tree({ ...files, 'extra.txt': '' })), base);
  });
  test('rejects symlinks', async () => {
    const dir = tree(files);
    symlinkSync(join(dir, 'index.html'), join(dir, 'link.html'));
    await rejectsCode(() => distTreeHash(dir), 'DIST_UNSUPPORTED_ENTRY');
  });
});

describe('source-to-build binding', () => {
  const secretVars = ['NPM_TOKEN', 'GITHUB_TOKEN', 'AWS_SECRET_ACCESS_KEY', 'GIT_DIR', 'INCLUSIVECI_TEST_SECRET'];
  before(() => {
    for (const name of secretVars.filter(n => n !== 'GIT_DIR')) process.env[name] = 'must-not-leak';
  });
  after(() => {
    for (const name of secretVars) delete process.env[name];
  });

  test('builds the committed tree at <tmp>/<application.path> with a scrubbed environment, then cleans up', async () => {
    const { repo, sha } = makeRepo(`node -e "${BUILD_SCRIPT}"`);
    writeFileSync(join(repo, APP_PATH, 'source.txt'), 'uncommitted worktree change');
    const parent = tempDir();
    const build = await buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: APP_PATH, tempParent: parent });
    try {
      const expectedApp = join(build.exportRoot, 'apps', 'demo');
      assert.equal(build.appDir, expectedApp);
      assert.deepEqual(build.commands.map(c => c.argv.join(' ')), ['npm ci --no-audit --no-fund', 'npm run build']);
      for (const c of build.commands) {
        assert.equal(c.cwd, expectedApp);
        assert.equal(c.relativeCwd, APP_PATH);
      }
      assert.ok(existsSync(join(expectedApp, 'dist', 'index.html')));
      assert.deepEqual(readdirSync(build.exportRoot), ['apps']);
      assert.equal(existsSync(join(build.exportRoot, 'package.json')), false);
      assert.equal(existsSync(join(build.exportRoot, 'node_modules')), false);
      assert.equal(existsSync(join(build.exportRoot, 'README.md')), false, 'only application.path is exported');
      // The commit is built, not the worktree.
      assert.equal(readFileSync(join(build.distDir, 'source.txt'), 'utf8'), 'committed');
      const info = JSON.parse(readFileSync(join(build.distDir, 'build-info.json'), 'utf8')) as { cwd: string; env: Record<string, string> };
      assert.equal(info.cwd.endsWith(join('export', 'apps', 'demo')), true, info.cwd);
      for (const name of secretVars) assert.equal(info.env[name], undefined, `${name} leaked into the build`);
      assert.equal(Object.keys(info.env).some(k => k.startsWith('GITHUB_') || k.startsWith('AWS_') || k.startsWith('GIT_')), false);
      assert.equal(info.env.CI, '1');
      assert.ok(info.env.HOME?.startsWith(realpathSync(parent)), 'HOME points into the scanner-owned work directory');
      assert.equal(build.treeId, gitIn(repo, ['rev-parse', `${sha}:${APP_PATH}`]));
      assert.equal(build.distTreeHash, distTreeHash(build.distDir));
      assert.deepEqual(build.verifyDistUnchanged(), { before: build.distTreeHash, after: build.distTreeHash });
      writeFileSync(join(build.distDir, 'index.html'), 'tampered');
      await rejectsCode(() => build.verifyDistUnchanged(), 'DIST_MODIFIED');
    } finally {
      await build.cleanup();
    }
    assert.deepEqual(readdirSync(parent), [], 'work directory removed after a successful build');
    await build.cleanup();
  });

  test('a failing build throws BUILD_FAILED and removes the work directory', async () => {
    const { repo, sha } = makeRepo('node -e "process.exit(3)"');
    const parent = tempDir();
    await assert.rejects(buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: APP_PATH, tempParent: parent }),
      (error: unknown) => error instanceof BuildError && error.code === 'BUILD_FAILED' && /exit 3/.test(error.message));
    assert.deepEqual(readdirSync(parent), []);
  });

  test('a build that exceeds its timeout is killed, reported, and cleaned up', async () => {
    const { repo, sha } = makeRepo('node -e "setTimeout(() => {}, 60000)"');
    const parent = tempDir();
    await assert.rejects(buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: APP_PATH, tempParent: parent,
      timeouts: { gitMs: 30_000, installMs: 60_000, buildMs: 1_500 } }),
      (error: unknown) => error instanceof BuildError && error.code === 'BUILD_FAILED' && /timed out/.test(error.message));
    assert.deepEqual(readdirSync(parent), []);
  });

  test('a build without dist/index.html is rejected and cleaned up', async () => {
    const { repo, sha } = makeRepo('node -e "0"');
    const parent = tempDir();
    await rejectsCode(buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: APP_PATH, tempParent: parent }), 'BUILD_OUTPUT_MISSING');
    assert.deepEqual(readdirSync(parent), []);
  });

  test('invalid inputs fail before any work directory is created', async () => {
    const { repo, sha } = makeRepo('node -e "0"');
    const parent = tempDir();
    await rejectsCode(buildCandidate({ repoRoot: repo, commitSha: 'f'.repeat(40), applicationPath: APP_PATH, tempParent: parent }), 'COMMIT_NOT_FOUND');
    await rejectsCode(buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: '../demo', tempParent: parent }), 'INVALID_APPLICATION_PATH');
    await rejectsCode(buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: 'apps/demo/package.json', tempParent: parent }), 'APPLICATION_PATH_NOT_A_TREE');
    await rejectsCode(buildCandidate({ repoRoot: repo, commitSha: sha, applicationPath: APP_PATH, tempParent: join(repo, 'apps') }), 'BUILD_DIR_INSIDE_CHECKOUT');
    assert.deepEqual(readdirSync(parent), []);
  });
});
