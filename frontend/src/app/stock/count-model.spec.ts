// implements: [S5, A12, ux.a11y, AC121, T35] — invoerregels van het tellen (batch)
import { buildCountLines, groupByCategory, type DashItem } from './count-model';

const it1 = (id: string, name: string, cat: string, catName: string): DashItem => ({
  productId: id, name, categoryId: cat, categoryName: catName, unit: 'doos', expectedQty: '10.000', method: 'counts', countInconsistent: false, ordersLast365: 3, counted: true, status: 'ok',
});
const e = (productId: string, text: string) => ({ productId, text });

describe('AC121 tellen: regels bouwen', () => {
  it('lege regels worden overgeslagen; komma en punt; volgorde blijft die van het scherm', () => {
    expect(buildCountLines([e('a', '8,5'), e('b', ''), e('c', '  '), e('d', '0'), e('f', '1.234,5')], '', '2026-12-04')).toEqual({
      ok: true, lines: [{ productId: 'a', countedQty: '8.5' }, { productId: 'd', countedQty: '0' }, { productId: 'f', countedQty: '1234.5' }],
    });
  });

  it('niets ingevuld is een melding; een ongeldige regel krijgt zijn eigen melding en blokkeert alles', () => {
    expect(buildCountLines([e('a', ''), e('b', ' ')], '', '2026-12-04')).toEqual({ ok: false, errors: {}, message: 'Vul minstens één aantal in' });
    expect(buildCountLines([e('a', '3'), e('b', '-1'), e('c', 'abc'), e('d', '1,2345')], '', '2026-12-04')).toEqual({
      ok: false,
      errors: { b: 'Vul een getal van 0 of meer in', c: 'Vul een getal in', d: 'Maximaal 3 cijfers achter de komma' },
      message: 'Controleer de gemarkeerde aantallen',
    });
  });

  it('maximaal 500 regels per keer (grens: 500 mag, 501 niet)', () => {
    const many = (n: number) => Array.from({ length: n }, (_, i) => e(`p${i}`, '1'));
    const ok = buildCountLines(many(500), '', '2026-12-04');
    expect(ok.ok && ok.lines.length).toBe(500);
    expect(buildCountLines(many(501), '', '2026-12-04')).toEqual({ ok: false, errors: {}, message: 'Maximaal 500 producten per keer' });
  });

  it('datum: alleen meesturen als die afwijkt van vandaag; vandaag of leeg niet; toekomst of onzin geweigerd', () => {
    const lines = (d: string) => buildCountLines([e('a', '1')], d, '2026-12-04');
    expect(lines('')).toEqual({ ok: true, lines: [{ productId: 'a', countedQty: '1' }] });
    expect(lines('2026-12-04')).toEqual({ ok: true, lines: [{ productId: 'a', countedQty: '1' }] });
    expect(lines('2026-12-03')).toEqual({ ok: true, lines: [{ productId: 'a', countedQty: '1', countedOn: '2026-12-03' }] });
    expect(lines('2026-12-05')).toEqual({ ok: false, errors: {}, message: 'De datum mag niet in de toekomst liggen' });
    expect(lines('4-12-2026')).toEqual({ ok: false, errors: {}, message: 'Vul een geldige datum in' });
  });

  it('groeperen: categorieën alfabetisch, producten alfabetisch binnen de categorie', () => {
    const g = groupByCategory([it1('1', 'Zalf', 'c2', 'Verzorging'), it1('2', 'Handschoen M', 'c1', 'Handschoenen'), it1('3', 'Aambeeld', 'c2', 'Verzorging'), it1('4', 'handschoen L', 'c1', 'Handschoenen')]);
    expect(g.map((x) => x.name)).toEqual(['Handschoenen', 'Verzorging']);
    expect(g[0]!.items.map((i) => i.name)).toEqual(['handschoen L', 'Handschoen M']);
    expect(g[1]!.items.map((i) => i.name)).toEqual(['Aambeeld', 'Zalf']);
  });
});
