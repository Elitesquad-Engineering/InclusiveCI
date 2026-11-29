// Local Ingester command line.
//
// Usage:
//   node src/cli.ts ingest --config <file> --run <workflow_run_id> [--break-stale-lock]
//   node src/cli.ts poll   --config <file> [--break-stale-lock]
//   (the config path may instead come from INCLUSIVECI_INGEST_CONFIG)
//
// `ingest` processes one workflow run (its latest attempt). `poll` lists the newest completed pull_request runs of
// the configured workflow and ingests the newest run per pull request; older runs are reported SUPERSEDED.
// Both hold the single-instance lock for their whole duration. `--break-stale-lock` removes an existing lock only
// when its holder is provably dead on this host (see state.ts); a live or foreign-host lock is never broken.
//
// Output: one JSON object per line on stdout, per run:
//   {"workflowRunId":1,"runAttempt":1,"status":"ingested|already-done|rejected","reason":null|"<ReasonCode>",
//    "registration":null|"created"|"token-rotated","uploadedSides":["BASE","HEAD"]}
// or, when no run could be processed, {"status":"error","reason":"<ReasonCode>|null"}. Human-readable detail goes
// to stderr. Neither stream ever contains the operator token, the upload token, or the operator header file path.
//
// Exit codes:
//   0  ingest: run ingested or already done. poll: every candidate processed without a backend error or conflict.
//   1  ingest: run rejected or skipped (reason code on stdout). poll: at least one BACKEND_ERROR or
//      REGISTRATION_CONFLICT (other per-run rejections are normal during polling and are only reported).
//   2  usage or configuration error (CONFIG_INVALID, NON_LOOPBACK_BACKEND).
//   3  another instance holds the lock (LOCK_HELD).
//   4  unexpected failure (GitHub listing failure, unreadable or corrupt state file); nothing further was registered.
import { readFileSync } from 'node:fs';
import { parseArgs } from 'node:util';
import { loadConfig } from './config.ts';
import type { IngestConfig, ReasonCode } from './config.ts';
import { GatewayError } from './github/gateway.ts';
import { createGhGateway } from './github/gh-gateway.ts';
import { ingestOne, pollRuns, runWithLock } from './ingest.ts';
import type { IngestDeps, IngestOutcome } from './ingest.ts';
import { readOperatorAuthorization } from './register.ts';
import { StateError } from './state.ts';

export const EXIT = Object.freeze({ OK: 0, REJECTED: 1, USAGE: 2, LOCK_HELD: 3, FAILURE: 4 });

const USAGE = 'usage: cli.ts ingest --config <file> --run <id> [--break-stale-lock] | cli.ts poll --config <file> [--break-stale-lock]';

export interface CliIo {
  out: (line: string) => void;
  err: (line: string) => void;
  env: Record<string, string | undefined>;
}

export function summarize(o: IngestOutcome): Record<string, unknown> {
  return {
    workflowRunId: o.workflowRunId,
    runAttempt: o.runAttempt,
    status: o.status,
    reason: o.reason,
    registration: o.registration,
    uploadedSides: o.uploadedSides,
  };
}

function report(io: CliIo, o: IngestOutcome): void {
  io.out(JSON.stringify(summarize(o)));
  io.err(`run ${o.workflowRunId}${o.runAttempt === null ? '' : `#${o.runAttempt}`}: ${o.status}${o.reason ? ` ${o.reason}` : ''} - ${o.detail}`);
}

function fatal(io: CliIo, code: number, reason: ReasonCode | null, detail: string): number {
  io.out(JSON.stringify({ status: 'error', reason }));
  io.err(detail);
  return code;
}

function readConfig(path: string): { ok: true; config: IngestConfig } | { ok: false; reason: ReasonCode; detail: string } {
  let raw: unknown;
  try {
    raw = JSON.parse(readFileSync(path, 'utf8'));
  } catch {
    return { ok: false, reason: 'CONFIG_INVALID', detail: 'configuration file is unreadable or not JSON' };
  }
  return loadConfig(raw);
}

/** Injectable pieces for tests; production uses the real gh gateway and global fetch. */
export interface CliOverrides {
  makeGateway?: (config: IngestConfig) => ReturnType<typeof createGhGateway>;
  fetch?: typeof fetch;
}

export async function main(argv: readonly string[], io: CliIo, overrides: CliOverrides = {}): Promise<number> {
  let parsed;
  try {
    parsed = parseArgs({
      args: [...argv],
      allowPositionals: true,
      strict: true,
      options: { 'config': { type: 'string' }, 'run': { type: 'string' }, 'break-stale-lock': { type: 'boolean' } },
    });
  } catch {
    return fatal(io, EXIT.USAGE, null, USAGE);
  }
  const [command, ...extra] = parsed.positionals;
  if ((command !== 'ingest' && command !== 'poll') || extra.length > 0) return fatal(io, EXIT.USAGE, null, USAGE);

  let runId: number | undefined;
  if (command === 'ingest') {
    const text = parsed.values.run;
    if (text === undefined || !/^[1-9][0-9]{0,15}$/.test(text) || !Number.isSafeInteger(Number(text))) {
      return fatal(io, EXIT.USAGE, null, `--run must be a positive workflow run id\n${USAGE}`);
    }
    runId = Number(text);
  } else if (parsed.values.run !== undefined) {
    return fatal(io, EXIT.USAGE, null, USAGE);
  }

  const configPath = parsed.values.config ?? io.env.INCLUSIVECI_INGEST_CONFIG;
  if (configPath === undefined || configPath === '') return fatal(io, EXIT.USAGE, 'CONFIG_INVALID', `no configuration file given\n${USAGE}`);
  const loaded = readConfig(configPath);
  if (!loaded.ok) return fatal(io, EXIT.USAGE, loaded.reason, `configuration rejected: ${loaded.detail}`);
  const config = loaded.config;

  const gateway = (overrides.makeGateway ?? (c => createGhGateway({ repositoryFullName: c.repositoryFullName, maxArtifactBytes: c.limits.maxArtifactBytes })))(config);
  const deps: IngestDeps = {
    config,
    gateway,
    readAuthorization: () => readOperatorAuthorization(config.operatorHeaderFile),
    fetch: overrides.fetch,
  };
  const lockOptions = { breakStaleLock: parsed.values['break-stale-lock'] === true };

  try {
    if (command === 'ingest') {
      const outcome = await ingestOne(deps, { workflowRunId: runId! }, lockOptions);
      report(io, outcome);
      if (outcome.reason === 'LOCK_HELD') return EXIT.LOCK_HELD;
      return outcome.status === 'rejected' ? EXIT.REJECTED : EXIT.OK;
    }
    const locked = await runWithLock(config, lockOptions, () => pollRuns(deps, gateway));
    if (!locked.ok) return fatal(io, EXIT.LOCK_HELD, 'LOCK_HELD', locked.detail);
    for (const outcome of locked.value) report(io, outcome);
    const attention = locked.value.some(o => o.reason === 'BACKEND_ERROR' || o.reason === 'REGISTRATION_CONFLICT');
    return attention ? EXIT.REJECTED : EXIT.OK;
  } catch (error) {
    if (error instanceof StateError || error instanceof GatewayError) return fatal(io, EXIT.FAILURE, null, error.message);
    return fatal(io, EXIT.FAILURE, null, `unexpected failure (${(error as Error)?.name ?? 'error'})`);
  }
}

if (import.meta.main) {
  const code = await main(process.argv.slice(2), {
    out: line => process.stdout.write(`${line}\n`),
    err: line => process.stderr.write(`${line}\n`),
    env: process.env,
  });
  process.exitCode = code;
}
