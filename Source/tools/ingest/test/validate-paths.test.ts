// Unit tests for the protected-path gate (Requirement 3.5).
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { checkChangedPaths, isProtectedPath, validateChangedPaths } from '../src/validate/paths.ts';
import { FakeGateway } from './support/fake-gateway.ts';
import { PR_NUMBER } from './support/validate-fixtures.ts';

describe('protected paths', () => {
  test('flags protected roots and everything beneath them', () => {
    for (const path of ['.github', '.github/workflows/inclusiveci-scan.yml', 'Source/scanner/src/cli.ts',
      'Source/scanner', 'Source/contracts/package.json', 'Source/contracts']) {
      assert.equal(isProtectedPath(path), true, path);
    }
  });

  test('allows look-alike and unrelated paths', () => {
    for (const path of ['README.md', '.githubx/file', 'Source/scanner-notes.md', 'Source/scannerx/a.ts',
      'Source/backend/pom.xml', 'Source/examples/component-harness/src/main.tsx', 'docs/.github/readme.md',
      'source/scanner/a.ts']) {
      assert.equal(isProtectedPath(path), false, path);
    }
  });

  test('fails closed on malformed paths', () => {
    for (const path of ['', '/Source/scanner/a.ts', 'Source\\scanner\\a.ts', './.github/x', 'a/../.github/x', 'a//b', 'a\0b']) {
      assert.equal(isProtectedPath(path), true, JSON.stringify(path));
    }
  });

  test('checkChangedPaths rejects a list containing any protected path', () => {
    assert.deepEqual(checkChangedPaths(['README.md', 'src/app.ts']), { ok: true, value: 2 });
    assert.deepEqual(checkChangedPaths([]), { ok: true, value: 0 });
    const result = checkChangedPaths(['README.md', 'Source/contracts/schema.json']);
    assert.equal(!result.ok && result.reason, 'PROTECTED_PATH_CHANGED');
  });

  test('validateChangedPaths rejects a rename whose previous path was protected', async () => {
    // The gateway flattens a rename into [filename, previous_filename].
    const gateway = new FakeGateway({ changedFiles: { [PR_NUMBER]: ['docs/moved.ts', 'Source/scanner/src/moved.ts'] } });
    const result = await validateChangedPaths(gateway, PR_NUMBER);
    assert.equal(!result.ok && result.reason, 'PROTECTED_PATH_CHANGED');
  });

  test('validateChangedPaths passes clean changes and maps read failures to PR_INVALID', async () => {
    const ok = await validateChangedPaths(new FakeGateway({ changedFiles: { [PR_NUMBER]: ['src/App.tsx'] } }), PR_NUMBER);
    assert.deepEqual(ok, { ok: true, value: 1 });
    const failed = await validateChangedPaths(new FakeGateway(), PR_NUMBER);
    assert.equal(!failed.ok && failed.reason, 'PR_INVALID');
  });
});
