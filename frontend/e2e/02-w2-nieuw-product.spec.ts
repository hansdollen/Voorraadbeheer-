// implements: [W2, W1, AC58, AC54, AC55, AC57, T24] — P2 uploadt een factuur; de AI-regels zijn nog onbekend: nieuw product aanmaken, totaal wijkt 1,00 af -> bevestigen, boeken
import { expect, test, type Page } from '@playwright/test';
import { makePdf } from './fixtures';
import { assistantStatePath, setExtraction } from './support';

test.use({ storageState: assistantStatePath });

async function newProduct(page: Page, line: number, name: string, unit: string, perPack: string) {
  await page.locator(`#prod-${line}`).focus();
  await page.getByRole('option', { name: /^Nieuw product/ }).click();
  await page.locator(`#np-name-${line}`).fill(name);
  await page.locator(`#np-name-${line}`).blur();
  await page.locator(`#np-cat-${line}`).selectOption({ index: 1 });
  await page.locator(`#np-unit-${line}`).fill(unit);
  await page.locator(`#np-unit-${line}`).blur();
  await page.locator(`#upp-${line}`).fill(perPack);
  await page.locator(`#upp-${line}`).blur();
}

test('AC58 W2: nieuwe producten vanuit factuurregels; mismatch bevestigen; boeken; voorraad in S4', async ({ page, request }) => {
  await setExtraction(request, null); // standaardfactuur: 3 regels, 69,50 + 25,00 + 7,50 = 102,00 tegen totaal 101,00
  // de leverancier moet eerst bestaan (S7): zonder leverancier koppelt J2 de factuur niet en leert het systeem geen artikelen (DV31)
  await page.goto('/instellingen');
  await page.locator('#sup-name').fill('Henry Schein Dental');
  await page.getByRole('button', { name: 'Leverancier toevoegen' }).click();
  await expect(page.locator('.supplier', { hasText: 'Henry Schein Dental' })).toBeVisible();
  await page.goto('/facturen');
  await page.locator('#bestand').setInputFiles({ name: 'henry-schein.pdf', mimeType: 'application/pdf', buffer: makePdf('w2-eerste') });
  const row = page.locator('table tbody tr').first();
  await expect(row).toContainText('2026-118', { timeout: 60_000 });
  await expect(row).toContainText('Te controleren');
  await expect(row).toContainText('Henry Schein Dental');
  await row.getByRole('link').first().click();

  await expect(page.getByRole('region', { name: 'Factuurbestand' })).toBeVisible();
  await expect(page.locator('#qty-1')).toHaveValue('10');
  await expect(page.getByText('Totaal wijkt € 1,00 af van de regels')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Boeken' })).toBeDisabled();

  await newProduct(page, 1, 'Handschoenen nitril M', 'stuk', '100');
  await expect(page.locator('#upp-1-om')).toContainText('1.000');
  await newProduct(page, 2, 'Desinfectie 1L', 'flacon', '1');
  await expect(page.getByRole('button', { name: 'Boeken' })).toBeEnabled();

  // totaal klopt niet: bewust bevestigen
  await page.getByRole('button', { name: 'Boeken' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('Totaal klopt niet');
  await dialog.getByRole('button', { name: 'Toch boeken' }).click();
  await expect(page.getByText('Geboekt').first()).toBeVisible();

  // S4: voorraad is verhoogd, in nl-notatie
  await page.goto('/producten');
  await expect(page.locator('tbody tr', { hasText: 'Handschoenen nitril M' })).toContainText('1.000 stuk');
  await expect(page.locator('tbody tr', { hasText: 'Desinfectie 1L' })).toContainText('2 flacon');
});
