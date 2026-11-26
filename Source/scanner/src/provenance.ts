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
/** Repository-relative paths whose cleanliness makes scanner.revision identify the code that ran. */
export const TRUSTED_TREE_PATHS: readonly string[] = ['Source/scanner', 'Source/contracts'];
export const EXECUTABLE_OVERRIDE_ENV = 'PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH';

const SHA40 = /^[0-9a-f]{40}$/;
const SEMVER = /^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?$/;

function git(cwd: string, args: string[]): string {
  try {
    return execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  } catch {
    throw new ConfigurationError('GIT_FAILED', `git ${args[0]} failed.`);
  }
}

export function findRepositoryRoot(fromDir: string = SCANNER_ROOT): string {
  return git(fromDir, ['rev-parse', '--show-toplevel']);
}

export interface TrustedTreeState {
  /** git rev-parse HEAD of the scanner checkout. */
  revision: string;
  /** True when the trusted paths have no staged, unstaged, or untracked (non-ignored) changes. */
  clean: boolean;
}

export function inspectTrustedTree(repoRoot: string, paths: readonly string[] = TRUSTED_TREE_PATHS): TrustedTreeState {
  const revision = git(repoRoot, ['rev-parse', '--verify', 'HEAD^{commit}']);
  if (!SHA40.test(revision)) throw new ConfigurationError('SCANNER_REVISION_UNKNOWN', 'Scanner revision is not a full commit SHA.');
  const status = git(repoRoot, ['status', '--porcelain', '--untracked-files=all', '--', ...paths]);
  return { revision, clean: status === '' };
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

export interface WithheldDiagnosis {
  componentId: string;
  stateId: string;
  checkType: 'AXE' | 'KEYBOARD_SCENARIO';
  targetStatus: string;
  evidenceRefs: string[];
}

/** provenance.json. Records what the contract has no field for (mode, build identity, npm, axe version source). */
export interface Provenance {
  provenanceVersion: '1.0.0';
  mode: ExecutionMode;
  relaxedCanonicalPreconditions: string[];
  scanner: { name: string; version: string; revision: string; trustedTreeClean: boolean };
  build: BuildProvenance;
  npmVersion: string;
  axeCoreVersionSource: AxeVersionSource;
  configuration: EffectiveConfiguration;
  configurationHash: string;
  withheldDiagnoses: WithheldDiagnosis[];
}
