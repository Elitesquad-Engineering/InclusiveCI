// Run context (--context <file>). Supplies run identity the scanner must never fabricate.
// Shape errors abort before any build or browser starts. The emitted result is still validated by the contract.
import { readFileSync } from 'node:fs';
import { ConfigurationError, deepFreeze } from './errors.ts';

export type Side = 'BASE' | 'HEAD';
export type BaseSelection = 'TARGET_BRANCH_TIP' | 'MERGE_BASE' | 'ACCEPTED_BASELINE';

export interface RunContext {
  runId: string;
  attempt: number;
  repository: { id: number; fullName: string };
  pullRequestNumber: number;
  side: Side;
  comparison: { baseSelection: BaseSelection; baseSha: string; headSha: string };
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SHA40 = /^[0-9a-f]{40}$/;
const FULL_NAME = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})\/[A-Za-z0-9._-]{1,100}$/;
const SIDES: readonly string[] = ['BASE', 'HEAD'];
const BASE_SELECTIONS: readonly string[] = ['TARGET_BRANCH_TIP', 'MERGE_BASE', 'ACCEPTED_BASELINE'];

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}
function isInt(value: unknown, min: number, max = Number.MAX_SAFE_INTEGER): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max;
}
function checkKeys(value: Record<string, unknown>, allowed: readonly string[], at: string, problems: string[]): void {
  for (const key of Object.keys(value)) if (!allowed.includes(key)) problems.push(`${at}${key}: unknown field`);
}

export function parseRunContext(value: unknown): RunContext {
  const problems: string[] = [];
  if (!isRecord(value)) throw new ConfigurationError('CONTEXT_INVALID', 'Run context must be a JSON object.');
  checkKeys(value, ['runId', 'attempt', 'repository', 'pullRequestNumber', 'side', 'comparison'], '/', problems);
  if (typeof value.runId !== 'string' || !UUID.test(value.runId)) problems.push('/runId: must be a UUID');
  if (!isInt(value.attempt, 1, 100)) problems.push('/attempt: must be an integer from 1 to 100');
  if (!isInt(value.pullRequestNumber, 1)) problems.push('/pullRequestNumber: must be a positive integer');
  if (typeof value.side !== 'string' || !SIDES.includes(value.side)) problems.push('/side: must be BASE or HEAD');
  const repository = value.repository;
  if (!isRecord(repository)) {
    problems.push('/repository: must be an object');
  } else {
    checkKeys(repository, ['id', 'fullName'], '/repository/', problems);
    if (!isInt(repository.id, 1)) problems.push('/repository/id: must be a positive integer');
    if (typeof repository.fullName !== 'string' || !FULL_NAME.test(repository.fullName)) {
      problems.push('/repository/fullName: must be owner/name');
    }
  }
  const comparison = value.comparison;
  if (!isRecord(comparison)) {
    problems.push('/comparison: must be an object');
  } else {
    checkKeys(comparison, ['baseSelection', 'baseSha', 'headSha'], '/comparison/', problems);
    if (typeof comparison.baseSelection !== 'string' || !BASE_SELECTIONS.includes(comparison.baseSelection)) {
      problems.push(`/comparison/baseSelection: must be one of ${BASE_SELECTIONS.join(', ')}`);
    }
    for (const key of ['baseSha', 'headSha'] as const) {
      if (typeof comparison[key] !== 'string' || !SHA40.test(comparison[key])) {
        problems.push(`/comparison/${key}: must be a 40-character lowercase hex commit SHA`);
      }
    }
  }
  if (problems.length > 0) throw new ConfigurationError('CONTEXT_INVALID', 'Run context is invalid.', problems);
  return deepFreeze(structuredClone(value) as unknown as RunContext);
}

export function loadRunContext(path: string): RunContext {
  let text: string;
  try {
    text = readFileSync(path, 'utf8');
  } catch {
    throw new ConfigurationError('CONTEXT_UNREADABLE', 'The run context file could not be read.');
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    throw new ConfigurationError('CONTEXT_UNPARSABLE', 'The run context file is not valid JSON.');
  }
  return parseRunContext(parsed);
}

/** The commit this side scans. commitSha equals the comparison SHA for the side by construction. */
export function sideCommitSha(context: RunContext): string {
  return context.side === 'BASE' ? context.comparison.baseSha : context.comparison.headSha;
}
