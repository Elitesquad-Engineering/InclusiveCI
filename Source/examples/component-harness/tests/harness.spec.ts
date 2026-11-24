import { expect, test, type Page } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';

async function scan(page: Page) {
  return (await new AxeBuilder({ page }).analyze()).violations;
}

test('baseline default state has no detected axe violations', async ({ page }) => {
  await page.goto('/');
  await expect(page.locator('html')).toHaveAttribute('data-harness-ready', 'true');
  expect(await scan(page)).toEqual([]);
});

test('button supports Enter and Space', async ({ page }) => {
  await page.goto('/');
  // Focus is set to isolate activation. Sequential reachability is tested separately.
  await page.getByTestId('payment-button').focus();
  await page.keyboard.press('Enter');
  await page.keyboard.press('Space');
  await expect(page.getByTestId('payment-status')).toHaveText('Payments triggered: 2');
});

test('payment button is reachable by sequential Tab navigation', async ({ page }) => {
  await page.goto('/');
  for (let i = 0; i < 12; i++) {
    await page.keyboard.press('Tab');
    if (await page.getByTestId('payment-button').evaluate(el => el === document.activeElement)) return;
  }
  throw new Error('Payment button was not reachable in the expected tab sequence');
});

test('detects missing button name without relying on its accessible name as identity', async ({ page }) => {
  await page.goto('/?fixture=button-name');
  const violations = await scan(page);
  expect(violations.some(v => v.id === 'button-name')).toBe(true);
});

test('detects missing field label', async ({ page }) => {
  await page.goto('/?fixture=field-label');
  expect((await scan(page)).some(v => v.id === 'label')).toBe(true);
});

test('tooltip opens on keyboard focus and Escape dismisses it', async ({ page }) => {
  await page.goto('/');
  await page.getByTestId('tooltip-trigger').focus();
  await expect(page.getByRole('tooltip')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('tooltip')).toHaveCount(0);
});

test('broken tooltip fixture does not open from keyboard focus', async ({ page }) => {
  await page.goto('/?fixture=tooltip-keyboard');
  await page.getByTestId('tooltip-trigger').focus();
  await expect(page.getByRole('tooltip')).toHaveCount(0);
});

test('modal contains keyboard focus and restores it after Escape', async ({ page }) => {
  await page.goto('/');
  await page.getByTestId('modal-trigger').click();
  const dialog = page.getByRole('dialog');
  await expect(dialog.getByRole('button', { name: 'Cancel' })).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(dialog.getByRole('button', { name: 'Confirm', exact: true })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(dialog.getByRole('button', { name: 'Cancel' })).toBeFocused();
  expect(await scan(page)).toEqual([]);
  await page.keyboard.press('Escape');
  await expect(dialog).not.toBeVisible();
  await expect(page.getByTestId('modal-trigger')).toBeFocused();
});

test('broken modal allows focus to leave the dialog', async ({ page }) => {
  await page.goto('/?fixture=modal-focus');
  await page.getByTestId('modal-trigger').click();
  await page.keyboard.press('Tab');
  await page.keyboard.press('Tab');
  await expect(page.getByTestId('outside-dialog')).toBeFocused();
});

test('legacy fixture preserves a known unlabeled input alongside a new defect', async ({ page }) => {
  await page.goto('/?legacy=1');
  expect((await scan(page)).some(v => v.id === 'label')).toBe(true);
  await page.goto('/?fixture=button-name&legacy=1');
  const rules = (await scan(page)).map(v => v.id);
  expect(rules).toContain('label');
  expect(rules).toContain('button-name');
});

test('wrapper keeps stable target; missing-target removes it explicitly', async ({ page }) => {
  await page.goto('/?fixture=wrapper');
  await expect(page.getByTestId('payment-button')).toHaveAccessibleName('Pay now');
  expect(await scan(page)).toEqual([]);
  await page.goto('/?fixture=missing-target');
  await expect(page.getByTestId('payment-button')).toHaveCount(0);
});
