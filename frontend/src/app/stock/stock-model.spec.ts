// implements: [S1, A11, A12, A13, A9, ux.a11y, AC109, AC110, AC111, T34] — rekenwerk en weergave van het voorraaddashboard
import { filterItems, methodLabel, parseCount, parseDelta, parseWeeklyUsage, sortItems, statusInfo, weeklyUsage, type DashItem } from './stock-model';

const item = (over: Partial<DashItem> = {}): DashItem => ({
  productId: 'p', name: 'Product', categoryId: 'c1', categoryName: 'Handschoenen', unit: 'doos', expectedQty: '10.000', method: 'counts', countInconsistent: false, ordersLast365: 3,
  counted: true, status: 'ok', ...over,
});

describe('AC109 invoer van aantallen', () => {
  it('telling: komma en punt, 0 mag, max 3 decimalen, geen negatief of leeg', () => {
    expect(parseCount('12,5')).toEqual({ ok: true, value: '12.5' });
    expect(parseCount('12.5')).toEqual({ ok: true, value: '12.5' });
    expect(parseCount('1.234,5')).toEqual({ ok: true, value: '1234.5' });
    expect(parseCount('0')).toEqual({ ok: true, value: '0' });
    expect(parseCount(' 7 ')).toEqual({ ok: true, value: '7' });
    expect(parseCount('2,125')).toEqual({ ok: true, value: '2.125' });
    expect(parseCount('2,1255')).toEqual({ ok: false, error: 'Maximaal 3 cijfers achter de komma' });
    expect(parseCount('-1')).toEqual({ ok: false, error: 'Vul een getal van 0 of meer in' });
    expect(parseCount('')).toEqual({ ok: false, error: 'Vul het aantal in' });
    expect(parseCount('abc')).toEqual({ ok: false, error: 'Vul een getal in' });
    expect(parseCount('1000000000')).toEqual({ ok: false, error: 'Aantal is te groot' });
    expect(parseCount('999999999,999')).toEqual({ ok: true, value: '999999999.999' });
  });

  it('correctie: + of - ervoor, 0 niet toegestaan, leeg niet', () => {
    expect(parseDelta('-2,5')).toEqual({ ok: true, value: '-2.5' });
    expect(parseDelta('+3')).toEqual({ ok: true, value: '3' });
    expect(parseDelta('4')).toEqual({ ok: true, value: '4' });
    expect(parseDelta('0')).toEqual({ ok: false, error: 'Een correctie van 0 heeft geen effect' });
    expect(parseDelta('-0,0')).toEqual({ ok: false, error: 'Een correctie van 0 heeft geen effect' });
    expect(parseDelta('')).toEqual({ ok: false, error: 'Vul het aantal in' });
    expect(parseDelta('1,2345')).toEqual({ ok: false, error: 'Maximaal 3 cijfers achter de komma' });
    expect(parseDelta('−2')).toEqual({ ok: true, value: '-2' }); // typografisch minteken
  });
});

describe('AC110 verbruik per week <-> per dag', () => {
  it('per week -> per dag op 4 decimalen half-up; 0 mag; negatief niet', () => {
    expect(parseWeeklyUsage('3,5')).toEqual({ ok: true, value: '0.5' });
    expect(parseWeeklyUsage('1')).toEqual({ ok: true, value: '0.1429' });
    expect(parseWeeklyUsage('0')).toEqual({ ok: true, value: '0' });
    expect(parseWeeklyUsage('0,0001')).toEqual({ ok: true, value: '0' }); // 0,0000143 afgerond
    expect(parseWeeklyUsage('7')).toEqual({ ok: true, value: '1' });
    expect(parseWeeklyUsage('10,5')).toEqual({ ok: true, value: '1.5' });
    expect(parseWeeklyUsage('2')).toEqual({ ok: true, value: '0.2857' });
    expect(parseWeeklyUsage('')).toEqual({ ok: false, error: 'Vul het verbruik per week in' });
    expect(parseWeeklyUsage('-1')).toEqual({ ok: false, error: 'Vul een getal van 0 of meer in' });
    expect(parseWeeklyUsage('100000000')).toEqual({ ok: false, error: 'Verbruik is te groot' });
    expect(parseWeeklyUsage('70000')).toEqual({ ok: true, value: '10000' }); // grens: precies 10.000 per dag mag
    expect(parseWeeklyUsage('70000,0007')).toEqual({ ok: false, error: 'Verbruik is te groot' }); // 10.000,0001 per dag niet
  });

  it('weergave per week: per dag x 7, nl-notatie, geen overbodige nullen; onbekend = streepje', () => {
    expect(weeklyUsage('0.5')).toBe('3,5');
    expect(weeklyUsage('0.1429')).toBe('1');
    expect(weeklyUsage('1.5')).toBe('10,5');
    expect(weeklyUsage('0')).toBe('0');
    expect(weeklyUsage(null)).toBe('—');
    expect(weeklyUsage(undefined)).toBe('—');
  });
});

