// Smoke test: the pinned Playwright launches Chromium and the pinned axe-core runs in it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { chromium } from 'playwright';
import { AxeBuilder } from '@axe-core/playwright';

const require = createRequire(import.meta.url);
const installedAxeVersion = (JSON.parse(readFileSync(require.resolve('axe-core/package.json'), 'utf8')) as { version: string }).version;

test('Chromium launches and axe on a blank page reports the installed axe-core version', async () => {
  const browser = await chromium.launch();
  try {
    const browserVersion = browser.version();
    assert.match(browserVersion, /^\d+\.\d+\.\d+\.\d+$/);
    const context = await browser.newContext();
    const page = await context.newPage();
    await page.setContent('<!doctype html><html lang="en"><head><title>blank</title></head><body><main></main></body></html>');
    const results = await new AxeBuilder({ page }).analyze();
    assert.equal(results.testEngine.version, installedAxeVersion);
    console.log(`measured: browser.version()=${browserVersion} axe testEngine.version=${results.testEngine.version} installed axe-core=${installedAxeVersion}`);
    await context.close();
  } finally {
    await browser.close();
  }
});
