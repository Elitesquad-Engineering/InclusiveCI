// Pull-request state gate (Requirements 3.3, 3.4, 4.6).
// Requires the PR number to come from run.pull_requests, then reads fresh PR data: open, base ref main,
// current head.sha equal to run.head_sha (else STALE, checked before any compare call), and a merge base
// computed by the compare API. Every value returned here comes from GitHub, never from the artifact.
import type { GitHubGateway, WorkflowRun } from '../github/gateway.ts';
import { HEX40, fail, pass, read } from './result.ts';
import type { Validation } from './result.ts';

export const REQUIRED_BASE_REF = 'main';

export interface PullRequestFacts {
  pullRequestNumber: number;
  headSha: string;
  /** Current PR base SHA used as the compare base. */
  baseSha: string;
  /** Merge base of baseSha and headSha from the compare API. */
  mergeBaseSha: string;
}

/**
 * Validate the pull request behind a metadata-validated run. When `expectedPrNumber` is given it must be
 * listed in run.pull_requests; otherwise run.pull_requests must list exactly one PR.
 */
export async function validatePullRequest(
  gateway: GitHubGateway,
  run: WorkflowRun,
  expectedPrNumber?: number,
): Promise<Validation<PullRequestFacts>> {
  const listed = run.pull_requests.map(pr => pr.number);
  let number: number;
  if (expectedPrNumber !== undefined) {
    if (!listed.includes(expectedPrNumber)) return fail('PR_INVALID', `pull request #${expectedPrNumber} is not in run.pull_requests`);
    number = expectedPrNumber;
  } else {
    if (listed.length !== 1) return fail('PR_INVALID', `run.pull_requests must list exactly one pull request, got ${listed.length}`);
    number = listed[0]!;
  }

  const fetched = await read('PR_INVALID', 'pull request read failed', () => gateway.getPullRequest(number));
  if (!fetched.ok) return fetched;
  const pr = fetched.value;

  if (pr.number !== number) return fail('PR_INVALID', `pull request number ${pr.number} does not match #${number}`);
  if (pr.state !== 'open') return fail('PR_INVALID', `pull request must be open, got ${JSON.stringify(pr.state)}`);
  if (pr.base.ref !== REQUIRED_BASE_REF) return fail('PR_INVALID', `base ref must be ${REQUIRED_BASE_REF}, got ${JSON.stringify(pr.base.ref)}`);
  if (!HEX40.test(pr.head.sha) || !HEX40.test(pr.base.sha)) return fail('PR_INVALID', 'pull request head/base SHA must be 40-hex');
  if (pr.head.sha !== run.head_sha) return fail('STALE', 'pull request head.sha no longer equals run.head_sha');

  const compared = await read('PR_INVALID', 'compare read failed', () => gateway.compareCommits(pr.base.sha, pr.head.sha));
  if (!compared.ok) return compared;
  const mergeBaseSha = compared.value.mergeBaseSha;
  if (!HEX40.test(mergeBaseSha)) return fail('PR_INVALID', 'compare API merge base must be a 40-hex SHA');

  return pass({ pullRequestNumber: number, headSha: pr.head.sha, baseSha: pr.base.sha, mergeBaseSha });
}
