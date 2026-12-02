// Protected-path gate (Requirement 3.5).
// The gateway returns every changed path across all pages, including the previous path of each rename, so a
// rename out of a protected tree is also rejected. A path is protected when it equals a protected root or lies
// beneath it. Malformed paths (empty, absolute, backslash, NUL, "." or ".." segments) cannot be classified
// safely and are rejected the same way (fail closed).
import type { GitHubGateway } from '../github/gateway.ts';
import { fail, pass, read } from './result.ts';
import type { Validation } from './result.ts';

export const PROTECTED_ROOTS: readonly string[] = Object.freeze(['.github', 'Source/scanner', 'Source/contracts']);

function isMalformed(path: string): boolean {
  return path.length === 0 || path.startsWith('/') || path.includes('\\') || path.includes('\0')
    || path.split('/').some(segment => segment === '.' || segment === '..' || segment === '');
}

export function isProtectedPath(path: string): boolean {
  if (isMalformed(path)) return true;
  return PROTECTED_ROOTS.some(root => path === root || path.startsWith(`${root}/`));
}

/** Pure check over a list of changed paths. */
export function checkChangedPaths(paths: readonly string[]): Validation<number> {
  const hit = paths.find(isProtectedPath);
  if (hit !== undefined) return fail('PROTECTED_PATH_CHANGED', `pull request changes protected path ${JSON.stringify(hit)}`);
  return pass(paths.length);
}

/** Read the PR's changed files (paginated by the gateway) and reject any protected path. */
export async function validateChangedPaths(gateway: GitHubGateway, pullRequestNumber: number): Promise<Validation<number>> {
  const files = await read('PR_INVALID', 'changed-file read failed', () => gateway.listChangedFiles(pullRequestNumber));
  if (!files.ok) return files;
  return checkChangedPaths(files.value);
}
