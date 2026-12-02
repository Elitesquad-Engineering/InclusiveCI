// Static security test for the drafted scan workflow template (Requirements 1.3, 1.4, 1.5, 1.6, plus the
// trigger, identity, and artifact shape from Requirements 1.2, 1.9, and 1.12).
// The YAML is read as text and checked with line-oriented parsing only; no YAML library is used.
import { describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { RUN_ID_NAMESPACE } from '../src/runid.ts';

const TEMPLATE_PATH = fileURLToPath(new URL('../sandbox/inclusiveci-scan.yml', import.meta.url));
const MANIFEST_PATH = fileURLToPath(new URL('../../../contracts/target-manifest.json', import.meta.url));
const TRUSTED_MANIFEST_SHA256 = '80fe7a0103b55f5c482cba8aeda56f9a2911bc68b51646ef7e530db9911af2ac';

const raw = readFileSync(TEMPLATE_PATH, 'utf8');
const lines = raw.split('\n');

const indentOf = (line: string): number => line.length - line.trimStart().length;
const isComment = (line: string): boolean => line.trimStart().startsWith('#');
const isBlank = (line: string): boolean => line.trim() === '';

/** Lines of the YAML document with full-line comments removed (indentation preserved). */
const codeLines = lines.filter((l) => !isComment(l));

/** Body lines (non-blank, non-comment) nested under the top-level key `key:`. */
function topLevelBlock(key: string): string[] {
  const start = codeLines.findIndex((l) => l === `${key}:`);
  assert.notEqual(start, -1, `top-level key ${key}: is missing`);
  const body: string[] = [];
  for (let i = start + 1; i < codeLines.length; i++) {
    const l = codeLines[i]!;
    if (isBlank(l)) continue;
    if (indentOf(l) === 0) break;
    body.push(l);
  }
  return body;
}

interface RunBlock {
  line: number;
  script: string;
}

/** Every `run:` script (inline or block scalar). A bare `run:` mapping (as under `defaults:`) is not a script. */
function runBlocks(): RunBlock[] {
  const blocks: RunBlock[] = [];
  for (let i = 0; i < lines.length; i++) {
    const m = /^(\s*)(?:-\s+)?run:\s*(.*)$/.exec(lines[i]!);
    if (m === null || isComment(lines[i]!)) continue;
    const keyIndent = lines[i]!.indexOf('run:');
    const value = m[2]!.trim();
    if (value === '') continue;
    if (/^[|>][-+]?\d*$/.test(value)) {
      const body: string[] = [];
      let j = i + 1;
      for (; j < lines.length; j++) {
        const l = lines[j]!;
        if (!isBlank(l) && indentOf(l) <= keyIndent) break;
        body.push(l);
      }
      blocks.push({ line: i + 1, script: body.join('\n') });
      i = j - 1;
    } else {
      blocks.push({ line: i + 1, script: value });
    }
  }
  return blocks;
}

/** Steps of the single job, each as its text lines. */
function steps(): string[][] {
  const start = codeLines.findIndex((l) => /^\s+steps:\s*$/.test(l));
  assert.notEqual(start, -1, 'steps: is missing');
  const stepsIndent = indentOf(codeLines[start]!);
  const result: string[][] = [];
  let itemIndent = -1;
  for (let i = start + 1; i < codeLines.length; i++) {
    const l = codeLines[i]!;
    if (isBlank(l)) {
      result.at(-1)?.push(l);
      continue;
    }
    if (indentOf(l) <= stepsIndent) break;
    if (itemIndent === -1 && l.trimStart().startsWith('- ')) itemIndent = indentOf(l);
    if (indentOf(l) === itemIndent && l.trimStart().startsWith('- ')) result.push([l]);
    else result.at(-1)?.push(l);
  }
  return result;
}

const stepNamed = (name: string): string[] => {
  const s = steps().find((st) => st[0]!.trim() === `- name: ${name}`);
  assert.ok(s, `step "${name}" is missing`);
  return s;
};

const usesLines = (): string[] => codeLines.filter((l) => /^\s*(?:-\s+)?uses:/.test(l));

describe('workflow template: trigger', () => {
  test('triggers on pull_request only, types opened/synchronize/reopened, branches main', () => {
    assert.deepEqual(
      topLevelBlock('on').map((l) => l.trimEnd()),
      ['  pull_request:', '    types: [opened, synchronize, reopened]', '    branches: [main]'],
    );
    assert.equal(codeLines.filter((l) => /^on\s*:/.test(l)).length, 1, 'exactly one on: key');
  });

  test('never uses pull_request_target or workflow_run anywhere (including comments)', () => {
    assert.doesNotMatch(raw, /pull_request_target/);
    assert.doesNotMatch(raw, /workflow_run/);
  });
});

describe('workflow template: permissions and credentials', () => {
  test('top-level permissions is exactly contents: read', () => {
    assert.deepEqual(topLevelBlock('permissions').map((l) => l.trim()), ['contents: read']);
  });

  test('no job-level or other permissions block exists', () => {
    const all = codeLines.filter((l) => /^\s*permissions\s*:/.test(l));
    assert.deepEqual(all, ['permissions:']);
    assert.doesNotMatch(raw, /\b(?:write-all|read-all)\b/);
    const writeGrants = codeLines.filter((l) => /^\s*[A-Za-z_-]+:[ \t]*write[ \t]*$/.test(l));
    assert.deepEqual(writeGrants, [], 'no "<scope>: write" grant');
  });

  test('no secrets., environments, or GITHUB_TOKEN references', () => {
    assert.doesNotMatch(raw, /secrets\./);
    assert.doesNotMatch(raw, /secrets\s*\[/);
    assert.doesNotMatch(raw, /GITHUB_TOKEN/);
    assert.doesNotMatch(raw, /github\.token/);
    assert.equal(codeLines.filter((l) => /^\s*environment\s*:/.test(l)).length, 0, 'no environment: key');
  });

  test('every checkout step sets persist-credentials: false', () => {
    const checkouts = steps().filter((s) => s.some((l) => /uses:\s*actions\/checkout@/.test(l)));
    assert.ok(checkouts.length >= 1, 'at least one checkout step');
    for (const s of checkouts) {
      assert.ok(
        s.some((l) => l.trim() === 'persist-credentials: false'),
        `checkout step lacks persist-credentials: false:\n${s.join('\n')}`,
      );
    }
  });
});

describe('workflow template: action pinning', () => {
  const EXPECTED_PINS: Record<string, { sha: string; tag: string }> = {
    'actions/checkout': { sha: '3d3c42e5aac5ba805825da76410c181273ba90b1', tag: 'v7.0.1' },
    'actions/setup-node': { sha: '949feb2413d6458794dcd2491c4babbbce0c15c1', tag: 'v7.1.0' },
    'actions/upload-artifact': { sha: 'cf430e030ddbb5b0abf93d22962f4752f3646cd9', tag: 'v7.0.2' },
  };

  test('every uses: is pinned to a 40-hex SHA with a trailing tag comment', () => {
    const uses = usesLines();
    assert.ok(uses.length >= 1);
    for (const l of uses) {
      const m = /uses:\s*([A-Za-z0-9_.-]+\/[A-Za-z0-9_.\/-]+)@([^\s#]+)\s+#\s*(v\d+\.\d+\.\d+)\s*$/.exec(l);
      assert.ok(m, `uses: line is not "owner/repo@sha # vX.Y.Z": ${l.trim()}`);
      assert.match(m[2]!, /^[0-9a-f]{40}$/, `not pinned to a 40-hex SHA: ${l.trim()}`);
    }
  });

  test('pins match the recorded tag -> SHA table and the header comment', () => {
    for (const l of usesLines()) {
      const m = /uses:\s*(\S+)@([0-9a-f]{40})\s+#\s*(\S+)/.exec(l)!;
      const expected = EXPECTED_PINS[m[1]!];
      assert.ok(expected, `unexpected action ${m[1]}`);
      assert.equal(m[2], expected.sha, `${m[1]} SHA`);
      assert.equal(m[3], expected.tag, `${m[1]} tag`);
    }
    for (const [action, { sha, tag }] of Object.entries(EXPECTED_PINS)) {
      const header = new RegExp(`^#\\s+${action.replace('/', '\\/')}\\s+${tag.replaceAll('.', '\\.')} -> ${sha}$`, 'm');
      assert.match(raw, header, `header comment records ${action} ${tag} -> ${sha}`);
    }
  });
});

describe('workflow template: script injection', () => {
  const blocks = runBlocks();

  test('run: scripts were found', () => {
    assert.ok(blocks.length >= 8, `found ${blocks.length} run scripts`);
  });

  test('no ${{ }} expression appears inside any run: script', () => {
    for (const b of blocks) {
      assert.doesNotMatch(b.script, /\$\{\{/, `run: script at line ${b.line} interpolates an expression`);
    }
  });

  test('no github.event or github.head_ref reference inside any run: script', () => {
    for (const b of blocks) {
      assert.doesNotMatch(b.script, /github\.event/, `run: script at line ${b.line}`);
      assert.doesNotMatch(b.script, /github\.head_ref/, `run: script at line ${b.line}`);
    }
  });

  test('github.head_ref is not used anywhere', () => {
    assert.doesNotMatch(raw, /head_ref/);
  });
});

describe('workflow template: identity and trusted constants', () => {
  test('runId namespace literal equals RUN_ID_NAMESPACE in src/runid.ts', () => {
    const env = topLevelBlock('env').map((l) => l.trim());
    assert.ok(env.includes(`RUN_ID_NAMESPACE: ${RUN_ID_NAMESPACE}`), `env: ${JSON.stringify(env)}`);
    const literals = [...raw.matchAll(/RUN_ID_NAMESPACE\s*[:=]\s*([0-9a-f-]{36})/g)].map((m) => m[1]);
    assert.ok(literals.length >= 1);
    for (const v of literals) assert.equal(v, RUN_ID_NAMESPACE);
  });

  test('runId is uuid5 over "<repository_id>:<run_id>" using the namespace from env', () => {
    assert.match(raw, /uuid\.uuid5\(uuid\.UUID\(env\["RUN_ID_NAMESPACE"\]\), f"\{repo_id\}:\{gh_run_id\}"\)/);
    assert.match(raw, /^\s+REPOSITORY_ID: \$\{\{ github\.repository_id \}\}$/m);
    assert.match(raw, /^\s+WORKFLOW_RUN_ID: \$\{\{ github\.run_id \}\}$/m);
  });

  test('expected manifest sha256 literal equals the trusted value and the real manifest bytes', () => {
    const env = topLevelBlock('env').map((l) => l.trim());
    assert.ok(env.includes(`EXPECTED_MANIFEST_SHA256: ${TRUSTED_MANIFEST_SHA256}`), `env: ${JSON.stringify(env)}`);
    const actual = createHash('sha256').update(readFileSync(MANIFEST_PATH)).digest('hex');
    assert.equal(actual, TRUSTED_MANIFEST_SHA256);
    const scans = runBlocks().filter((b) => /src\/cli\.ts scan/.test(b.script));
    assert.equal(scans.length, 2, 'BASE and HEAD scans');
    for (const s of scans) assert.match(s.script, /--expect-manifest-sha256 "\$EXPECTED_MANIFEST_SHA256"/);
  });

  test('headSha comes from pull_request.head.sha and GITHUB_SHA is never used as head', () => {
    const headEnv = codeLines.filter((l) => /^\s+HEAD_SHA:/.test(l)).map((l) => l.trim());
    assert.ok(headEnv.length >= 1);
    for (const l of headEnv) assert.equal(l, 'HEAD_SHA: ${{ github.event.pull_request.head.sha }}');
    assert.match(raw, /"headSha": env\["HEAD_SHA"\]/);
    assert.doesNotMatch(raw, /GITHUB_SHA/);
    assert.doesNotMatch(raw, /github\.sha\b/);
  });
});

describe('workflow template: evidence artifact', () => {
  test('staging and upload steps run with if: always()', () => {
    for (const name of ['Stage evidence (allowlisted files only)', 'Upload inclusiveci-evidence']) {
      assert.ok(stepNamed(name).some((l) => l.trim() === 'if: always()'), `${name} lacks if: always()`);
    }
  });

  test('upload uses name inclusiveci-evidence, retention-days 3, if-no-files-found error', () => {
    const upload = stepNamed('Upload inclusiveci-evidence').map((l) => l.trim());
    assert.ok(upload.some((l) => l.startsWith('uses: actions/upload-artifact@')));
    for (const expected of ['name: inclusiveci-evidence', 'retention-days: 3', 'if-no-files-found: error']) {
      assert.ok(upload.includes(expected), `upload step lacks ${expected}`);
    }
    const uploadSteps = steps().filter((s) => s.some((l) => /uses:\s*actions\/upload-artifact@/.test(l)));
    assert.equal(uploadSteps.length, 1, 'exactly one artifact upload');
  });
});
