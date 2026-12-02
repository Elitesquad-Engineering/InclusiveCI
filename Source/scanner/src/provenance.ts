// Provenance measurement and the provenance.json sidecar model (not part of the contract).
// Everything here is measured from the running environment; nothing is fabricated or defaulted.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ConfigurationError } from './errors.ts';
import type { ExecutionMode } from './mode.ts';
import type { EffectiveConfiguration } from './config.ts';

/** Absolute path of Source/scanner. */
export const SCANNER_ROOT: string = fileURLToPath(new URL('..', import.meta.url));

/**
 * Trusted directories (repository-relative) and, for each, the only untracked entries that may exist inside it.
 * This allowlist is a fixed constant in scanner code. It is deliberately NOT derived from any .gitignore,
 * .git/info/exclude, or core.excludesFile, because those are not trusted. Entries ending in '/' are generated
 * directories relative to the trusted directory. Anything else untracked (ignored or not) makes the tree dirty.
 */
export const TRUSTED_TREE: Readonly<Record<string, readonly string[]>> = Object.freeze({
  'Source/scanner': Object.freeze(['node_modules/', 'out/', 'test-results/', 'playwright-report/']),
  'Source/contracts': Object.freeze(['node_modules/']),
});
/** Repository-relative paths whose cleanliness makes scanner.revision identify the code that ran. */
export const TRUSTED_TREE_PATHS: readonly string[] = Object.freeze(Object.keys(TRUSTED_TREE));
/** Git control files that, in the repository root or any directory on the path to a trusted directory, are checked too. */
const ANCESTOR_CONTROL_FILES: readonly string[] = ['.gitignore', '.gitattributes'];
export const EXECUTABLE_OVERRIDE_ENV = 'PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH';
/** At most this many trusted-tree problems are listed in an error message. */
export const MAX_REPORTED_TREE_PROBLEMS = 20;

const SHA40 = /^[0-9a-f]{40}$/;
const SEMVER = /^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?$/;

/**
 * Git runs with GIT_* environment variables removed (so GIT_DIR, GIT_INDEX_FILE, GIT_WORK_TREE, or GIT_CONFIG_*
 * cannot redirect the inspection) and with fsmonitor and the untracked cache disabled (so cached state cannot
 * stand in for a real worktree scan).
 */
export function gitEnv(): NodeJS.ProcessEnv {
  const env: NodeJS.ProcessEnv = {};
  for (const [key, value] of Object.entries(process.env)) if (!key.startsWith('GIT_')) env[key] = value;
  return env;
}
export const GIT_HARDENING: readonly string[] = ['-c', 'core.fsmonitor=false', '-c', 'core.untrackedCache=false'];

function gitRaw(cwd: string, args: string[]): string {
  try {
    return execFileSync('git', [...GIT_HARDENING, ...args],
      { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], env: gitEnv(), maxBuffer: 64 * 1024 * 1024 });
  } catch {
    throw new ConfigurationError('GIT_FAILED', `git ${args[0]} failed.`);
  }
}

function git(cwd: string, args: string[]): string {
  return gitRaw(cwd, args).trim();
}

function nulSplit(output: string): string[] {
  return output.split('\0').filter(entry => entry !== '');
}

export function findRepositoryRoot(fromDir: string = SCANNER_ROOT): string {
  return git(fromDir, ['rev-parse', '--show-toplevel']);
}

/**
 * Source identity only. A clean trusted tree means scanner.revision names the scanner and contract source that ran.
 * It is NOT authentication of the checkout or of the machine, and it says nothing about installed dependencies:
 * node_modules/ is untracked and allowlisted, so its contents are not verified. Canonical scans additionally require
 * `npm ci` from the committed package-lock.json in a trusted execution environment (open decision 10.2);
 * provenance records the lockfile sha256 but does not verify node_modules.
 */
export interface TrustedTreeState {
  /** git rev-parse HEAD of the scanner checkout. */
  revision: string;
  /** True when `problems` is empty. */
  clean: boolean;
  /** Sorted, repository-relative descriptions of every reason the tree is not clean. */
  problems: string[];
}

/** Repository-relative directories from the root down to (excluding) each trusted directory: '' is the root. */
function ancestorDirectories(paths: readonly string[]): string[] {
  const dirs = new Set<string>(['']);
  for (const path of paths) {
    const parts = path.split('/');
    for (let i = 1; i < parts.length; i++) dirs.add(parts.slice(0, i).join('/'));
  }
  return [...dirs].sort();
}

