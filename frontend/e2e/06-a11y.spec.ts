// implements: [AC58, ux.a11y, S2, S3, S4, S7, S8, T24] — axe (WCAG 2.1 A/AA) per scherm: 0 serious/critical
import AxeBuilder from '@axe-core/playwright';
import { expect, test, type Page } from '@playwright/test';
import { ownerStatePath } from './support';

async function serious(page: Page) {
  const r = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze();
  return r.violations.filter((v) => v.impact === 'serious' || v.impact === 'critical').map((v) => `${v.id}: ${v.help} (${v.nodes.length}x) ${v.nodes[0]?.target.join(' ')}`);
}

test.describe('S8 zonder sessie', () => {
  for (const [name, path] of [['inloggen', '/inloggen'], ['wachtwoord vergeten', '/wachtwoord-vergeten'], ['uitnodiging', '/uitnodiging?token=x'], ['reset', '/reset?token=x']] as const) {
    test(`AC58 axe ${name}`, async ({ page }) => {
      await page.goto(path);
      await expect(page.locator('main h1')).toBeVisible();
      expect(await serious(page)).toEqual([]);
    });
  }
});

test.describe('ingelogd als P1', () => {
  test.use({ storageState: ownerStatePath });

  test('AC58 axe S2 facturen, S3 controleren, S4 producten en detail, S7 instellingen', async ({ page }) => {
    await page.goto('/facturen');
    await expect(page.locator('table tbody tr').first()).toBeVisible();
    expect.soft(await serious(page), 'S2 facturen').toEqual([]);

    await page.locator('table tbody tr', { hasText: '2026-130' }).getByRole('link').first().click();
    await expect(page.getByRole('region', { name: 'Factuurbestand' })).toBeVisible();
    await expect(page.getByText('Geboekt').first()).toBeVisible();
    expect.soft(await serious(page), 'S3 controleren (geboekt)').toEqual([]);

    await page.goto('/producten');
    await expect(page.locator('table tbody tr').first()).toBeVisible();
    expect.soft(await serious(page), 'S4 producten').toEqual([]);

    await page.locator('table tbody tr').first().getByRole('link').click();
    await expect(page.locator('#naam')).toBeVisible();
    await expect(page.locator('table.articles')).toBeVisible();
    expect.soft(await serious(page), 'S4 productdetail').toEqual([]);

    await page.goto('/instellingen');
    await expect(page.locator('table.users')).toBeVisible();
    await expect(page.locator('table.activity')).toBeVisible();
    expect.soft(await serious(page), 'S7 instellingen').toEqual([]);
  });

  test('AC58 axe S3 met openstaande regels en dialoog', async ({ page, request }) => {
    // een factuur in needs_review: zelfde stack, nieuwe upload met standaardantwoord
    const { setExtraction } = await import('./support');
    const { makePdf } = await import('./fixtures');
    await setExtraction(request, null);
    await page.goto('/facturen');
    await page.locator('#bestand').setInputFiles({ name: 'a11y.pdf', mimeType: 'application/pdf', buffer: makePdf('a11y') });
    const row = page.locator('table tbody tr', { hasText: '2026-118' }).first();
    await expect(row).toContainText('Te controleren', { timeout: 60_000 });
    await row.getByRole('link').first().click();
    await expect(page.locator('#qty-1')).toBeVisible();
    expect.soft(await serious(page), 'S3 controleren (te controleren)').toEqual([]);
    await page.getByRole('button', { name: 'Afwijzen' }).click();
    await expect(page.getByRole('dialog')).toBeVisible();
    expect.soft(await serious(page), 'S3 dialoog').toEqual([]);
  });
});
