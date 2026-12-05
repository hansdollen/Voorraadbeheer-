// implements: [AC58, W6, T24] — gedeelde hulpfuncties: inloggen met MFA (sleutel uit het scherm), mails uitlezen, TOTP zonder dubbel gebruik van een stap
import { expect, type APIRequestContext, type Page } from '@playwright/test';
import { totp } from './totp';

export const OWNER = { email: 'eigenaar@e2e.test', password: 'Correct-Paard-Batterij-42' };
export const MAILS = 'http://127.0.0.1:9126';
export const ANTHROPIC = 'http://127.0.0.1:9101';
const lastStep = new Map<string, number>();

/** Een TOTP-code wordt in één 30-secondenstap niet twee keer geaccepteerd (replay); wacht zo nodig op de volgende stap. */
export async function freshCode(secret: string): Promise<string> {
  const step = () => Math.floor(Date.now() / 30000);
  while (lastStep.get(secret) === step()) await new Promise((r) => setTimeout(r, 500));
  lastStep.set(secret, step());
  return totp(secret);
}

export async function login(page: Page, email: string, password: string): Promise<void> {
  await page.goto('/inloggen');
  await page.getByLabel('E-mailadres').fill(email);
  await page.getByLabel('Wachtwoord', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Inloggen' }).click();
  await expect(page).toHaveURL(/\/(mfa|voorraad)/); // T34: /voorraad is de startpagina na inloggen
}

/** Na login: sleutel uit het scherm lezen (eerste keer) of met bekende sleutel bevestigen. Geeft de sleutel terug. */
export async function completeMfa(page: Page, knownSecret?: string): Promise<string> {
  let secret = knownSecret;
  if (!secret) {
    const text = await page.locator('code.secret').innerText();
    secret = text.replace(/\s/g, '');
  }
  await page.getByLabel('Code').fill(await freshCode(secret));
  await page.getByRole('button', { name: 'Bevestigen' }).click();
  await expect(page).not.toHaveURL(/\/mfa/);
  return secret;
}

export async function mailsTo(request: APIRequestContext, to: string): Promise<{ to: string[]; body: string }[]> {
  const r = await request.get(`${MAILS}/?to=${encodeURIComponent(to)}`);
  return (await r.json()) as { to: string[]; body: string }[];
}

export async function setExtraction(request: APIRequestContext, doc: unknown | null): Promise<void> {
  await request.post(`${ANTHROPIC}/__next`, { data: JSON.stringify(doc) , headers: { 'Content-Type': 'application/json' } });
}

import fs from 'node:fs';
import path from 'node:path';
const STATE_DIR = path.resolve('build/e2e-state');
export const ownerStatePath = path.join(STATE_DIR, 'owner.json');
export const assistantStatePath = path.join(STATE_DIR, 'assistant.json');
export const secretsPath = path.join(STATE_DIR, 'secrets.json');
export function saveSecret(who: string, secret: string): void {
  fs.mkdirSync(STATE_DIR, { recursive: true });
  const cur = fs.existsSync(secretsPath) ? (JSON.parse(fs.readFileSync(secretsPath, 'utf8')) as Record<string, string>) : {};
  cur[who] = secret;
  fs.writeFileSync(secretsPath, JSON.stringify(cur));
}
export function stateDir(): string { fs.mkdirSync(STATE_DIR, { recursive: true }); return STATE_DIR; }

export function readSecret(who: string): string | undefined {
  return fs.existsSync(secretsPath) ? (JSON.parse(fs.readFileSync(secretsPath, 'utf8')) as Record<string, string>)[who] : undefined;
}

/** Eigenaar inloggen: eerste keer MFA instellen (en de sleutel bewaren), daarna met de bewaarde sleutel. */
export async function loginOwner(page: Page): Promise<void> {
  await login(page, OWNER.email, OWNER.password);
  const known = readSecret('owner');
  const secret = await completeMfa(page, known);
  if (!known) saveSecret('owner', secret);
}
