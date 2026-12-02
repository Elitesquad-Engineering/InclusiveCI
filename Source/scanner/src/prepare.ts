// Page preparation (one stage): navigate, bounded readiness wait, then one presence check of the component root and
// every declared stable target. Interaction-only elements (tooltip, dialog) are not stable targets and are never
// checked here. Failures are classified, never thrown: a target that cannot be prepared is not a pass.
import { errors } from 'playwright';
import type { CheckPage } from './browser.ts';
import type { Timeouts } from './registry.ts';

export type PrepareFailureCode = 'NAVIGATION_FAILED' | 'READINESS_TIMEOUT' | 'TARGET_MISSING' | 'PAGE_CRASHED';

export type PrepareOutcome =
  | { ok: true }
  | { ok: false; code: PrepareFailureCode; message: string; missingTargets?: string[] };

export interface PrepareRequest {
  /** Absolute URL of the state route (or self-test URL). */
  url: string;
  readinessSelector: string;
  componentId: string;
  stableTargets: readonly string[];
  timeouts: Pick<Timeouts, 'navigationMs' | 'readinessMs'>;
}

export function componentSelector(componentId: string): string {
  return `[data-component-id="${componentId.replace(/["\\]/g, '\\$&')}"]`;
}

/** Resolves a manifest route or self-test URL against the served base URL. Must stay on the same origin. */
export function stateUrl(baseUrl: string, route: string): string {
  const base = new URL(baseUrl);
  const url = new URL(route, base);
  if (url.origin !== base.origin || !route.startsWith('/')) throw new TypeError('State route must be a same-origin absolute path.');
  return url.href;
}

function pageGone(checkPage: CheckPage): PrepareOutcome | null {
  const health = checkPage.health();
  return health === 'ok' ? null : { ok: false, code: 'PAGE_CRASHED', message: `The page is ${health}.` };
}

/** Short, path-free summary of a Playwright navigation error (for example net::ERR_CONNECTION_REFUSED). */
function navigationReason(error: unknown): string {
  if (error instanceof errors.TimeoutError) return 'timeout';
  const match = /net::ERR_[A-Z_]+/.exec(error instanceof Error ? error.message : '');
  return match?.[0] ?? 'navigation error';
}

export async function preparePage(checkPage: CheckPage, request: PrepareRequest): Promise<PrepareOutcome> {
  const { page } = checkPage;
  try {
    const response = await page.goto(request.url, { waitUntil: 'load', timeout: request.timeouts.navigationMs });
    if (response !== null && !response.ok()) {
      return { ok: false, code: 'NAVIGATION_FAILED', message: `Navigation returned HTTP ${response.status()}.` };
    }
  } catch (error) {
    return pageGone(checkPage) ?? { ok: false, code: 'NAVIGATION_FAILED', message: `Navigation failed (${navigationReason(error)}).` };
  }

  try {
    await page.waitForSelector(request.readinessSelector, { state: 'attached', timeout: request.timeouts.readinessMs });
  } catch (error) {
    const gone = pageGone(checkPage);
    if (gone !== null) return gone;
    if (error instanceof errors.TimeoutError) {
      return { ok: false, code: 'READINESS_TIMEOUT', message: `Readiness selector not present within ${request.timeouts.readinessMs} ms.` };
    }
    return { ok: false, code: 'PAGE_CRASHED', message: 'The page failed while waiting for readiness.' };
  }

  let presence: { root: boolean; missing: string[] };
  try {
    presence = await page.evaluate(({ rootSelector, targets }) => {
      // Runs in the page. The scanner's tsconfig has no DOM lib, so the two globals used are typed minimally here.
      interface Queryable { querySelector(selector: string): Queryable | null }
      const g = globalThis as unknown as { document: Queryable; CSS: { escape(value: string): string } };
      const root = g.document.querySelector(rootSelector);
      if (root === null) return { root: false, missing: [...targets] };
      const missing = targets.filter(id => root.querySelector(`[data-testid="${g.CSS.escape(id)}"]`) === null);
      return { root: true, missing };
    }, { rootSelector: componentSelector(request.componentId), targets: [...request.stableTargets] });
  } catch {
    return pageGone(checkPage) ?? { ok: false, code: 'PAGE_CRASHED', message: 'The presence check could not run in the page.' };
  }
  if (!presence.root) {
    return { ok: false, code: 'TARGET_MISSING', message: `Component root ${request.componentId} is missing.`, missingTargets: presence.missing };
  }
  if (presence.missing.length > 0) {
    return { ok: false, code: 'TARGET_MISSING', message: `Stable targets missing: ${presence.missing.join(', ')}.`, missingTargets: presence.missing };
  }
  return { ok: true };
}
