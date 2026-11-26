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
import type { RunStatus } from './assemble.ts';
import { launchBrowser } from './browser.ts';
import { buildCandidate, BuildError } from './build.ts';
import { CleanupStack, withInterruptCleanup } from './cleanup.ts';
import { buildEffectiveConfiguration, configurationHash, DEFAULT_TIMEOUTS, SCANNER_NAME, TAB_BOUND } from './config.ts';
import { loadRunContext, sideCommitSha } from './context.ts';
import { DEFAULT_REGISTRIES } from './default-registries.ts';
import { ConfigurationError } from './errors.ts';
import { executeStates } from './execute.ts';
import { loadTrustedManifest } from './manifest.ts';
import { resolveMode } from './mode.ts';
import type { AppInput, ModeDecision } from './mode.ts';
import { checkOutputDir, openOutputSession } from './output.ts';
import {
  EXECUTABLE_OVERRIDE_ENV, findRepositoryRoot, inspectTrustedTree, measureStaticToolchain, resolveAxeCoreVersion,
  SCANNER_ROOT, scannerPackageVersion,
} from './provenance.ts';
import type { BuildProvenance, Provenance, TrustedTreeState } from './provenance.ts';
import { assertRegistriesComplete } from './registry.ts';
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

/** Injectable dependencies (tests only replace the trusted-tree inspection). */
export interface ScanDeps {
  inspectTree: (repoRoot: string) => TrustedTreeState;
}
const DEFAULT_DEPS: ScanDeps = { inspectTree: inspectTrustedTree };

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
  return withInterruptCleanup(stack, async () => {
    const repoRoot = findRepositoryRoot();
    // Nothing destructive happens until the run context, the trusted manifest, and the output path (location and
    // ownership) are validated. A failure here leaves the output directory unchanged.
    const context = loadRunContext(args.context);
    const loaded = loadTrustedManifest(args.expectManifestSha256 !== undefined ? { expectedSha256: args.expectManifestSha256 } : {});
    const { manifest, sha256: manifestSha256 } = loaded;
    checkOutputDir(args.out, repoRoot);
    // The output session is opened before any other cleanup action is registered, so its lock is released last.
    // Opening it acquires the lock and then removes previous scanner outputs.
    const output = openOutputSession(args.out, repoRoot, stack);
    assertRegistriesComplete(manifest, DEFAULT_REGISTRIES);
    const tree = deps.inspectTree(repoRoot);
    const toolchain = measureStaticToolchain();
    const mode = resolveMode({
      diagnostic: args.diagnostic, trustedTreeClean: tree.clean, trustedTreeProblems: tree.problems,
      executableOverride: toolchain.executableOverride, appInput: args.appInput,
    });
    const scannerVersion = scannerPackageVersion();
    const configuration = buildEffectiveConfiguration({ scannerVersion, manifest, manifestSha256, registries: DEFAULT_REGISTRIES });
    const configHash = configurationHash(configuration);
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
      verifyBuild = () => {
        const { before, after } = candidate.verifyDistUnchanged();
        return {
          kind: 'scanner-build', commitSha: candidate.commitSha, applicationPath, treeId: candidate.treeId,
          commands: candidate.commands.map(c => `(cd ${c.relativeCwd} && ${c.argv.join(' ')})`),
          distTreeHashBefore: before, distTreeHashAfter: after,
        };
      };
    } else if (args.appInput.kind === 'app-dist') {
      const server = await startStaticServer(appDistRoot(args.appInput.dir));
      stack.add(() => server.close());
      baseUrl = server.url;
      build = { kind: 'app-dist', commitSha, applicationPath, distTreeHash: 'unverified' };
    } else {
      baseUrl = baseUrlOf(args.appInput.url);
      build = { kind: 'base-url', commitSha, applicationPath, distTreeHash: 'unverified' };
    }

    const executablePath = toolchain.executableOverride ? process.env[EXECUTABLE_OVERRIDE_ENV] : undefined;
    const launched = await launchBrowser(manifest.environment, executablePath !== undefined ? { executablePath } : {});
    stack.add(() => launched.close());
    log(`browser=${launched.version}`);

    const startedAt = new Date().toISOString();
    const executed = await executeStates({
      manifest, registries: DEFAULT_REGISTRIES, baseUrl, launched, evidence: output.evidence,
      timeouts: DEFAULT_TIMEOUTS, tabBound: TAB_BOUND,
    });
    const completedAt = new Date().toISOString();
    await launched.close();
    if (verifyBuild !== undefined) build = verifyBuild();
    if (build === undefined) throw new ConfigurationError('BUILD_PROVENANCE_MISSING', 'Build provenance was not recorded.');

    const axe = resolveAxeCoreVersion(executed.axeVersions, toolchain.installedAxeCore);
    const { result, withheld } = assembleScanResult({
      manifest, manifestSha256, context,
      scanner: { name: SCANNER_NAME, version: scannerVersion, revision: tree.revision },
      configurationHash: configHash,
      toolchain: {
        node: toolchain.node, playwright: toolchain.playwright, axeCore: axe.version,
        browser: { name: manifest.environment.browser.name, version: launched.version },
        lockfileSha256: toolchain.lockfileSha256, executableOverride: toolchain.executableOverride,
      },
      startedAt, completedAt, targets: executed.targets,
    });
    const provenance: Provenance = {
      provenanceVersion: '1.0.0',
      mode: mode.mode,
      relaxedCanonicalPreconditions: [...mode.relaxed],
      scanner: { name: SCANNER_NAME, version: scannerVersion, revision: tree.revision, trustedTreeClean: tree.clean, trustedTreeProblems: [...tree.problems] },
      dependencies: { lockfileSha256: toolchain.lockfileSha256, installedTreeVerified: false, requirement: 'npm ci from committed lockfile in a trusted environment' },
      build,
      npmVersion: toolchain.npm,
      axeCoreVersionSource: axe.source,
      configuration,
      configurationHash: configHash,
      withheldDiagnoses: withheld,
      evidenceFiles: output.evidence.files(),
    };
    assertTrustedTreeUnchanged(mode, tree, repoRoot, deps.inspectTree);
    const { resultFile } = output.publish({ mode, result, provenance, manifest, manifestSha256 });
    return { exitCode: exitCodeForRunStatus(result.runStatus), resultFile, outDir: output.outDir, runStatus: result.runStatus };
  });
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
