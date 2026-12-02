// Canonical source-to-build binding: the scanner builds the candidate itself from one exact Git commit.
//
// SECURITY (read before use):
// - This module EXECUTES CANDIDATE CODE on the local machine: `npm ci` runs the candidate's npm lifecycle scripts
//   and `npm run build` runs the candidate's build script and tool configuration. It is NOT a sandbox.
//   Environment scrubbing only keeps the scanner's own secrets (tokens, cloud credentials) out of the child
//   environment; the child still runs with the developer's user account, file system, and network.
// - During local development, build only explicitly trusted, team-controlled commits that already exist in the
//   local repository. This module never fetches refs; it only accepts a full SHA that resolves locally.
// - Untrusted pull-request code must only be built in an isolated CI environment (open decision 10.2).
// - The commit SHA, the Git tree ID of application.path, and the dist tree hash are identity and integrity
//   RECORDS: they say which source was built and whether the served files changed during the scan. They do not
//   authenticate the source and do not make the build safe.
import { execFileSync, spawn } from 'node:child_process';
import type { ChildProcess } from 'node:child_process';
import { createHash } from 'node:crypto';
import { lstatSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, dirname, join, sep } from 'node:path';
import { CleanupStack, withInterruptCleanup } from './cleanup.ts';
import { ConfigurationError } from './errors.ts';
import { GIT_HARDENING, gitEnv } from './provenance.ts';

const SHA40 = /^[0-9a-f]{40}$/;
/** One path segment: letters, digits, '.', '_', '-' only (no glob or pathspec magic characters, no spaces). */
const SEGMENT = /^[A-Za-z0-9._-]+$/;

export interface BuildTimeouts {
  gitMs: number;
  installMs: number;
  buildMs: number;
}
export const DEFAULT_BUILD_TIMEOUTS: Readonly<BuildTimeouts> = Object.freeze({
  gitMs: 60_000,
  installMs: 10 * 60_000,
  buildMs: 5 * 60_000,
});

/** The exact commands run in the extracted application directory, in order. */
export const BUILD_COMMANDS: readonly (readonly string[])[] = Object.freeze([
  Object.freeze(['npm', 'ci', '--no-audit', '--no-fund']),
  Object.freeze(['npm', 'run', 'build']),
]);

export class BuildError extends ConfigurationError {
  /** Bounded tail of the failing command's combined output, for local diagnosis only (may contain temp paths). */
  readonly outputTail: string;
  constructor(code: string, message: string, outputTail = '') {
    super(code, message);
    this.name = 'BuildError';
    this.outputTail = outputTail;
  }
}

export function assertCommitSha(sha: string): void {
  if (typeof sha !== 'string' || !SHA40.test(sha)) {
    throw new ConfigurationError('INVALID_COMMIT_SHA', 'The commit must be a full 40-character lowercase hexadecimal SHA.');
  }
}

/**
 * application.path must be relative and normalized: '/'-separated segments of [A-Za-z0-9._-], no '.' or '..'
 * segment, no empty segment (so no leading or trailing '/' and no '//'), no backslash, no NUL, no drive prefix.
 */
export function assertApplicationPath(path: string): void {
  const invalid = (): never => {
    throw new ConfigurationError('INVALID_APPLICATION_PATH',
      'application.path must be a normalized relative path without "..", ".", absolute prefixes, backslashes, or NUL.');
  };
  if (typeof path !== 'string' || path === '' || path.includes('\0') || path.includes('\\')) invalid();
  for (const segment of path.split('/')) {
    if (segment === '' || segment === '.' || segment === '..' || !SEGMENT.test(segment)) invalid();
  }
}

function git(repoRoot: string, args: string[]): string {
  return execFileSync('git', [...GIT_HARDENING, ...args],
    { cwd: repoRoot, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], env: gitEnv(), timeout: DEFAULT_BUILD_TIMEOUTS.gitMs }).trim();
}

export interface ResolvedSource {
  commitSha: string;
  applicationPath: string;
  /** git rev-parse <sha>:<applicationPath>; an identity record, not authentication. */
  treeId: string;
}

