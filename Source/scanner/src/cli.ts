// `inclusiveci-scanner scan`: one scan of one revision against the trusted manifest.
//
// Usage: node src/cli.ts scan --context <file> [--out <dir>] [--diagnostic] [--expect-manifest-sha256 <hex>]
//                             [--app-dist <dir> | --base-url <url>]
//
// Exit codes: 0 valid result with runStatus COMPLETE (findings do not change the exit code);
//             2 valid result with runStatus INCOMPLETE or ERROR;
//             1 configuration, provenance, build, launch, output, or validation failure: no result file is written.
import { lstatSync, realpathSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import { assembleScanResult } from './assemble.ts';
import type { RunStatus, ScanResult } from './assemble.ts';
import { launchBrowser } from './browser.ts';
import type { LaunchedBrowser } from './browser.ts';
import { buildCandidate, BuildError } from './build.ts';
import type { CandidateBuild } from './build.ts';
import { CleanupStack, withInterruptCleanup } from './cleanup.ts';
import { buildEffectiveConfiguration, configurationHash, DEFAULT_TIMEOUTS, SCANNER_NAME, TAB_BOUND } from './config.ts';
import { loadRunContext, sideCommitSha } from './context.ts';
import type { RunContext } from './context.ts';
import { DEFAULT_REGISTRIES } from './default-registries.ts';
import { ConfigurationError } from './errors.ts';
import { executeStates } from './execute.ts';
import type { ExecuteRequest } from './execute.ts';
import { loadTrustedManifest } from './manifest.ts';
import type { Manifest } from './manifest.ts';
import { resolveMode } from './mode.ts';
import type { AppInput, ModeDecision } from './mode.ts';
import { checkOutputDir, openOutputSession } from './output.ts';
import type { OutputSession } from './output.ts';
import {
  EXECUTABLE_OVERRIDE_ENV, findRepositoryRoot, inspectTrustedTree, measureStaticToolchain, resolveAxeCoreVersion,
  SCANNER_ROOT, scannerPackageVersion,
} from './provenance.ts';
import type { BuildProvenance, Provenance, StaticToolchain, TrustedTreeState } from './provenance.ts';
import { assertRegistriesComplete } from './registry.ts';
import type { Registries } from './registry.ts';
import { startStaticServer } from './server.ts';

export const EXIT_COMPLETE = 0;
export const EXIT_FAILURE = 1;
export const EXIT_NOT_COMPLETE = 2;
export const DEFAULT_OUT_DIR: string = join(SCANNER_ROOT, 'out');

const USAGE = 'Usage: node src/cli.ts scan --context <file> [--out <dir>] [--diagnostic] '
  + '[--expect-manifest-sha256 <hex>] [--app-dist <dir> | --base-url <url>]';

/** Exit code for a published, valid result. */
export function exitCodeForRunStatus(runStatus: RunStatus): number {
  return runStatus === 'COMPLETE' ? EXIT_COMPLETE : EXIT_NOT_COMPLETE;
}

export interface ScanArgs {
  context: string;
  out: string;
  diagnostic: boolean;
  expectManifestSha256?: string;
  appInput: AppInput;
}

export function parseScanArgs(argv: readonly string[]): ScanArgs {
  let parsed;
  try {
    parsed = parseArgs({
      args: [...argv],
      allowPositionals: true,
      strict: true,
      options: {
        context: { type: 'string' },
        out: { type: 'string' },
        diagnostic: { type: 'boolean', default: false },
        'expect-manifest-sha256': { type: 'string' },
        'app-dist': { type: 'string' },
        'base-url': { type: 'string' },
      },
    });
  } catch (error) {
    throw new ConfigurationError('USAGE', `${error instanceof Error ? error.message : 'Invalid arguments.'}\n${USAGE}`);
  }
  const { values, positionals } = parsed;
  if (positionals.length !== 1 || positionals[0] !== 'scan') throw new ConfigurationError('USAGE', `Expected the scan command.\n${USAGE}`);
  if (values.context === undefined || values.context === '') throw new ConfigurationError('USAGE', `--context is required.\n${USAGE}`);
  if (values['app-dist'] !== undefined && values['base-url'] !== undefined) {
    throw new ConfigurationError('USAGE', `--app-dist and --base-url are mutually exclusive.\n${USAGE}`);
  }
  const appInput: AppInput = values['app-dist'] !== undefined ? { kind: 'app-dist', dir: values['app-dist'] }
    : values['base-url'] !== undefined ? { kind: 'base-url', url: values['base-url'] }
    : { kind: 'scanner-build' };
  return {
    context: values.context,
    out: values.out ?? DEFAULT_OUT_DIR,
    diagnostic: values.diagnostic === true,
    ...(values['expect-manifest-sha256'] !== undefined ? { expectManifestSha256: values['expect-manifest-sha256'] } : {}),
    appInput,
  };
}

function appDistRoot(dir: string): string {
  let real: string;
  try {
    real = realpathSync(dir);
  } catch {
    throw new ConfigurationError('APP_DIST_MISSING', '--app-dist does not exist.');
  }
  let ok = false;
  try {
    ok = lstatSync(real).isDirectory() && lstatSync(join(real, 'index.html')).isFile();
  } catch {
    ok = false;
  }
  if (!ok) throw new ConfigurationError('APP_DIST_MISSING', '--app-dist is not a directory containing index.html.');
  return real;
}

function baseUrlOf(url: string): string {
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    throw new ConfigurationError('BASE_URL_INVALID', '--base-url is not a valid URL.');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new ConfigurationError('BASE_URL_INVALID', '--base-url must use http or https.');
  }
  return parsed.href;
}

