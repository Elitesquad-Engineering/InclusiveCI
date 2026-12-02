// Chromium launch with the manifest environment, the actually launched browser version, one fresh context and
// page per check, and crash, close, and disconnect detection.
import { chromium } from 'playwright';
import type { Browser, BrowserContext, Page } from 'playwright';
import { ConfigurationError } from './errors.ts';
import type { Manifest } from './manifest.ts';
import { SUPPORTED_BROWSER } from './registry.ts';

export type BrowserEnvironment = Manifest['environment'];

export interface LaunchOptions {
  /** Only for diagnostic mode (PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH); the caller enforces the mode rule. */
  executablePath?: string;
}

export interface LaunchedBrowser {
  readonly browser: Browser;
  /** browser.version() of the launched browser, for toolchain.browser.version. */
  readonly version: string;
  readonly environment: Readonly<BrowserEnvironment>;
  /** Closes the browser. Idempotent. */
  close(): Promise<void>;
}

export async function launchBrowser(environment: Readonly<BrowserEnvironment>, options: LaunchOptions = {}): Promise<LaunchedBrowser> {
  if (environment.browser.name !== SUPPORTED_BROWSER) {
    throw new ConfigurationError('UNSUPPORTED_BROWSER', `Only ${SUPPORTED_BROWSER} is supported.`);
  }
  let browser: Browser;
  try {
    browser = await chromium.launch({
      headless: true,
      ...(options.executablePath !== undefined ? { executablePath: options.executablePath } : {}),
    });
  } catch {
    throw new ConfigurationError('BROWSER_LAUNCH_FAILED', 'Chromium could not be launched.');
  }
  const version = browser.version();
  let closing: Promise<void> | undefined;
  return {
    browser,
    version,
    environment,
    close: () => {
      closing ??= browser.close().catch(() => undefined);
      return closing;
    },
  };
}

/** Runs fn with a launched browser and always closes it, also when fn throws. */
export async function withBrowser<T>(environment: Readonly<BrowserEnvironment>, fn: (launched: LaunchedBrowser) => Promise<T>,
  options: LaunchOptions = {}): Promise<T> {
  const launched = await launchBrowser(environment, options);
  try {
    return await fn(launched);
  } finally {
    await launched.close();
  }
}

export type PageHealth = 'ok' | 'crashed' | 'closed' | 'disconnected';

export interface CheckPage {
  readonly context: BrowserContext;
  readonly page: Page;
  /** 'crashed' wins over 'closed' and 'disconnected', because a crash is the root cause. */
  health(): PageHealth;
  /** Closes the context. Idempotent. */
  close(): Promise<void>;
}

/** A fresh context and page for one check, with the manifest viewport and locale. */
export async function newCheckPage(launched: LaunchedBrowser): Promise<CheckPage> {
  const { viewport, locale } = launched.environment;
  const context = await launched.browser.newContext({ viewport: { width: viewport.width, height: viewport.height }, locale });
  let crashed = false;
  let closed = false;
  let disconnected = !launched.browser.isConnected();
  const onDisconnect = (): void => {
    disconnected = true;
  };
  launched.browser.once('disconnected', onDisconnect);
  let page: Page;
  try {
    page = await context.newPage();
  } catch (error) {
    launched.browser.off('disconnected', onDisconnect);
    await context.close().catch(() => undefined);
    throw error;
  }
  page.once('crash', () => {
    crashed = true;
  });
  page.once('close', () => {
    closed = true;
  });
  let closing: Promise<void> | undefined;
  return {
    context,
    page,
    health: () => (crashed ? 'crashed' : disconnected ? 'disconnected' : closed || page.isClosed() ? 'closed' : 'ok'),
    close: () => {
      closing ??= (async () => {
        launched.browser.off('disconnected', onDisconnect);
        await context.close().catch(() => undefined);
      })();
      return closing;
    },
  };
}
