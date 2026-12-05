// implements: [S7, A29, A30, AC136, T39] — periodekeuze voor exports: verplicht, begin <= eind, maximaal 7 jaar (grenzen inclusief)
import { exportUrl, validatePeriod } from './export-model';

describe('export-model', () => {
  it('AC136: 01-01-2020 t/m 31-12-2026 ok (7 jaar), t/m 01-01-2027 fout; begin = eind ok; begin na eind fout; leeg fout', () => {
    expect(validatePeriod('2020-01-01', '2026-12-31')).toBeNull();
    expect(validatePeriod('2020-01-01', '2027-01-01')).toBe('Kies een periode van maximaal 7 jaar');
    expect(validatePeriod('2026-03-15', '2026-03-15')).toBeNull();
    expect(validatePeriod('2026-03-16', '2026-03-15')).toBe('Begindatum ligt na de einddatum');
    expect(validatePeriod('', '2026-03-15')).toBe('Kies een begin- en einddatum');
    expect(validatePeriod('2026-03-15', '')).toBe('Kies een begin- en einddatum');
    // schrikkeldag: 29-02-2024 + 7 jaar = 28-02-2031 (java.time, zoals de server) -> 27-02 ok, 28-02 niet
    expect(validatePeriod('2024-02-29', '2031-02-27')).toBeNull();
    expect(validatePeriod('2024-02-29', '2031-02-28')).toBe('Kies een periode van maximaal 7 jaar');
  });

  it('AC136: url per export; voorraad zonder periode, bewegingen en factuurregels met from/to', () => {
    expect(exportUrl('stock', '2026-01-01', '2026-12-31')).toBe('/api/exports/stock.csv');
    expect(exportUrl('movements', '2026-01-01', '2026-12-31')).toBe('/api/exports/movements.csv?from=2026-01-01&to=2026-12-31');
    expect(exportUrl('invoice-lines', '2026-01-01', '2026-01-31')).toBe('/api/exports/invoice-lines.csv?from=2026-01-01&to=2026-01-31');
  });
});
