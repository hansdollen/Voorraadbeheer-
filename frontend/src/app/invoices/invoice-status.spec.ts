// implements: [S2, ux.a11y, T21] — statuschips: nooit alleen kleur (icoon + tekst)
import { STATUS, statusInfo } from './invoice-status';

describe('invoice status', () => {
  it('elke backend-status heeft tekst en icoon', () => {
    for (const s of ['uploaded', 'extracting', 'needs_review', 'extraction_failed', 'booked', 'rejected', 'reversed']) {
      const i = statusInfo(s);
      expect(i.label.length, s).toBeGreaterThan(3);
      expect(i.icon.length, s).toBeGreaterThan(0);
    }
  });

  it('labels zoals de spec (S2)', () => {
    expect(statusInfo('uploaded').label).toBe('Wordt gelezen');
    expect(statusInfo('extracting').label).toBe('Wordt gelezen');
    expect(statusInfo('needs_review').label).toBe('Te controleren');
    expect(statusInfo('extraction_failed').label).toBe('Mislukt');
    expect(statusInfo('booked').label).toBe('Geboekt');
    expect(statusInfo('rejected').label).toBe('Afgewezen');
    expect(statusInfo('reversed').label).toBe('Teruggedraaid');
  });

  it('onbekende status -> "Onbekend", geen crash', () => {
    expect(statusInfo('iets_nieuws')).toMatchObject({ label: 'Onbekend' });
  });

  it('filters: één per status die de gebruiker kiest, "wordt gelezen" filtert op extracting', () => {
    expect(STATUS.filter((s) => s.filter).map((s) => s.filter)).toEqual(['needs_review', 'extracting', 'extraction_failed', 'booked', 'rejected', 'reversed']);
  });
});