describe('AC111 labels, sorteren, filteren', () => {
  it('status: icoon en tekst (nooit alleen kleur) en methode-labels', () => {
    expect(statusInfo('out')).toEqual({ icon: '⛔', text: 'Op', tone: 'error' });
    expect(statusInfo('reorder_now')).toEqual({ icon: '⚠', text: 'Nu bestellen', tone: 'warn' });
    expect(statusInfo('reorder_soon')).toEqual({ icon: '⏳', text: 'Binnenkort', tone: 'info' });
    expect(statusInfo('unknown')).toEqual({ icon: '❔', text: 'Onbekend', tone: 'muted' });
    expect(statusInfo('ok')).toEqual({ icon: '✓', text: 'Voldoende', tone: 'ok' });
    expect(statusInfo('raar')).toEqual({ icon: '❔', text: 'Onbekend', tone: 'muted' });
    expect(methodLabel('counts')).toBe('geteld');
    expect(methodLabel('orders')).toBe('uit bestellingen');
    expect(methodLabel('manual')).toBe('handmatig');
    expect(methodLabel('insufficient_data')).toBe('te weinig data');
    expect(methodLabel('iets')).toBe('te weinig data');
  });

  it('zoeken op naam (hoofdletterongevoelig, getrimd) en categorie', () => {
    const items = [item({ productId: '1', name: 'Nitril handschoen M' }), item({ productId: '2', name: 'Mondmasker', categoryId: 'c2' }), item({ productId: '3', name: 'NITRIL S', categoryId: 'c2' })];
    expect(filterItems(items, ' nitril ', '').map((i) => i.productId)).toEqual(['1', '3']);
    expect(filterItems(items, '', 'c2').map((i) => i.productId)).toEqual(['2', '3']);
    expect(filterItems(items, 'nitril', 'c2').map((i) => i.productId)).toEqual(['3']);
    expect(filterItems(items, '', '')).toHaveLength(3);
  });

  it('sorteren: standaard blijft de volgorde van de server; kolom oplopend/aflopend; onbekend/leeg altijd onderaan; stabiel', () => {
    const a = item({ productId: 'a', name: 'b', expectedQty: '5.000', predictedStockoutOn: '2026-12-10' });
    const b = item({ productId: 'b', name: 'A', expectedQty: '12.500', predictedStockoutOn: '2026-12-01' });
    const c = item({ productId: 'c', name: 'c', expectedQty: '0.000' });
    const d = item({ productId: 'd', name: 'D', expectedQty: '5.000', predictedStockoutOn: '2026-12-10' });
    const items = [a, b, c, d];
    expect(sortItems(items, null, 'asc').map((i) => i.productId)).toEqual(['a', 'b', 'c', 'd']);
    expect(sortItems(items, 'name', 'asc').map((i) => i.productId)).toEqual(['b', 'a', 'c', 'd']); // A, b, c, D (hoofdletterongevoelig)
    expect(sortItems(items, 'name', 'desc').map((i) => i.productId)).toEqual(['d', 'c', 'a', 'b']);
    expect(sortItems(items, 'expected', 'asc').map((i) => i.productId)).toEqual(['c', 'a', 'd', 'b']);
    expect(sortItems(items, 'expected', 'desc').map((i) => i.productId)).toEqual(['b', 'a', 'd', 'c']);
    expect(sortItems(items, 'stockout', 'asc').map((i) => i.productId)).toEqual(['b', 'a', 'd', 'c']);
    expect(sortItems(items, 'stockout', 'desc').map((i) => i.productId)).toEqual(['a', 'd', 'b', 'c']);
  });
});
