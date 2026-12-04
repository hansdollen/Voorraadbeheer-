// implements: [S4, A10, A24, DR9, AS28, AC126, T35] — samenvoegen: factor en preview-regels
import { parseFactor, previewLines } from './merge-model';
import type { components } from '../api/schema';

type Preview = components['schemas']['MergePreview'];
const preview = (over: Partial<Preview> = {}): Preview => ({
  alertsClosing: 2, articlesMoving: 3, expectedAfter: '15.500', expectedBefore: '12.500', expectedSource: '3.000', expiresAt: '2026-12-04T12:15:00Z', factor: '1.000000', intoProductId: 'p2', previewToken: 'tok', ...over,
});

describe('AC126 samenvoegen: factor', () => {
  it('komma of punt; groter dan 0; maximaal 6 decimalen; kleiner dan 1.000.000 (grenzen)', () => {
    expect(parseFactor('1')).toEqual({ ok: true, value: '1' });
    expect(parseFactor('1,5')).toEqual({ ok: true, value: '1.5' });
    expect(parseFactor('0,000001')).toEqual({ ok: true, value: '0.000001' });
    expect(parseFactor('999999,999999')).toEqual({ ok: true, value: '999999.999999' });
    expect(parseFactor('0')).toEqual({ ok: false, error: 'Factor moet groter dan 0 zijn' });
    expect(parseFactor('-2')).toEqual({ ok: false, error: 'Factor moet groter dan 0 zijn' });
    expect(parseFactor('0,0000001')).toEqual({ ok: false, error: 'Maximaal 6 cijfers achter de komma' });
    expect(parseFactor('1000000')).toEqual({ ok: false, error: 'Factor moet kleiner dan 1.000.000 zijn' });
    expect(parseFactor('')).toEqual({ ok: false, error: 'Vul een factor in' });
    expect(parseFactor('abc')).toEqual({ ok: false, error: 'Vul een getal in' });
  });
});

describe('AC127 samenvoegen: preview-regels', () => {
  it('noemt effect op voorraad, artikelen en meldingen; enkelvoud; verbruik per week alleen als bekend', () => {
    expect(previewLines(preview(), 'doos', 'stuk')).toEqual([
      'Doelproduct nu: 12,5 doos',
      'Dit product nu: 3 stuk',
      'Na samenvoegen: 15,5 doos',
      '3 artikelen verhuizen naar het doelproduct',
      '2 meldingen worden gesloten',
    ]);
    expect(previewLines(preview({ articlesMoving: 1, alertsClosing: 1, newUsagePerDay: '0.5' }), 'doos', 'stuk')).toEqual([
      'Doelproduct nu: 12,5 doos', 'Dit product nu: 3 stuk', 'Na samenvoegen: 15,5 doos', '1 artikel verhuist naar het doelproduct', '1 melding wordt gesloten', 'Verbruik wordt: 3,5 doos per week',
    ]);
    expect(previewLines(preview({ articlesMoving: 0, alertsClosing: 0 }), 'doos', 'stuk').slice(3)).toEqual(['Geen artikelen om te verhuizen', 'Geen meldingen die sluiten']);
  });
});