/** Validates the commit and application path against the local repository before anything is extracted. */
// A commit existing locally is not evidence that it was reviewed or approved; it only identifies the source.
export function resolveSource(repoRoot: string, commitSha: string, applicationPath: string): ResolvedSource {
  assertCommitSha(commitSha);
  assertApplicationPath(applicationPath);
  try {
    git(repoRoot, ['cat-file', '-e', `${commitSha}^{commit}`]);
    const resolved = git(repoRoot, ['rev-parse', '--verify', '--end-of-options', `${commitSha}^{commit}`]);
    if (resolved !== commitSha) throw new Error('mismatch');
  } catch {
    throw new ConfigurationError('COMMIT_NOT_FOUND', 'The commit does not exist in the local repository.');
  }
  let treeId: string;
  try {
    treeId = git(repoRoot, ['rev-parse', '--verify', '--end-of-options', `${commitSha}:${applicationPath}`]);
    if (!SHA40.test(treeId) || git(repoRoot, ['cat-file', '-t', treeId]) !== 'tree') throw new Error('not a tree');
  } catch {
    throw new ConfigurationError('APPLICATION_PATH_NOT_A_TREE', 'application.path is not a directory at the commit.');
  }
  return { commitSha, applicationPath, treeId };
}

/**
 * sha256 over the sorted lines `relative-path NUL file-sha256 LF` of every regular file under dir ('/'-separated).
 * Symlinks and other non-regular entries are rejected, so the hash always describes exactly what can be served.
 */
export function distTreeHash(dir: string): string {
  const lines: string[] = [];
  const walk = (abs: string, rel: string): void => {
    for (const name of readdirSync(abs)) {
      const childAbs = join(abs, name);
      const childRel = rel === '' ? name : `${rel}/${name}`;
      const stat = lstatSync(childAbs);
      if (stat.isDirectory()) walk(childAbs, childRel);
      else if (stat.isFile()) lines.push(`${childRel}\0${createHash('sha256').update(readFileSync(childAbs)).digest('hex')}\n`);
      else throw new ConfigurationError('DIST_UNSUPPORTED_ENTRY', `Build output contains a non-regular entry: ${childRel}`);
    }
  };
  walk(dir, '');
  lines.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return createHash('sha256').update(lines.join(''), 'utf8').digest('hex');
}

/**
 * Allowlisted child environment. Nothing from the parent environment is inherited except PATH (with the running
 * Node's directory first, so the build uses the same Node). HOME, temp, and npm cache/config point into the
 * scanner-owned work directory, so ~/.npmrc (and any token in it) is not read.
 */
export function scrubbedBuildEnv(workDir: string, parentEnv: NodeJS.ProcessEnv = process.env): NodeJS.ProcessEnv {
  const home = join(workDir, 'home');
  const tmp = join(workDir, 'tmp');
  return {
    PATH: [dirname(process.execPath), parentEnv.PATH ?? ''].filter(p => p !== '').join(delimiter),
    HOME: home,
    TMPDIR: tmp,
    TMP: tmp,
    TEMP: tmp,
    LANG: 'en_US.UTF-8',
    TZ: 'UTC',
    CI: '1',
    npm_config_cache: join(workDir, 'npm-cache'),
    npm_config_userconfig: join(home, '.npmrc'),
    npm_config_globalconfig: join(home, 'global-npmrc'),
    npm_config_update_notifier: 'false',
  };
}

interface RunResult { code: number | null; signal: NodeJS.Signals | null; timedOut: boolean; outputTail: string }
const TAIL_BYTES = 16 * 1024;

function killTree(child: ChildProcess, signal: NodeJS.Signals): void {
  if (child.pid === undefined || child.exitCode !== null || child.signalCode !== null) return;
  try {
    // Negative pid: the whole process group (the child is spawned detached as a group leader on POSIX).
    if (process.platform !== 'win32') process.kill(-child.pid, signal);
    else child.kill(signal);
  } catch {
    // Already gone.
  }
}

