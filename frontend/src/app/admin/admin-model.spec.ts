// implements: [A17, A18, A9, A25, S7, S4, T23] — pure invoerregels van instellingen, aliassen en product-wijzigingen
import { diffProduct, parseAliases, validateInvite, validateSettings } from './admin-model';

describe('validateSettings (A17: levertijd 0-60, veiligheid 0-90, tijd HH:mm)', () => {
  it('geldige waarden', () => {
    expect(validateSettings({ lead: '7', safety: '2', time: '07:30' })).toEqual({ ok: true, value: { defaultLeadTimeDays: 7, defaultSafetyDays: 2, notifyTime: '07:30' } });
  });

  it.each([['0', 0], ['60', 60]])('levertijd %s ok (grens)', (v, n) => {
    expect(validateSettings({ lead: v, safety: '0', time: '00:00' })).toMatchObject({ ok: true, value: { defaultLeadTimeDays: n } });
  });

  it('levertijd 61, -1, 1,5 of leeg -> fout bij dat veld', () => {
    for (const v of ['61', '-1', '1,5', '']) {
      expect(validateSettings({ lead: v, safety: '0', time: '07:00' })).toEqual({ ok: false, errors: { lead: 'Vul een heel getal van 0 tot 60 in' } });
    }
  });

  it('veiligheid 90 ok, 91 fout', () => {
    expect(validateSettings({ lead: '1', safety: '90', time: '07:00' }).ok).toBe(true);
    expect(validateSettings({ lead: '1', safety: '91', time: '07:00' })).toEqual({ ok: false, errors: { safety: 'Vul een heel getal van 0 tot 90 in' } });
  });

  it.each(['24:00', '7:00', '07:60', 'ochtend', ''])('tijd %s -> fout', (t) => {
    expect(validateSettings({ lead: '1', safety: '1', time: t })).toEqual({ ok: false, errors: { time: 'Vul een tijd in als uu:mm, bijvoorbeeld 07:30' } });
  });

  it('meerdere fouten tegelijk', () => {
    const r = validateSettings({ lead: 'x', safety: 'y', time: 'z' });
    expect(r.ok).toBe(false);
    if (!r.ok) expect(Object.keys(r.errors).sort()).toEqual(['lead', 'safety', 'time']);
  });
});

describe('parseAliases (A18: max 20 aliassen van max 200 tekens, dubbelen zonder hoofdletters weg)', () => {
  it('regels en komma\'s, trimmen, lege weg, dubbelen (hoofdletterongevoelig) weg, volgorde behouden', () => {
    expect(parseAliases('Schein\n  Henry Schein , schein\n\nHSI')).toEqual({ ok: true, value: ['Schein', 'Henry Schein', 'HSI'] });
  });

  it('20 mag, 21 niet', () => {
    const n = (k: number) => Array.from({ length: k }, (_, i) => `alias ${i}`).join('\n');
    expect(parseAliases(n(20)).ok).toBe(true);
    expect(parseAliases(n(21))).toEqual({ ok: false, error: 'Maximaal 20 aliassen' });
  });

  it('200 tekens mag, 201 niet', () => {
    expect(parseAliases('a'.repeat(200)).ok).toBe(true);
    expect(parseAliases('a'.repeat(201))).toEqual({ ok: false, error: 'Een alias mag maximaal 200 tekens hebben' });
  });

  it('leeg -> lege lijst', () => {
    expect(parseAliases('  \n ')).toEqual({ ok: true, value: [] });
  });
});

describe('validateInvite (A20)', () => {
  it('naam, e-mail en rol vereist', () => {
    expect(validateInvite({ name: '', email: 'a@b.nl', role: 'R2' })).toEqual({ ok: false, errors: { name: 'Vul een naam in' } });
    expect(validateInvite({ name: 'Eva', email: 'geen-mail', role: 'R2' })).toEqual({ ok: false, errors: { email: 'Vul een geldig e-mailadres in' } });
    expect(validateInvite({ name: 'Eva', email: 'a@b.nl', role: '' })).toEqual({ ok: false, errors: { role: 'Kies een rol' } });
  });

  it('geldig: e-mail getrimd', () => {
    expect(validateInvite({ name: ' Eva ', email: ' eva@praktijk.nl ', role: 'R2' })).toEqual({ ok: true, value: { name: 'Eva', email: 'eva@praktijk.nl', role: 'R2' } });
  });
});

describe('diffProduct (A9 PATCH: alleen gewijzigde velden; eenheid niet meer na bewegingen)', () => {
  const orig = { id: 'p1', name: 'Nitril M', categoryId: 'c1', stockUnit: 'doos', leadTimeDays: null, safetyDays: 2, tracking: true, status: 'active', hasMovements: false, version: 4 } as const;
  const draft = { name: 'Nitril M', categoryId: 'c1', stockUnit: 'doos', leadTime: '', safety: '2', tracking: true, archived: false };

  it('niets gewijzigd -> lege patch', () => {
    expect(diffProduct(orig, draft)).toEqual({ ok: true, patch: {} });
  });

  it('naam, categorie, eenheid, levertijd (leeg -> terug naar standaard = null), veiligheid, tracking, archiveren', () => {
    const r = diffProduct(orig, { name: ' Nitril L ', categoryId: 'c2', stockUnit: 'stuk', leadTime: '5', safety: '', tracking: false, archived: true });
    expect(r).toEqual({ ok: true, patch: { name: 'Nitril L', categoryId: 'c2', stockUnit: 'stuk', leadTimeDays: 5, safetyDays: null, tracking: false, status: 'archived' } });
  });

  it('weer actief maken', () => {
    expect(diffProduct({ ...orig, status: 'archived' }, { ...draft, archived: false })).toEqual({ ok: true, patch: { status: 'active' } });
  });

  it('eenheid wijzigen na bewegingen -> fout, geen patch', () => {
    expect(diffProduct({ ...orig, hasMovements: true }, { ...draft, stockUnit: 'stuk' })).toEqual({ ok: false, errors: { stockUnit: 'Eenheid kan niet meer gewijzigd worden: er zijn al voorraadbewegingen' } });
  });

  it('lege naam en levertijd buiten bereik -> fouten', () => {
    expect(diffProduct(orig, { ...draft, name: ' ', leadTime: '61' })).toEqual({ ok: false, errors: { name: 'Vul een naam in', leadTime: 'Vul een heel getal van 0 tot 60 in' } });
    expect(diffProduct(orig, { ...draft, safety: '91' })).toEqual({ ok: false, errors: { safety: 'Vul een heel getal van 0 tot 90 in' } });
  });
});