/**
 * Inspects the trusted tree without relying on any Git ignore configuration:
 * - tracked changes (staged, unstaged, deleted, type changes) under the trusted directories and in .gitignore or
 *   .gitattributes files in the root or any ancestor directory of a trusted directory;
 * - every untracked entry under the trusted directories, listed with ALL ignore rules disabled (`git ls-files
 *   --others` without --exclude-standard, so .gitignore, .git/info/exclude, and core.excludesFile have no effect),
 *   rejected unless it lies in an allowlisted generated directory of TRUSTED_TREE;
 * - untracked ancestor .gitignore or .gitattributes files;
 * - tracked files flagged assume-unchanged or skip-worktree, which hide modifications from `git status`.
 */
export function inspectTrustedTree(repoRoot: string): TrustedTreeState {
  const revision = git(repoRoot, ['rev-parse', '--verify', 'HEAD^{commit}']);
  if (!SHA40.test(revision)) throw new ConfigurationError('SCANNER_REVISION_UNKNOWN', 'Scanner revision is not a full commit SHA.');

  const trusted = TRUSTED_TREE_PATHS;
  const controlFiles = ancestorDirectories(trusted)
    .flatMap(dir => ANCESTOR_CONTROL_FILES.map(file => (dir === '' ? file : `${dir}/${file}`)));
  const pathspec = [...trusted.map(p => `:(top,literal)${p}`), ...controlFiles.map(f => `:(top,literal)${f}`)];
  const problems: string[] = [];

  // Tracked changes. Ignore rules never apply to tracked files.
  for (const entry of nulSplit(gitRaw(repoRoot, ['status', '--porcelain=v1', '-z', '--no-renames', '--untracked-files=no', '--', ...pathspec]))) {
    problems.push(`changed (${entry.slice(0, 2).trim()}): ${entry.slice(3)}`);
  }

  // Untracked entries with every ignore source disabled. --directory collapses wholly untracked directories.
  // A collapsed directory that is not allowlisted is expanded so the error names the offending files.
  const isAllowed = (entry: string): boolean => {
    const root = trusted.find(p => entry.startsWith(`${p}/`));
    return root !== undefined && (TRUSTED_TREE[root] ?? []).some(dir => entry.startsWith(`${root}/${dir}`));
  };
  const listUntracked = (spec: string[], collapse: boolean): string[] => nulSplit(gitRaw(repoRoot,
    ['ls-files', '--others', ...(collapse ? ['--directory', '--no-empty-directory'] : []), '-z', '--', ...spec]));
  for (const entry of listUntracked(pathspec, true)) {
    if (isAllowed(entry)) continue;
    const files = entry.endsWith('/')
      ? listUntracked([`:(top,literal)${entry}`], false).filter(file => !isAllowed(file))
      : [entry];
    // An expansion that yields nothing listable (for example a nested repository) still reports the directory.
    for (const file of files.length > 0 ? files : [entry]) problems.push(`untracked or ignored, not allowlisted: ${file}`);
  }

  // Index flags that make git status skip real modifications.
  for (const entry of nulSplit(gitRaw(repoRoot, ['ls-files', '-v', '-z', '--', ...pathspec]))) {
    const tag = entry.slice(0, 1);
    const path = entry.slice(2);
    if (tag === 'S' || tag === 's') problems.push(`skip-worktree: ${path}`);
    else if (tag !== tag.toUpperCase()) problems.push(`assume-unchanged: ${path}`);
  }

  problems.sort();
  return { revision, clean: problems.length === 0, problems };
}

export function detectExecutableOverride(env: NodeJS.ProcessEnv = process.env): boolean {
  const value = env[EXECUTABLE_OVERRIDE_ENV];
  return value !== undefined && value !== '';
}

export function sha256File(path: string): string {
  return createHash('sha256').update(readFileSync(path)).digest('hex');
}

function requireSemver(value: unknown, what: string): string {
  if (typeof value !== 'string' || !SEMVER.test(value)) {
    throw new ConfigurationError('VERSION_UNMEASURABLE', `Could not measure the ${what} version.`);
  }
  return value;
}

/** Version from node_modules/<name>/package.json under the scanner root (read directly: exports may hide it). */
export function installedPackageVersion(name: string, scannerRoot: string = SCANNER_ROOT): string {
  let parsed: unknown;
  try {
    parsed = JSON.parse(readFileSync(join(scannerRoot, 'node_modules', name, 'package.json'), 'utf8'));
  } catch {
    throw new ConfigurationError('PACKAGE_NOT_INSTALLED', `${name} is not installed in the scanner (run npm ci).`);
  }
  return requireSemver((parsed as { version?: unknown }).version, name);
}

export function scannerPackageVersion(scannerRoot: string = SCANNER_ROOT): string {
  const parsed = JSON.parse(readFileSync(join(scannerRoot, 'package.json'), 'utf8')) as { version?: unknown };
  return requireSemver(parsed.version, 'scanner package');
}

