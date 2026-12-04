// implements: [W7, AC58, T24] — P1 draait de fout geboekte factuur van merk C terug; voorraad terug; P2 ziet geen knop
import { expect, test } from '@playwright/test';
import { assistantStatePath, ownerStatePath } from './support';

test('AC58 W7: alleen de praktijkhouder kan terugdraaien; tegenboeking haalt de voorraad terug', async ({ browser }) => {
  // P2 ziet de knop niet
  const a = await browser.newContext({ storageState: assistantStatePath });
  const ap = await a.newPage();
  await ap.goto('/facturen');
  await ap.locator('table tbody tr', { hasText: '2026-140' }).getByRole('link').first().click();
  await expect(ap.getByText('Geboekt').first()).toBeVisible();
  await expect(ap.getByRole('button', { name: 'Terugdraaien' })).toHaveCount(0);
  await a.close();

  const o = await browser.newContext({ storageState: ownerStatePath });
  const page = await o.newPage();
  await page.goto('/facturen');
  await page.locator('table tbody tr', { hasText: '2026-140' }).getByRole('link').first().click();
  await page.getByRole('button', { name: 'Terugdraaien' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('button', { name: 'Terugdraaien' }).click();
  await expect(dialog.getByRole('alert')).toContainText('reden'); // reden verplicht
  await dialog.getByLabel('Reden').fill('Dubbel geboekt via foto en PDF');
  await dialog.getByRole('button', { name: 'Terugdraaien' }).click();
  await expect(page.getByText('Teruggedraaid').first()).toBeVisible();

  await page.goto('/producten');
  await expect(page.locator('tbody tr', { hasText: 'Handschoenen nitril M' })).toContainText('1.500 stuk');
  await o.close();
});
