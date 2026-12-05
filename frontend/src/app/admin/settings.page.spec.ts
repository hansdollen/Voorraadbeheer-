// implements: [S7, A17, A18, A19, A20, A21, A26, AC66, ux.error_ux.P2, ux.error_ux.P1, ux.a11y, T23] — instellingen en gebruikers
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { SettingsPage } from './settings.page';
import { AuthService } from '../auth/auth.service';

const flushAll = () => new Promise((r) => setTimeout(r, 0));
const user = (id: string, over: Record<string, unknown> = {}) => ({ id, email: `${id}@praktijk.nl`, name: `Naam ${id}`, role: 'R2', status: 'active', notifyEmail: true, lastLoginAt: '2026-11-03T08:00:00Z', ...over });
const base = (): Record<string, unknown> => ({
  'GET /api/me': user('u1', { name: 'Eigen naam', notifyEmail: true }),
  'GET /api/settings': { defaultLeadTimeDays: 7, defaultSafetyDays: 2, notifyTime: '07:30' },
  'GET /api/suppliers': [{ id: 's1', name: 'Henry Schein', vatNumber: 'NL001', aliases: ['Schein'], leadTimeDays: null }],
  'GET /api/categories': [{ id: 'c1', name: 'Handschoenen', system: true }, { id: 'c2', name: 'Eigen cat', system: false }],
  'GET /api/users': [user('u1', { role: 'R1' }), user('u2'), user('u3', { status: 'deactivated' })],
  'GET /api/audit': { items: [{ id: 'a1', action: 'invoice.reverse', at: '2026-11-03T10:00:00Z', entity: 'invoice', entityId: 'i1', userId: 'u1', userName: 'Naam u1' }, { id: 'a2', action: 'user.invite', at: '2026-11-02T09:00:00Z', entity: 'app_user', entityId: 'u2', userId: 'u1', userName: 'Naam u1' }], page: 0, size: 50, total: 2 },
});
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim().startsWith(text)) as HTMLButtonElement | undefined;
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement;
  i.value = value;
  i.dispatchEvent(new Event('input'));
  i.dispatchEvent(new Event('change'));
}