export interface ScanSummary {
  exitCode: number;
  resultFile: string;
  outDir: string;
  runStatus: RunStatus;
}

/**
 * Injectable dependencies. Tests replace the trusted-tree inspection, the registries (for example a scenario that
 * throws), or the repository root (a temporary repository whose candidate build fails). Production uses the defaults.
 */
export interface ScanDeps {
  inspectTree: (repoRoot: string) => TrustedTreeState;
  registries?: Registries;
  repoRoot?: string;
}
const DEFAULT_DEPS: ScanDeps = { inspectTree: inspectTrustedTree };

export interface ExecuteAndPublishInput {
  manifest: Readonly<Manifest>;
  manifestSha256: string;
  context: Readonly<RunContext>;
  mode: ModeDecision;
  tree: TrustedTreeState;
  toolchain: StaticToolchain;
  registries: Registries;
  scannerVersion: string;
  baseUrl: string;
  launched: LaunchedBrowser;
  output: OutputSession;
  /** Build provenance, measured after the scan (scanner builds re-hash the served dist here). */
  build: () => BuildProvenance;
  repoRoot: string;
  inspectTree: (repoRoot: string) => TrustedTreeState;
  /** Per-state plan (self-tests); default: every state at its manifest route. */
  plan?: ExecuteRequest['plan'];
}

export interface PublishedScan {
  result: ScanResult;
  provenance: Provenance;
  resultFile: string;
}

/**
 * One scan in an open output session: executes every manifest state, assembles the 2.0.0 record, builds
 * provenance.json, re-checks the trusted tree (canonical), and publishes through the session (contract validation,
 * evidence verification, atomic write). Shared by `scan` and `self-test`.
 */
