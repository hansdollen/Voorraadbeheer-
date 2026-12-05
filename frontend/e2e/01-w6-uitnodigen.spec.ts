// implements: [W6, AC58, AC15, AC16, T24] — P1 logt in met MFA, nodigt een assistent uit (R2); die zet een wachtwoord, stelt MFA in en ziet de app
import { expect, test } from '@playwright/test';
import { login, loginOwner, mailsTo, ownerStatePath, assistantStatePath, stateDir } from './support';

const ASSISTANT = { name: 'Anna Assistent', email: `assistent-${Date.now()}@e2e.test`, password: 'Tandarts-Fiets-Wolk-2026' };

test('AC58 W6: uitnodigen als R1, link uit de mail, wachtwoord + MFA, inloggen als R2', async ({ page, browser, request }) => {
  stateDir();
  // P1: eerste keer inloggen = MFA instellen (sleutel staat als tekst op het scherm)
  await loginOwner(page);
  await expect(page.getByRole('link', { name: /Facturen/ })).toBeVisible();
  await page.context().storageState({ path: ownerStatePath });

  // uitnodigen op S7
  await page.goto('/instellingen');
  await page.locator('#inv-name').fill(ASSISTANT.name);
  await page.locator('#inv-email').fill(ASSISTANT.email);
  await page.locator('#inv-role').selectOption('R2');
  await page.getByRole('button', { name: 'Uitnodigen' }).click();
  await expect(page.locator('table.users')).toContainText(ASSISTANT.name);
  await expect(page.locator('table.users')).toContainText('Uitgenodigd');

  // mail met link (72 uur geldig) -> nieuwe browsersessie van de assistent
  await expect.poll(async () => (await mailsTo(request, ASSISTANT.email)).length).toBeGreaterThan(0);
  const body = (await mailsTo(request, ASSISTANT.email))[0]!.body;
  const link = body.match(/https?:\/\/[^\s"<>]+uitnodiging[^\s"<>]*/)?.[0];
  expect(link, 'uitnodigingslink in de mail').toBeTruthy();
  const ctx = await browser.newContext();
  const a = await ctx.newPage();
  await a.goto(link!.replace('http://localhost:4300', ''));
  await a.getByLabel('Nieuw wachtwoord (minimaal 12 tekens)').fill(ASSISTANT.password);
  await a.getByLabel('Herhaal wachtwoord').fill(ASSISTANT.password);
  await a.getByRole('button', { name: 'Wachtwoord instellen' }).click();
  await expect(a).toHaveURL(/inloggen\?klaar=uitnodiging/);
  await login(a, ASSISTANT.email, ASSISTANT.password);
  // P2 hoeft geen MFA (alleen P1, AC15): direct naar de app
  await expect(a).toHaveURL(/\/voorraad/); // T34: startpagina
  await expect(a.getByRole('link', { name: /Facturen/ })).toBeVisible();
  await ctx.storageState({ path: assistantStatePath });

  // R2 ziet geen gebruikersbeheer en geen activiteit (AC66)
  await a.goto('/instellingen');
  await expect(a.getByRole('heading', { name: 'Instellingen', exact: true })).toBeVisible();
  await expect(a.locator('table.users')).toHaveCount(0);
  await ctx.close();

  // P1 ziet de assistent nu als Actief
  await page.goto('/instellingen');
  await expect(page.locator('table.users')).toContainText('Actief');
});