describe('S7 instellingen en gebruikers', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });

  /** Beantwoordt alle openstaande GET's uit de routes-tabel; een onverwachte call faalt de test. */
  async function serve(routes: Record<string, unknown>) {
    await flushAll();
    for (const r of http.match(() => true)) {
      const key = `${r.request.method} ${r.request.url}`;
      if (!(key in routes)) throw new Error(`onverwachte aanroep ${key}`);
      r.flush(routes[key] as object);
    }
    await flushAll();
  }

  async function open(role: 'R1' | 'R2', routes: Record<string, unknown> = base()) {
    TestBed.inject(AuthService).session.set({ userId: 'u1', practiceId: 'p', role, mfaPending: false });
    const f = TestBed.createComponent(SettingsPage);
    await f.whenStable();
    const r = { ...routes };
    if (role === 'R2') { delete r['GET /api/users']; delete r['GET /api/audit']; }
    await serve(r);
    await f.whenStable();
    return { f, el: f.nativeElement as HTMLElement };
  }
  const settle = async (f: { whenStable(): Promise<unknown> }) => { await flushAll(); await f.whenStable(); };

  it('AC66: P2 ziet geen gebruikersbeheer, geen activiteit en geen opslaan bij instellingen; er gaan geen calls naar /api/users en /api/audit', async () => {
    const { el } = await open('R2');
    const headings = [...el.querySelectorAll('h2')].map((h) => h.textContent?.trim());
    expect(headings).toEqual(['Mijn gegevens', 'Praktijkinstellingen', 'Leveranciers', 'Categorieën', 'Exporteren']);
    expect(btn(el, 'Opslaan')).toBeUndefined();
    expect(btn(el, 'Uitnodigen')).toBeUndefined();
    expect((el.querySelector('#lead') as HTMLInputElement).disabled).toBe(true);
    expect(el.textContent).toContain('Alleen de praktijkhouder kan de instellingen wijzigen');
    http.verify();
  });

  it('AC66: P1 ziet alle onderdelen', async () => {
    const { el } = await open('R1');
    const headings = [...el.querySelectorAll('h2')].map((h) => h.textContent?.trim());
    expect(headings).toEqual(['Mijn gegevens', 'Praktijkinstellingen', 'Gebruikers', 'Leveranciers', 'Categorieën', 'Exporteren', 'Activiteit']);
    expect(btn(el, 'Opslaan')).toBeDefined();
    expect((el.querySelector('#lead') as HTMLInputElement).value).toBe('7');
    expect((el.querySelector('#time') as HTMLInputElement).value).toBe('07:30');
  });

  it('instellingen opslaan: PUT met getallen; ongeldig -> fout bij het veld en geen call', async () => {
    const { f, el } = await open('R1');
    type(el, '#lead', '61');
    btn(el, 'Opslaan')!.click();
    await settle(f);
    expect(el.querySelector('#lead')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#lead-fout')?.textContent).toContain('0 tot 60');
    http.expectNone({ method: 'PUT', url: '/api/settings' });
    type(el, '#lead', '10');
    type(el, '#safety', '3');
    type(el, '#time', '08:15');
    btn(el, 'Opslaan')!.click();
    await settle(f);
    const put = http.expectOne({ method: 'PUT', url: '/api/settings' });
    expect(put.request.body).toEqual({ defaultLeadTimeDays: 10, defaultSafetyDays: 3, notifyTime: '08:15' });
    put.flush({ defaultLeadTimeDays: 10, defaultSafetyDays: 3, notifyTime: '08:15' });
    await settle(f);
    expect(el.querySelector('[role=status]')?.textContent).toContain('Instellingen opgeslagen');
  });

  it('gebruikerslijst: rol, status met tekst, laatste login nl-datum; gedeactiveerd heeft Activeren', async () => {
    const { el } = await open('R1');
    const rows = [...el.querySelectorAll('table.users tbody tr')];
    expect(rows.length).toBe(3);
    expect(rows[1]!.textContent).toContain('Naam u2');
    expect(rows[1]!.textContent).toContain('Actief');
    expect(rows[2]!.textContent).toContain('Gedeactiveerd');
    expect(btn(rows[2]!, 'Activeren')).toBeDefined();
    expect(rows[0]!.textContent).toContain('3-11-2026');
  });

  it('uitnodigen: validatie, POST, nieuwe gebruiker verschijnt als "Uitgenodigd"; backend-fout zichtbaar', async () => {
    const { f, el } = await open('R1');
    btn(el, 'Uitnodigen')!.click();
    await settle(f);
    expect(el.querySelector('#inv-name-fout')?.textContent).toContain('Vul een naam in');
    http.expectNone({ method: 'POST', url: '/api/users' });
    type(el, '#inv-name', 'Eva');
    type(el, '#inv-email', 'eva@praktijk.nl');
    type(el, '#inv-role', 'R2');
    btn(el, 'Uitnodigen')!.click();
    await settle(f);
    const post = http.expectOne({ method: 'POST', url: '/api/users' });
    expect(post.request.body).toEqual({ name: 'Eva', email: 'eva@praktijk.nl', role: 'R2' });
    post.flush({ status: 409, code: 'conflict', message: 'Dit e-mailadres is al in gebruik' }, { status: 409, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('.invite [role=alert]')?.textContent).toContain('Dit e-mailadres is al in gebruik');
    btn(el, 'Uitnodigen')!.click();
    await settle(f);
    http.expectOne('/api/users').flush(user('u9', { name: 'Eva', email: 'eva@praktijk.nl', status: 'invited' }));
    await settle(f);
    expect(el.textContent).toContain('Uitgenodigd');
    expect((el.querySelector('#inv-name') as HTMLInputElement).value).toBe('');
  });

  it('deactiveren: bevestigingsdialoog noemt het effect; bevestigen -> PATCH status; "laatste praktijkhouder"-fout blijft in de dialoog', async () => {
    const { f, el } = await open('R1');
    const row = el.querySelectorAll('table.users tbody tr')[1] as HTMLElement;
    btn(row, 'Deactiveren')!.click();
    await settle(f);
    const dlg = el.querySelector('[role=dialog]') as HTMLElement;
    expect(dlg.getAttribute('aria-modal')).toBe('true');
    expect(dlg.textContent).toContain('Naam u2');
    expect(dlg.textContent).toContain('kan niet meer inloggen');
    btn(dlg, 'Deactiveren')!.click();
    await settle(f);
    const patch = http.expectOne({ method: 'PATCH', url: '/api/users/u2' });
    expect(patch.request.body).toEqual({ status: 'deactivated' });
    patch.flush({ status: 422, code: 'bedrijfsregel', message: 'Er moet minstens één actieve praktijkhouder blijven', field: 'status' }, { status: 422, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('[role=dialog] [role=alert]')?.textContent).toContain('minstens één actieve praktijkhouder');
    btn(el.querySelector('[role=dialog]')!, 'Deactiveren')!.click();
    await settle(f);
    http.expectOne('/api/users/u2').flush(user('u2', { status: 'deactivated' }));
    await settle(f);
    expect(el.querySelector('[role=dialog]')).toBeNull();
    expect(el.querySelectorAll('table.users tbody tr')[1]!.textContent).toContain('Gedeactiveerd');
  });

  it('rol wijzigen: PATCH role; Activeren: PATCH status active', async () => {
    const { f, el } = await open('R1');
    type(el, '#role-u2', 'R1');
    await settle(f);
    const p = http.expectOne({ method: 'PATCH', url: '/api/users/u2' });
    expect(p.request.body).toEqual({ role: 'R1' });
    p.flush(user('u2', { role: 'R1' }));
    await settle(f);
    btn(el.querySelectorAll('table.users tbody tr')[2]!, 'Activeren')!.click();
    await settle(f);
    expect(http.expectOne({ method: 'PATCH', url: '/api/users/u3' }).request.body).toEqual({ status: 'active' });
  });

  it('leverancier: aliassen opslaan (gedubbeld/te veel -> fout zonder call), nieuwe leverancier toevoegen', async () => {
    const { f, el } = await open('R2');
    const item = el.querySelector('.supplier') as HTMLElement;
    expect(item.textContent).toContain('Henry Schein');
    expect((item.querySelector('#alias-s1') as HTMLTextAreaElement).value).toBe('Schein');
    type(item, '#alias-s1', Array.from({ length: 21 }, (_, i) => 'a' + i).join('\n'));
    btn(item, 'Aliassen opslaan')!.click();
    await settle(f);
    expect(item.querySelector('[role=alert]')?.textContent).toContain('Maximaal 20 aliassen');
    http.expectNone({ method: 'PATCH', url: '/api/suppliers/s1' });
    type(item, '#alias-s1', 'Schein\nschein\nHSI');
    btn(item, 'Aliassen opslaan')!.click();
    await settle(f);
    const p = http.expectOne({ method: 'PATCH', url: '/api/suppliers/s1' });
    expect(p.request.body).toEqual({ aliases: ['Schein', 'HSI'] });
    p.flush({ id: 's1', name: 'Henry Schein', vatNumber: 'NL001', aliases: ['Schein', 'HSI'], leadTimeDays: null });
    await settle(f);
    type(el, '#sup-name', 'Dental Union');
    btn(el, 'Leverancier toevoegen')!.click();
    await settle(f);
    const post = http.expectOne({ method: 'POST', url: '/api/suppliers' });
    expect(post.request.body).toEqual({ name: 'Dental Union' });
    post.flush({ id: 's2', name: 'Dental Union', vatNumber: null, aliases: [], leadTimeDays: null });
    await settle(f);
    expect(el.textContent).toContain('Dental Union');
  });

  it('categorieën: standaard-markering, toevoegen, dubbele naam -> melding van de backend', async () => {
    const { f, el } = await open('R2');
    const items = [...el.querySelectorAll('.categories li')];
    expect(items[0]!.textContent).toContain('Handschoenen');
    expect(items[0]!.textContent).toContain('standaard');
    expect(items[1]!.textContent).not.toContain('standaard');
    type(el, '#cat-name', 'Handschoenen');
    btn(el, 'Categorie toevoegen')!.click();
    await settle(f);
    http.expectOne({ method: 'POST', url: '/api/categories' }).flush({ status: 409, code: 'conflict', message: 'Deze categorie bestaat al' }, { status: 409, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('.categories [role=alert]')?.textContent).toContain('Deze categorie bestaat al');
    type(el, '#cat-name', 'Composiet');
    btn(el, 'Categorie toevoegen')!.click();
    await settle(f);
    http.expectOne('/api/categories').flush({ id: 'c3', name: 'Composiet', system: false });
    await settle(f);
    expect(el.querySelectorAll('.categories li').length).toBe(3);
  });

  it('mijn gegevens: PATCH naam en e-mailmeldingen', async () => {
    const { f, el } = await open('R2');
    expect((el.querySelector('#me-name') as HTMLInputElement).value).toBe('Eigen naam');
    expect((el.querySelector('#me-notify') as HTMLInputElement).checked).toBe(true);
    type(el, '#me-name', 'Nieuwe naam');
    (el.querySelector('#me-notify') as HTMLInputElement).click();
    btn(el, 'Gegevens opslaan')!.click();
    await settle(f);
    expect(http.expectOne({ method: 'PATCH', url: '/api/me' }).request.body).toEqual({ name: 'Nieuwe naam', notifyEmail: false });
  });

  it('activiteit: nieuwste eerst, leesbare actienaam, datum+tijd nl; filter op actie stuurt action mee en gaat terug naar pagina 0', async () => {
    const routes = base();
    routes['GET /api/audit'] = { ...(routes['GET /api/audit'] as object), total: 120 };
    const { f, el } = await open('R1', routes);
    const rows = [...el.querySelectorAll('table.activity tbody tr')];
    expect(rows[0]!.textContent).toContain('Factuur teruggedraaid');
    expect(rows[0]!.textContent).toContain('Naam u1');
    expect(rows[0]!.textContent).toContain('3-11-2026');
    expect(rows[1]!.textContent).toContain('Gebruiker uitgenodigd');
    btn(el, 'Volgende')!.click();
    await settle(f);
    http.expectOne((q) => q.url === '/api/audit' && q.params.get('page') === '1').flush({ items: [{ id: 'a3', action: 'user.invite', at: '2026-10-01T09:00:00Z', entity: 'app_user', entityId: 'u2', userId: 'u1', userName: 'Naam u1' }], page: 1, size: 50, total: 120 });
    await settle(f);
    expect(el.textContent).toContain('Pagina 2 van 3');
    type(el, '#act-filter', 'invoice.reverse');
    await settle(f);
    const r = http.expectOne((q) => q.url === '/api/audit' && q.params.get('action') === 'invoice.reverse' && q.params.get('page') === '0');
    r.flush({ items: [], page: 0, size: 50, total: 0 });
    await settle(f);
    expect(el.querySelector('.activity-empty')?.textContent).toContain('Geen activiteit');
  });
});
