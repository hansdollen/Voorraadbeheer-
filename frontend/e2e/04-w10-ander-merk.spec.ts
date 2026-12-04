// implements: [W10, AC58, AC56, DR6, T24] — ander merk, onbekend artikelnummer: AI stelt een bestaand product voor (0,78); P2 bevestigt en vult de verpakking in
import { expect, test } from '@playwright/test';
import { invoiceDoc, makePdf } from './fixtures';
import { assistantStatePath, setExtraction } from './support';

test.use({ storageState: assistantStatePath });

test('AC58 W10: AI-voorstel bevestigen, verpakkingsgrootte invullen, boeken op het bestaande product', async ({ page, request }) => {
  const products = (await (await page.request.get('/api/products?q=nitril')).json()) as { items: { id: string; name: string }[] };
  const nitril = products.items.find((p) => p.name === 'Handschoenen nitril M');
  expect(nitril, 'product uit W2 bestaat').toBeTruthy();
  await setExtraction(request, invoiceDoc({ number: '2026-140', lines: [
    { description: 'Nitril handschoen M doos 200 st merk C', sku: 'C-200', qty: 2, unit: 'doos', priceCents: 1190, match: { productId: nitril!.id, confidence: 0.78 } },
  ] }));
  await page.goto('/facturen');
  await page.locator('#bestand').setInputFiles({ name: 'merk-c.pdf', mimeType: 'application/pdf', buffer: makePdf('w10-merk-c') });
  const row = page.locator('table tbody tr', { hasText: '2026-140' });
  await expect(row).toContainText('Te controleren', { timeout: 60_000 });
  await row.getByRole('link').first().click();

  await expect(page.locator('.badge-match').first()).toContainText('AI 78%');
  await expect(page.locator('#prod-1')).toHaveValue('Handschoenen nitril M');
  // de AI geeft geen verpakkingsgrootte (spec-gat, DV29): boeken is geblokkeerd tot P2 die invult
  await expect(page.getByRole('button', { name: 'Boeken' })).toBeDisabled();
  await expect(page.getByText('Regel 1: vul aantal per verpakking in')).toBeVisible();
  await page.locator('#upp-1').fill('200');
  await page.locator('#upp-1').blur();
  await expect(page.locator('#upp-1-om')).toContainText('400');
  await page.getByRole('button', { name: 'Boeken' }).click();
  await expect(page.getByText('Geboekt').first()).toBeVisible();

  await page.goto('/producten');
  await expect(page.locator('tbody tr', { hasText: 'Handschoenen nitril M' })).toContainText('1.900 stuk');
  await expect(page.locator('tbody tr', { hasText: 'Handschoenen nitril M' })).toHaveCount(1); // geen nieuw product aangemaakt
});