export async function executeAndPublish(input: ExecuteAndPublishInput): Promise<PublishedScan> {
  const { manifest, manifestSha256, context, mode, tree, toolchain, registries } = input;
  const configuration = buildEffectiveConfiguration({ scannerVersion: input.scannerVersion, manifest, manifestSha256, registries });
  const configHash = configurationHash(configuration);
  const startedAt = new Date().toISOString();
  const executed = await executeStates({
    manifest, registries, baseUrl: input.baseUrl, launched: input.launched, evidence: input.output.evidence,
    timeouts: DEFAULT_TIMEOUTS, tabBound: TAB_BOUND, ...(input.plan !== undefined ? { plan: input.plan } : {}),
  });
  const completedAt = new Date().toISOString();
  const build = input.build();
  const axe = resolveAxeCoreVersion(executed.axeVersions, toolchain.installedAxeCore);
  const { result, withheld } = assembleScanResult({
    manifest, manifestSha256, context,
    scanner: { name: SCANNER_NAME, version: input.scannerVersion, revision: tree.revision },
    configurationHash: configHash,
    toolchain: {
      node: toolchain.node, playwright: toolchain.playwright, axeCore: axe.version,
      browser: { name: manifest.environment.browser.name, version: input.launched.version },
      lockfileSha256: toolchain.lockfileSha256, executableOverride: toolchain.executableOverride,
    },
    startedAt, completedAt, targets: executed.targets,
  });
  const provenance: Provenance = {
    provenanceVersion: '1.1.0',
    mode: mode.mode,
    relaxedCanonicalPreconditions: [...mode.relaxed],
    scanner: { name: SCANNER_NAME, version: input.scannerVersion, revision: tree.revision, trustedTreeClean: tree.clean, trustedTreeProblems: [...tree.problems] },
    dependencies: { lockfileSha256: toolchain.lockfileSha256, installedTreeVerified: false, requirement: 'npm ci from committed lockfile in a trusted environment' },
    build,
    npmVersion: toolchain.npm,
    axeCoreVersionSource: axe.source,
    configuration,
    configurationHash: configHash,
    withheldDiagnoses: withheld,
    evidenceFiles: input.output.evidence.files(),
    evidenceDigests: input.output.evidence.digests(),
  };
  assertTrustedTreeUnchanged(mode, tree, input.repoRoot, input.inspectTree);
  const { resultFile } = input.output.publish({ mode, result, provenance, manifest, manifestSha256 });
  return { result, provenance, resultFile };
}

/**
 * Canonical mode only: after the candidate build and scan, and before publication, the trusted tree must still be
 * clean at the same revision, otherwise TRUSTED_TREE_CHANGED (exit 1, nothing published). This detects modification
 * of the trusted checkout during the run (for example by a candidate build). It is neither sandboxing nor
 * authentication (open decision 10.2). Diagnostic mode does not re-inspect and records nothing new.
 */
export function assertTrustedTreeUnchanged(mode: Pick<ModeDecision, 'canonical'>, before: TrustedTreeState, repoRoot: string,
  inspectTree: (repoRoot: string) => TrustedTreeState = inspectTrustedTree): void {
  if (!mode.canonical) return;
  const after = inspectTree(repoRoot);
  if (!after.clean || after.revision !== before.revision) {
    const details = [
      ...(after.revision !== before.revision ? [`revision changed: ${before.revision} -> ${after.revision}`] : []),
      ...after.problems.slice(0, 50),
    ];
    throw new ConfigurationError('TRUSTED_TREE_CHANGED', 'The trusted tree changed during the run; nothing was published.', details);
  }
}

