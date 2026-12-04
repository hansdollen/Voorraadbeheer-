// implements: [S6, A15, A16, AS25, ux.a11y, AC118, T35] — rekenwerk en weergave van meldingen
import { alertActions, alertDetail, alertRank, alertStatusInfo, alertTitle, localIsoToday, SNOOZE_DAYS, snoozeDate, type AlertItem } from './alert-model';

const al = (over: Partial<AlertItem> = {}): AlertItem => ({
  id: 'a', kind: 'reorder_now', status: 'open', overdue: false, createdAt: '2026-12-01T06:30:00Z', productId: 'p', productName: 'Handschoen S', unit: 'doos',
  expectedQty: '4.000', predictedStockoutOn: '2026-12-12', ...over,
});

describe('AC118 meldingen: titel, detail, status, acties, snooze-datum', () => {
  it('titel per soort', () => {
    expect(alertTitle(al())).toBe('Nu bestellen: Handschoen S');
    expect(alertTitle(al({ kind: 'out_of_stock' }))).toBe('Op: Handschoen S');
    expect(alertTitle(al({ kind: 'extraction_failed', productName: null, invoiceNumber: 'F-100' }))).toBe('Factuur F-100 kon niet worden uitgelezen');
    expect(alertTitle(al({ kind: 'sum_mismatch', productName: null, invoiceNumber: 'F-100' }))).toBe('Factuur F-100: de som klopt niet');
    expect(alertTitle(al({ kind: 'extraction_failed', productName: null, invoiceNumber: null }))).toBe('Factuur zonder nummer kon niet worden uitgelezen');
    expect(alertTitle(al({ kind: 'iets_nieuws', productName: null }))).toBe('Melding');
  });

  it('detail: verwacht en datum; overdue voegt de levering-vraag toe; factuurmeldingen verwijzen naar controleren', () => {
    expect(alertDetail(al())).toBe('Verwacht 4 doos, op 12-12-2026');
    expect(alertDetail(al({ predictedStockoutOn: null }))).toBe('Verwacht 4 doos');
    expect(alertDetail(al({ overdue: true }))).toBe('Verwacht 4 doos, op 12-12-2026 · Levering uitgebleven?');
    expect(alertDetail(al({ expectedQty: null, predictedStockoutOn: null }))).toBe('');
    expect(alertDetail(al({ kind: 'sum_mismatch', productName: null, invoiceNumber: 'F-1' }))).toBe('Controleer de factuur');
  });

  it('status: altijd icoon + tekst; gesnoozed noemt de datum', () => {
    expect(alertStatusInfo(al())).toMatchObject({ icon: '🔔', text: 'Open' });
    expect(alertStatusInfo(al({ status: 'acknowledged' }))).toMatchObject({ icon: '✓', text: 'Bevestigd' });
    expect(alertStatusInfo(al({ status: 'snoozed', snoozedUntil: '2026-12-10' }))).toMatchObject({ icon: '💤', text: 'Gesnoozed tot 10-12-2026' });
    expect(alertStatusInfo(al({ status: 'resolved' }))).toMatchObject({ icon: '✔', text: 'Opgelost' });
  });

  it('acties per status en volgorde open, bevestigd, gesnoozed, opgelost', () => {
    expect(alertActions('open')).toEqual({ ack: true, snooze: true });
    expect(alertActions('acknowledged')).toEqual({ ack: false, snooze: true });
    expect(alertActions('snoozed')).toEqual({ ack: false, snooze: false });
    expect(alertActions('resolved')).toEqual({ ack: false, snooze: false });
    expect(['resolved', 'snoozed', 'acknowledged', 'open'].map(alertRank)).toEqual([3, 2, 1, 0]);
  });

  it('snooze-datum: vandaag + n dagen over maand-, jaar- en schrikkeljaargrens; opties 1 tot 30', () => {
    expect(snoozeDate('2026-12-04', 7)).toBe('2026-12-11');
    expect(snoozeDate('2026-12-28', 7)).toBe('2027-01-04');
    expect(snoozeDate('2028-02-27', 3)).toBe('2028-03-01');
    expect(snoozeDate('2027-02-27', 3)).toBe('2027-03-02');
    expect(snoozeDate('2026-11-30', 30)).toBe('2026-12-30');
    expect(SNOOZE_DAYS).toEqual([1, 3, 7, 14, 30]);
    expect(localIsoToday(new Date(2026, 0, 5, 23, 59))).toBe('2026-01-05');
    expect(localIsoToday(new Date(2026, 11, 31, 0, 0))).toBe('2026-12-31');
  });
});