/** spawn with an argument array (never a shell), a hard timeout, and a bounded output tail. */
function runBounded(command: string, args: readonly string[], options: {
  cwd: string; env: NodeJS.ProcessEnv; timeoutMs: number; stack: CleanupStack;
}): Promise<RunResult> {
  return new Promise(resolve => {
    const child = spawn(command, args, {
      cwd: options.cwd, env: options.env, shell: false, detached: process.platform !== 'win32',
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    const release = options.stack.add(() => killTree(child, 'SIGKILL'));
    let tail = '';
    const append = (chunk: Buffer): void => {
      tail = (tail + chunk.toString('utf8')).slice(-TAIL_BYTES);
    };
    child.stdout?.on('data', append);
    child.stderr?.on('data', append);
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      killTree(child, 'SIGTERM');
      setTimeout(() => killTree(child, 'SIGKILL'), 5_000).unref();
    }, options.timeoutMs);
    const finish = (code: number | null, signal: NodeJS.Signals | null): void => {
      clearTimeout(timer);
      void release();
      resolve({ code, signal, timedOut, outputTail: tail });
    };
    child.once('error', error => {
      append(Buffer.from(String(error)));
      finish(null, null);
    });
    child.once('close', finish);
  });
}

async function runOrThrow(code: string, label: string, command: string, args: readonly string[], options: {
  cwd: string; env: NodeJS.ProcessEnv; timeoutMs: number; stack: CleanupStack;
}): Promise<void> {
  const result = await runBounded(command, args, options);
  if (result.timedOut) throw new BuildError(code, `${label} timed out after ${options.timeoutMs} ms.`, result.outputTail);
  if (result.code !== 0) {
    throw new BuildError(code, `${label} failed (${result.signal !== null ? `signal ${result.signal}` : `exit ${String(result.code)}`}).`,
      result.outputTail);
  }
}

export interface CommandRecord {
  argv: string[];
  /** Absolute working directory used for spawn (local only; never written into results). */
  cwd: string;
  /** Working directory relative to the export root: equals application.path. */
  relativeCwd: string;
}

export interface CandidateBuild extends ResolvedSource {
  /** Root of the `git archive` extraction; contains only the first segment of application.path. */
  readonly exportRoot: string;
  /** exportRoot/<application.path>: where npm ci and npm run build ran. */
  readonly appDir: string;
  /** appDir/dist: the only directory that may be served. */
  readonly distDir: string;
  readonly commands: readonly CommandRecord[];
  /** Dist tree hash computed after the build, before serving. */
  readonly distTreeHash: string;
  /** Recomputes the dist tree hash; throws DIST_MODIFIED if it differs from distTreeHash. */
  verifyDistUnchanged(): { before: string; after: string };
  /** Removes the work directory. Idempotent. */
  cleanup(): Promise<void>;
}

export interface BuildOptions {
  repoRoot: string;
  commitSha: string;
  applicationPath: string;
  /** Parent of the fresh work directory. Defaults to os.tmpdir(). Must be outside the trusted checkout. */
  tempParent?: string;
  timeouts?: Readonly<BuildTimeouts>;
}

function assertDirectoryChain(root: string, relativePath: string): string {
  let current = root;
  for (const segment of relativePath.split('/')) {
    current = join(current, segment);
    let isDir = false;
    try {
      isDir = lstatSync(current).isDirectory();
    } catch {
      isDir = false;
    }
    if (!isDir) throw new ConfigurationError('EXPORT_LAYOUT_INVALID', 'application.path was not exported as a plain directory.');
  }
  return current;
}

/**
 * Builds application.path at exactly commitSha in a fresh temporary directory. On any failure the work directory is
 * removed and running child processes are killed before the error is thrown; the same happens on SIGINT/SIGTERM.
 */
