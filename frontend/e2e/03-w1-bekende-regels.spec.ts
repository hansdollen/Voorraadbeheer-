// implements: [W1, AC58, AC40, T24] — tweede factuur van dezelfde leverancier: artikelnummers zijn geleerd (auto), som klopt, boeken zonder omweg
import { expect, test } from '@playwright/test';
import { invoiceDoc, makePdf } from './fixtures';
import { assistantStatePath, setExtraction } from './support';

test.use({ storageState: assistantStatePath });

test('AC58 W1: bekende artikelen worden vanzelf gekoppeld en omgerekend; boeken verhoogt de voorraad', async ({ page, request }) => {
  await setExtraction(request, invoiceDoc({ number: '2026-130', lines: [
    { description: 'Handschoenen nitril M doos 100', sku: '9008123', qty: 5, unit: 'doos', priceCents: 695 },
    { description: 'Desinfectie 1L flacon', sku: '4455', qty: 1, unit: 'flacon', priceCents: 1250 },
  ] }));
  await page.goto('/facturen');
  await page.locator('#bestand').setInputFiles({ name: 'tweede.pdf', mimeType: 'application/pdf', buffer: makePdf('w1-tweede') });
  const row = page.locator('table tbody tr', { hasText: '2026-130' });
  await expect(row).toContainText('Te controleren', { timeout: 60_000 });
  await row.getByRole('link').first().click();

  await expect(page.locator('.badge-match').first()).toHaveText('auto');
  await expect(page.locator('#upp-1')).toHaveValue('100');
  await expect(page.locator('#upp-1-om')).toContainText('500');
  await expect(page.getByRole('button', { name: 'Boeken' })).toBeEnabled();
  await page.getByRole('button', { name: 'Boeken' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await expect(page.getByText('Geboekt').first()).toBeVisible();

  await page.goto('/producten');
  await expect(page.locator('tbody tr', { hasText: 'Handschoenen nitril M' })).toContainText('1.500 stuk');
  await expect(page.locator('tbody tr', { hasText: 'Desinfectie 1L' })).toContainText('3 flacon');
});