export async function runScan(args: ScanArgs, log: (line: string) => void = () => undefined,
  deps: ScanDeps = DEFAULT_DEPS): Promise<ScanSummary> {
  const stack = new CleanupStack();
  const registries = deps.registries ?? DEFAULT_REGISTRIES;
  return withInterruptCleanup(stack, async () => {
    const repoRoot = deps.repoRoot ?? findRepositoryRoot();
    // Nothing destructive happens until the run context, the trusted manifest, and the output path (location and
    // ownership) are validated. A failure here leaves the output directory unchanged.
    const context = loadRunContext(args.context);
    const loaded = loadTrustedManifest(args.expectManifestSha256 !== undefined ? { expectedSha256: args.expectManifestSha256 } : {});
    const { manifest, sha256: manifestSha256 } = loaded;
    checkOutputDir(args.out, repoRoot);
    // The output session is opened before any other cleanup action is registered, so its lock is released last.
    // Opening it acquires the lock and then removes previous scanner outputs.
    const output = openOutputSession(args.out, repoRoot, stack);
    assertRegistriesComplete(manifest, registries);
    const tree = deps.inspectTree(repoRoot);
    const toolchain = measureStaticToolchain();
    const mode = resolveMode({
      diagnostic: args.diagnostic, trustedTreeClean: tree.clean, trustedTreeProblems: tree.problems,
      executableOverride: toolchain.executableOverride, appInput: args.appInput,
    });
    const scannerVersion = scannerPackageVersion();
    const commitSha = sideCommitSha(context);
    const applicationPath = manifest.application.path;
    log(`mode=${mode.mode} side=${context.side} commit=${commitSha}`);

    let baseUrl: string;
    let verifyBuild: (() => BuildProvenance) | undefined;
    let build: BuildProvenance | undefined;
    if (args.appInput.kind === 'scanner-build') {
      const candidate = await buildCandidate({ repoRoot, commitSha, applicationPath });
      stack.add(() => candidate.cleanup());
      const server = await startStaticServer(candidate.distDir);
      stack.add(() => server.close());
      baseUrl = server.url;
      log(`built commit=${candidate.commitSha} treeId=${candidate.treeId} distTreeHash=${candidate.distTreeHash}`);
      verifyBuild = () => scannerBuildProvenance(candidate);
    } else if (args.appInput.kind === 'app-dist') {
      const server = await startStaticServer(appDistRoot(args.appInput.dir));
      stack.add(() => server.close());
      baseUrl = server.url;
      build = { kind: 'app-dist', commitSha, applicationPath, distTreeHash: 'unverified' };
    } else {
      baseUrl = baseUrlOf(args.appInput.url);
      build = { kind: 'base-url', commitSha, applicationPath, distTreeHash: 'unverified' };
    }

    const launched = await launchScanBrowser(manifest, toolchain);
    stack.add(() => launched.close());
    log(`browser=${launched.version}`);

    const { result, resultFile } = await executeAndPublish({
      manifest, manifestSha256, context, mode, tree, toolchain, registries, scannerVersion, baseUrl, launched, output,
      repoRoot, inspectTree: deps.inspectTree,
      build: () => {
        const recorded = verifyBuild !== undefined ? verifyBuild() : build;
        if (recorded === undefined) throw new ConfigurationError('BUILD_PROVENANCE_MISSING', 'Build provenance was not recorded.');
        return recorded;
      },
    });
    return { exitCode: exitCodeForRunStatus(result.runStatus), resultFile, outDir: output.outDir, runStatus: result.runStatus };
  });
}

/** Build provenance of a scanner build, re-hashing the served dist (DIST_MODIFIED if it changed). */
export function scannerBuildProvenance(candidate: CandidateBuild): BuildProvenance {
  const { before, after } = candidate.verifyDistUnchanged();
  return {
    kind: 'scanner-build', commitSha: candidate.commitSha, applicationPath: candidate.applicationPath, treeId: candidate.treeId,
    commands: candidate.commands.map(c => `(cd ${c.relativeCwd} && ${c.argv.join(' ')})`),
    distTreeHashBefore: before, distTreeHashAfter: after,
  };
}

/** Launches Chromium with the manifest environment; the executable override is honored only when measured as set. */
export function launchScanBrowser(manifest: Readonly<Manifest>, toolchain: Pick<StaticToolchain, 'executableOverride'>): Promise<LaunchedBrowser> {
  const executablePath = toolchain.executableOverride ? process.env[EXECUTABLE_OVERRIDE_ENV] : undefined;
  return launchBrowser(manifest.environment, executablePath !== undefined ? { executablePath } : {});
}

export function formatError(error: unknown): string {
  if (error instanceof ConfigurationError) {
    const tail = error instanceof BuildError && error.outputTail !== '' ? `\n--- build output (tail) ---\n${error.outputTail}` : '';
    return `inclusiveci-scanner: ${error.code}: ${error.message}${tail}`;
  }
  const name = error instanceof Error && /^[A-Za-z]{1,60}$/.test(error.name) ? error.name : 'Error';
  return `inclusiveci-scanner: UNEXPECTED_ERROR: ${name}${error instanceof Error ? `: ${error.message.slice(0, 500)}` : ''}`;
}

export async function main(argv: readonly string[]): Promise<number> {
  try {
    const args = parseScanArgs(argv);
    const summary = await runScan(args, line => process.stderr.write(`inclusiveci-scanner: ${line}\n`));
    process.stdout.write(`${JSON.stringify({ runStatus: summary.runStatus, resultFile: join(summary.outDir, summary.resultFile), exitCode: summary.exitCode })}\n`);
    return summary.exitCode;
  } catch (error) {
    process.stderr.write(`${formatError(error)}\nNo result was written.\n`);
    return EXIT_FAILURE;
  }
}

if (process.argv[1] !== undefined && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = await main(process.argv.slice(2));
}
