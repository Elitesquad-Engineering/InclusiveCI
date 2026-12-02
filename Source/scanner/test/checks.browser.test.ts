// Real Chromium against the production harness built by src/build.ts from the current HEAD commit: axe state
// preparation, scoped axe checks, and the three keyboard scenarios. Every check uses a fresh context and page.
// Runs `npm ci` for the harness from a fresh npm cache (network access to the npm registry is required).
import { after, before, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { runAxeCheck } from '../src/axe.ts';
import type { AxeCheckOutcome } from '../src/axe.ts';
import { buildCandidate } from '../src/build.ts';
import type { CandidateBuild } from '../src/build.ts';
import { launchBrowser, newCheckPage } from '../src/browser.ts';
import type { CheckPage, LaunchedBrowser } from '../src/browser.ts';
import { DEFAULT_TIMEOUTS, TAB_BOUND } from '../src/config.ts';
import { DEFAULT_REGISTRIES } from '../src/default-registries.ts';
import { loadTrustedManifest } from '../src/manifest.ts';
import { observe } from '../src/observe.ts';
import { componentSelector, preparePage, stateUrl } from '../src/prepare.ts';
import { findRepositoryRoot, gitEnv, installedPackageVersion, resolveAxeCoreVersion } from '../src/provenance.ts';
import { stateKey } from '../src/registry.ts';
import type { KeyboardScenario, ScenarioContext } from '../src/registry.ts';
import { runScenarioCheck } from '../src/scenarios/index.ts';
import type { ScenarioCheckOutcome } from '../src/scenarios/index.ts';
import { startStaticServer } from '../src/server.ts';
import type { StaticServer } from '../src/server.ts';

const { manifest } = loadTrustedManifest();
const repoRoot = findRepositoryRoot();
const headSha = execFileSync('git', ['rev-parse', '--verify', 'HEAD^{commit}'], { cwd: repoRoot, encoding: 'utf8', env: gitEnv() }).trim();
const component = (id: string) => manifest.components.find(c => c.componentId === id)!;
const axeVersions: string[] = [];

let build: CandidateBuild;
let harness: StaticServer;
let launched: LaunchedBrowser;

before(async () => {
  build = await buildCandidate({ repoRoot, commitSha: headSha, applicationPath: manifest.application.path });
  harness = await startStaticServer(build.distDir);
  launched = await launchBrowser(manifest.environment);
  console.log(`measured: browser.version()=${launched.version} commit=${headSha} distTreeHash=${build.distTreeHash}`);
});

after(async () => {
  await launched?.close();
  await harness?.close();
  await build?.cleanup();
});

/** Fresh context and page, prepared (navigation, readiness, presence) for the component at the URL. */
async function preparedPage(url: string, componentId: string): Promise<CheckPage> {
  const checkPage = await newCheckPage(launched);
  const prepared = await preparePage(checkPage, {
    url: stateUrl(harness.url, url), readinessSelector: manifest.application.readinessSelector, componentId,
    stableTargets: component(componentId).stableTargets, timeouts: DEFAULT_TIMEOUTS,
  });
  assert.deepEqual(prepared, { ok: true }, `${componentId} at ${url}`);
  return checkPage;
}

async function axeCheck(url: string, componentId: string, stateId: string): Promise<AxeCheckOutcome> {
  const checkPage = await preparedPage(url, componentId);
  try {
    const outcome = await runAxeCheck(checkPage, {
      componentId, stateId, stableTargets: component(componentId).stableTargets,
      preparation: DEFAULT_REGISTRIES.preparations.get(stateKey(componentId, stateId))!, timeouts: DEFAULT_TIMEOUTS,
    });
    if (outcome.status !== 'ERROR') axeVersions.push(outcome.testEngineVersion);
    return outcome;
  } finally {
    await checkPage.close();
  }
}

function scenarioContext(componentId: string, stateId: string, scenarioId: string): ScenarioContext {
  const decl = component(componentId).states.find(s => s.stateId === stateId)!.keyboardScenarios.find(s => s.scenarioId === scenarioId)!;
  return { componentId, stateId, stableTargetId: decl.stableTargetId, componentSelector: componentSelector(componentId),
    timeouts: DEFAULT_TIMEOUTS, tabBound: { ...TAB_BOUND } };
}

const SCENARIO_STATES = {
  'payment-button-keyboard-activation': ['payment-button', 'default'],
  'tooltip-keyboard-open': ['help-tooltip', 'tooltip-open'],
  'modal-focus-contained': ['confirmation-modal', 'modal-open'],
} as const;

async function scenarioCheck(url: string, scenarioId: keyof typeof SCENARIO_STATES,
  during?: (checkPage: CheckPage) => void, scenario?: KeyboardScenario): Promise<ScenarioCheckOutcome> {
  const [componentId, stateId] = SCENARIO_STATES[scenarioId];
  const checkPage = await preparedPage(url, componentId);
  try {
    during?.(checkPage);
    return await runScenarioCheck(checkPage, scenario ?? DEFAULT_REGISTRIES.scenarios.get(scenarioId)!,
      scenarioContext(componentId, stateId, scenarioId));
  } finally {
    await checkPage.close();
  }
}

const findingSummary = (o: AxeCheckOutcome) => o.status === 'ERROR' ? o.error
  : o.findings.map(f => `${f.ruleId}->${f.targetMapping}:${f.targetMapping === 'DECLARED' ? f.stableTargetId : f.selector}#${f.occurrence}(${f.impact})`);

describe('keyboard scenarios', () => {
  for (const scenarioId of Object.keys(SCENARIO_STATES) as Array<keyof typeof SCENARIO_STATES>) {
    test(`${scenarioId} passes on /?fixture=baseline`, async () => {
      const outcome = await scenarioCheck('/?fixture=baseline', scenarioId);
      console.log(`observed: baseline ${scenarioId} -> ${JSON.stringify(outcome)}`);
      assert.deepEqual(outcome, { status: 'PASSED' });
    });
  }

  test('tooltip-keyboard-open (Tab only) is FAILED on /?fixture=tooltip-keyboard', async () => {
    const outcome = await scenarioCheck('/?fixture=tooltip-keyboard', 'tooltip-keyboard-open');
    console.log(`observed: tooltip-keyboard tooltip-keyboard-open -> ${JSON.stringify(outcome)}`);
    assert.equal(outcome.status, 'FAILED');
    assert.ok(outcome.status === 'FAILED' && outcome.expected.length > 0 && outcome.observed.length > 0);
    assert.match(outcome.status === 'FAILED' ? outcome.observed : '', /tooltip-trigger was focused/);
  });

  test('modal-focus-contained is FAILED on /?fixture=modal-focus, observed naming outside-dialog', async () => {
    const outcome = await scenarioCheck('/?fixture=modal-focus', 'modal-focus-contained');
    console.log(`observed: modal-focus modal-focus-contained -> ${JSON.stringify(outcome)}`);
    assert.equal(outcome.status, 'FAILED');
    assert.ok(outcome.status === 'FAILED' && outcome.expected.length > 0);
    assert.match(outcome.status === 'FAILED' ? outcome.observed : '', /outside-dialog/);
  });

  test('a scenario whose page is closed mid-run is ERROR, not FAILED', async () => {
    // On the broken tooltip the scenario waits for a tooltip that never appears; closing the page during that wait
    // must not be converted into an unsatisfied observation.
    const outcome = await scenarioCheck('/?fixture=tooltip-keyboard', 'tooltip-keyboard-open',
      checkPage => { setTimeout(() => void checkPage.page.close(), 400); });
    console.log(`observed: closed mid-run -> ${JSON.stringify(outcome)}`);
    assert.equal(outcome.status, 'ERROR');
    assert.equal(outcome.status === 'ERROR' && outcome.error.code, 'PAGE_CRASHED');
  });

  test('an exception thrown by a scenario is ERROR CHECK_EXCEPTION', async () => {
    const throwing: KeyboardScenario = { scenarioId: 'payment-button-keyboard-activation', description: 'throws',
      run: async () => { throw new Error('injected'); } };
    const outcome = await scenarioCheck('/?fixture=baseline', 'payment-button-keyboard-activation', undefined, throwing);
    assert.deepEqual(outcome, { status: 'ERROR', error: { code: 'CHECK_EXCEPTION', message: 'Unexpected Error during the check.' } });
  });

  test('a scenario exceeding the per-check timeout is ERROR CHECK_TIMEOUT', async () => {
    const [componentId, stateId] = SCENARIO_STATES['tooltip-keyboard-open'];
    const checkPage = await preparedPage('/?fixture=tooltip-keyboard', componentId);
    try {
      const ctx = { ...scenarioContext(componentId, stateId, 'tooltip-keyboard-open'), timeouts: { ...DEFAULT_TIMEOUTS, checkMs: 300 } };
      const outcome = await runScenarioCheck(checkPage, DEFAULT_REGISTRIES.scenarios.get('tooltip-keyboard-open')!, ctx);
      assert.equal(outcome.status === 'ERROR' && outcome.error.code, 'CHECK_TIMEOUT');
    } finally {
      await checkPage.close();
    }
  });
});

describe('axe state preparation and axe checks', () => {
  for (const fixture of ['baseline', 'tooltip-keyboard']) {
    test(`tooltip-open preparation hovers and confirms a visible tooltip before axe on /?fixture=${fixture}`, async () => {
      const checkPage = await preparedPage(`/?fixture=${fixture}`, 'help-tooltip');
      try {
        const prep = DEFAULT_REGISTRIES.preparations.get('help-tooltip/tooltip-open')!;
        const ctx = { componentId: 'help-tooltip', stateId: 'tooltip-open', componentSelector: componentSelector('help-tooltip'), timeouts: DEFAULT_TIMEOUTS };
        assert.deepEqual(await prep.prepare(checkPage.page, ctx), { reached: true });
        assert.equal(await checkPage.page.locator('[data-component-id="help-tooltip"] [role="tooltip"]').isVisible(), true);
      } finally {
        await checkPage.close();
      }
      const outcome = await axeCheck(`/?fixture=${fixture}`, 'help-tooltip', 'tooltip-open');
      console.log(`observed: ${fixture} help-tooltip/tooltip-open axe -> ${outcome.status} ${JSON.stringify(findingSummary(outcome))}`);
      assert.notEqual(outcome.status, 'ERROR', 'preparation never reports this fixture as an error');
    });
  }

  test('modal-open preparation succeeds on /?fixture=modal-focus and /?fixture=baseline', async () => {
    for (const fixture of ['modal-focus', 'baseline']) {
      const outcome = await axeCheck(`/?fixture=${fixture}`, 'confirmation-modal', 'modal-open');
      console.log(`observed: ${fixture} confirmation-modal/modal-open axe -> ${outcome.status} ${JSON.stringify(findingSummary(outcome))}`);
      assert.notEqual(outcome.status, 'ERROR', fixture);
    }
  });

  test('axe reports button-name on payment-button for /?fixture=button-name', async () => {
    const outcome = await axeCheck('/?fixture=button-name', 'payment-button', 'default');
    console.log(`observed: button-name payment-button/default axe -> ${outcome.status} ${JSON.stringify(findingSummary(outcome))}`);
    assert.equal(outcome.status, 'FAILED');
    assert.ok(outcome.status === 'FAILED' && outcome.findings.some(f =>
      f.ruleId === 'button-name' && f.targetMapping === 'DECLARED' && f.stableTargetId === 'payment-button'));
  });

  test('axe reports label on email-input for /?fixture=field-label', async () => {
    const outcome = await axeCheck('/?fixture=field-label', 'email-field', 'default');
    console.log(`observed: field-label email-field/default axe -> ${outcome.status} ${JSON.stringify(findingSummary(outcome))}`);
    assert.equal(outcome.status, 'FAILED');
    assert.ok(outcome.status === 'FAILED' && outcome.findings.some(f =>
      f.ruleId === 'label' && f.targetMapping === 'DECLARED' && f.stableTargetId === 'email-input'));
  });

  test('axe is scoped to the component: field-label findings do not appear for payment-button', async () => {
    const outcome = await axeCheck('/?fixture=field-label', 'payment-button', 'default');
    assert.deepEqual(outcome.status === 'ERROR' ? outcome : outcome.findings, []);
  });

  test('baseline axe checks pass for every non-legacy state', async () => {
    for (const [componentId, stateId] of [['payment-button', 'default'], ['email-field', 'default'], ['help-tooltip', 'default'],
      ['confirmation-modal', 'default']] as const) {
      const outcome = await axeCheck('/?fixture=baseline', componentId, stateId);
      assert.equal(outcome.status, 'PASSED', `${componentId}/${stateId} ${JSON.stringify(findingSummary(outcome))}`);
    }
  });

  test('two runs of the same check produce identical normalized findings', async () => {
    const first = await axeCheck('/?fixture=button-name', 'payment-button', 'default');
    const second = await axeCheck('/?fixture=button-name', 'payment-button', 'default');
    assert.ok(first.status === 'FAILED' && second.status === 'FAILED');
    assert.deepEqual(second.findings, first.findings);
  });

  test('an axe check on a closed page is ERROR, not PASSED', async () => {
    const checkPage = await preparedPage('/?fixture=baseline', 'payment-button');
    await checkPage.page.close();
    const outcome = await runAxeCheck(checkPage, { componentId: 'payment-button', stateId: 'default',
      stableTargets: component('payment-button').stableTargets,
      preparation: DEFAULT_REGISTRIES.preparations.get('payment-button/default')!, timeouts: DEFAULT_TIMEOUTS });
    await checkPage.close();
    assert.deepEqual(outcome, { status: 'ERROR', error: { code: 'PAGE_CRASHED', message: 'The page is closed.' } });
  });

  test('an unmet preparation postcondition is ERROR STATE_NOT_REACHED', async () => {
    // A preparation whose postcondition does not hold must never let axe run or report PASSED.
    const checkPage = await preparedPage('/?fixture=baseline', 'help-tooltip');
    try {
      const outcome = await runAxeCheck(checkPage, { componentId: 'help-tooltip', stateId: 'tooltip-open', stableTargets: ['tooltip-trigger'],
        preparation: { componentId: 'help-tooltip', stateId: 'tooltip-open', description: 'never reached',
          prepare: async () => ({ reached: false, reason: 'postcondition not met' }) }, timeouts: DEFAULT_TIMEOUTS });
      assert.deepEqual(outcome, { status: 'ERROR', error: { code: 'STATE_NOT_REACHED', message: 'postcondition not met' } });
    } finally {
      await checkPage.close();
    }
  });

  test('every axe analysis reported the installed axe-core version (provenance check)', () => {
    assert.ok(axeVersions.length > 0);
    const installed = installedPackageVersion('axe-core');
    assert.deepEqual(resolveAxeCoreVersion(axeVersions, installed), { version: installed, source: 'testEngine' });
    console.log(`measured: axe testEngine.version=${[...new Set(axeVersions)].join(',')} over ${axeVersions.length} analyses; installed axe-core=${installed}`);
  });
});

describe('fresh context per check', () => {
  test('a dialog and tooltip left open in one context are not open in the next', async () => {
    const first = await preparedPage('/?fixture=baseline', 'confirmation-modal');
    const ctx = (componentId: string, stateId: string) => ({ componentId, stateId, componentSelector: componentSelector(componentId), timeouts: DEFAULT_TIMEOUTS });
    assert.deepEqual(await DEFAULT_REGISTRIES.preparations.get('confirmation-modal/modal-open')!.prepare(first.page, ctx('confirmation-modal', 'modal-open')), { reached: true });
    try {
      const second = await preparedPage('/?fixture=baseline', 'help-tooltip');
      try {
        assert.deepEqual(await DEFAULT_REGISTRIES.preparations.get('help-tooltip/tooltip-open')!.prepare(second.page, ctx('help-tooltip', 'tooltip-open')), { reached: true });
        const third = await preparedPage('/?fixture=baseline', 'confirmation-modal');
        try {
          assert.notEqual(third.context, first.context);
          assert.equal(await third.page.locator('dialog[open]').count(), 0, 'no dialog open in a fresh context');
          assert.equal(await third.page.locator('[role="tooltip"]').count(), 0, 'no tooltip open in a fresh context');
          const stillOpen = await observe({ kind: 'locator', locator: first.page.locator('dialog[open]').first(), state: 'attached' }, 500);
          assert.equal(stillOpen, true, 'the first context really left its dialog open');
        } finally {
          await third.close();
        }
      } finally {
        await second.close();
      }
    } finally {
      await first.close();
    }
  });
});