export function measureNpmVersion(): string {
  let out: string;
  try {
    out = execFileSync('npm', ['--version'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch {
    throw new ConfigurationError('VERSION_UNMEASURABLE', 'Could not measure the npm version.');
  }
  return requireSemver(out, 'npm');
}

/** Toolchain parts measurable before a browser launches. Browser and axe versions are measured during the run. */
export interface StaticToolchain {
  node: string;
  playwright: string;
  /** Installed axe-core package version; every axe analysis must report this exact version. */
  installedAxeCore: string;
  lockfileSha256: string;
  executableOverride: boolean;
  npm: string;
}

export function measureStaticToolchain(scannerRoot: string = SCANNER_ROOT, env: NodeJS.ProcessEnv = process.env): StaticToolchain {
  return {
    node: requireSemver(process.versions.node, 'Node.js'),
    playwright: installedPackageVersion('playwright', scannerRoot),
    installedAxeCore: installedPackageVersion('axe-core', scannerRoot),
    lockfileSha256: sha256File(join(scannerRoot, 'package-lock.json')),
    executableOverride: detectExecutableOverride(env),
    npm: measureNpmVersion(),
  };
}

export type AxeVersionSource = 'testEngine' | 'installed-package';

/**
 * toolchain.axeCore: every analysis must report the same testEngine.version, equal to the installed package.
 * With no completed analysis, the installed version is used and the source is recorded as installed-package.
 */
export function resolveAxeCoreVersion(analysisVersions: readonly string[], installed: string): { version: string; source: AxeVersionSource } {
  if (analysisVersions.length === 0) return { version: installed, source: 'installed-package' };
  const distinct = [...new Set(analysisVersions)];
  if (distinct.length !== 1 || distinct[0] !== installed) {
    throw new ConfigurationError('AXE_VERSION_MISMATCH',
      `axe analyses reported ${distinct.join(', ')}; installed axe-core is ${installed}.`);
  }
  return { version: installed, source: 'testEngine' };
}

export type BuildProvenance =
  | {
      kind: 'scanner-build';
      commitSha: string;
      applicationPath: string;
      /** git rev-parse <sha>:<applicationPath> */
      treeId: string;
      commands: string[];
      distTreeHashBefore: string;
      distTreeHashAfter: string;
    }
  | { kind: 'app-dist' | 'base-url'; commitSha: string; applicationPath: string; distTreeHash: 'unverified' };

/**
 * A finding diagnosed on a target that is not COMPLETED. The contract forbids such findings in the result
 * (FINDING_ON_NON_COMPLETED_TARGET), so they are withheld from `findings` and recorded here with their evidence.
 */
export interface WithheldDiagnosis {
  componentId: string;
  stateId: string;
  checkType: 'AXE' | 'KEYBOARD_SCENARIO';
  /** AXE only. */
  ruleId?: string;
  /** KEYBOARD_SCENARIO only. */
  scenarioId?: string;
  targetMapping: 'DECLARED' | 'UNMAPPED';
  /** DECLARED only. */
  stableTargetId?: string;
  occurrence: number;
  targetStatus: string;
  evidenceRefs: string[];
}

/** sha256 (hex) of one evidence file's bytes, recorded by EvidenceWriter when the file was written. */
export interface EvidenceDigest {
  path: string;
  sha256: string;
}

/**
 * provenance.json. Records what the contract has no field for (mode, build identity, npm, axe version source).
 * 1.1.0 adds evidenceDigests.
 */
export interface Provenance {
  provenanceVersion: '1.1.0';
  mode: ExecutionMode;
  relaxedCanonicalPreconditions: string[];
  /** trustedTreeClean is source identity only (see TrustedTreeState), not authentication or dependency integrity. */
  scanner: { name: string; version: string; revision: string; trustedTreeClean: boolean; trustedTreeProblems: string[] };
  /**
   * Installed dependencies are NOT verified. The lockfile hash is recorded; canonical evidence additionally requires
   * `npm ci` from that committed lockfile in a trusted execution environment, which this scanner cannot prove.
   */
  dependencies: { lockfileSha256: string; installedTreeVerified: false; requirement: 'npm ci from committed lockfile in a trusted environment' };
  build: BuildProvenance;
  npmVersion: string;
  axeCoreVersionSource: AxeVersionSource;
  configuration: EffectiveConfiguration;
  configurationHash: string;
  withheldDiagnoses: WithheldDiagnosis[];
  /** Every evidence file written by this run (relative to the output directory), referenced or not. */
  evidenceFiles: string[];
  /**
   * Exactly the files in evidenceFiles, sorted by path, each with the sha256 recorded when this run wrote it.
   * Lets a reader re-check the evidence bytes after publication.
   */
  evidenceDigests: EvidenceDigest[];
}