export async function buildCandidate(options: BuildOptions): Promise<CandidateBuild> {
  const timeouts = options.timeouts ?? DEFAULT_BUILD_TIMEOUTS;
  const source = resolveSource(options.repoRoot, options.commitSha, options.applicationPath);
  const tempParent = realpathSync(options.tempParent ?? tmpdir());
  const realRepo = realpathSync(options.repoRoot);
  if (tempParent === realRepo || tempParent.startsWith(realRepo + sep)) {
    throw new ConfigurationError('BUILD_DIR_INSIDE_CHECKOUT', 'The build directory must be outside the trusted checkout.');
  }
  const stack = new CleanupStack();
  const workDir = mkdtempSync(join(tempParent, 'inclusiveci-build-'));
  let removed = false;
  const removeWorkDir = (): void => {
    if (removed) return;
    removed = true;
    rmSync(workDir, { recursive: true, force: true, maxRetries: 3 });
  };
  // On failure or interruption the work directory is removed by the stack. On success, ownership passes to the
  // returned handle (build.cleanup()), so the stack's final run leaves it in place.
  let succeeded = false;
  stack.add(() => {
    if (!succeeded) removeWorkDir();
  });

  const exportRoot = join(workDir, 'export');
  const archive = join(workDir, 'source.tar');
  return withInterruptCleanup(stack, async () => {
    for (const dir of [exportRoot, join(workDir, 'home'), join(workDir, 'tmp'), join(workDir, 'npm-cache')]) mkdirSync(dir);

    // git archive keeps the repository hierarchy: the app lands at <exportRoot>/<application.path>.
    // Export attributes (export-ignore, export-subst) come from the commit itself, so the export is a function of the commit.
    await runOrThrow('SOURCE_EXPORT_FAILED', 'git archive', 'git',
      [...GIT_HARDENING, 'archive', '--format=tar', `--output=${archive}`, source.commitSha, '--', source.applicationPath],
      { cwd: options.repoRoot, env: gitEnv(), timeoutMs: timeouts.gitMs, stack });
    await runOrThrow('SOURCE_EXPORT_FAILED', 'tar extract', 'tar', ['-x', '-f', archive, '-C', exportRoot],
      { cwd: workDir, env: { PATH: process.env.PATH ?? '' }, timeoutMs: timeouts.gitMs, stack });
    rmSync(archive, { force: true });

    const firstSegment = source.applicationPath.split('/')[0]!;
    const topLevel = readdirSync(exportRoot);
    if (topLevel.length !== 1 || topLevel[0] !== firstSegment) {
      throw new ConfigurationError('EXPORT_LAYOUT_INVALID', 'The export root contains unexpected entries.');
    }
    const appDir = assertDirectoryChain(exportRoot, source.applicationPath);
    const realExport = realpathSync(exportRoot);
    if (!realpathSync(appDir).startsWith(realExport + sep)) {
      throw new ConfigurationError('EXPORT_LAYOUT_INVALID', 'application.path resolves outside the export root.');
    }

    const env = scrubbedBuildEnv(workDir);
    const commands: CommandRecord[] = [];
    for (const argv of BUILD_COMMANDS) {
      const [command, ...args] = argv as [string, ...string[]];
      commands.push({ argv: [...argv], cwd: appDir, relativeCwd: source.applicationPath });
      const timeoutMs = args[0] === 'ci' ? timeouts.installMs : timeouts.buildMs;
      await runOrThrow('BUILD_FAILED', argv.join(' '), command, args, { cwd: appDir, env, timeoutMs, stack });
    }

    for (const name of ['package.json', 'node_modules']) {
      let present = true;
      try {
        lstatSync(join(exportRoot, name));
      } catch {
        present = false;
      }
      if (present) throw new ConfigurationError('EXPORT_LAYOUT_INVALID', `Unexpected ${name} at the export root.`);
    }

    const distDir = join(appDir, 'dist');
    let hasIndex = false;
    try {
      hasIndex = lstatSync(distDir).isDirectory() && lstatSync(join(distDir, 'index.html')).isFile();
    } catch {
      hasIndex = false;
    }
    if (!hasIndex) throw new ConfigurationError('BUILD_OUTPUT_MISSING', 'The build did not produce dist/index.html.');
    const hash = distTreeHash(distDir);

    // Success: ownership of the work directory passes to the returned handle.
    const handleCleanup = async (): Promise<void> => removeWorkDir();
    const build: CandidateBuild = {
      ...source,
      exportRoot,
      appDir,
      distDir,
      commands,
      distTreeHash: hash,
      verifyDistUnchanged() {
        const after = distTreeHash(distDir);
        if (after !== hash) {
          throw new ConfigurationError('DIST_MODIFIED', 'The served build output changed during the scan.');
        }
        return { before: hash, after };
      },
      cleanup: handleCleanup,
    };
    succeeded = true;
    return build;
  });
}
