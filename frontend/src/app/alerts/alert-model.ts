// implements: [S6, A15, A16, AS25, ux.a11y, AC118, T35] — rekenwerk en weergave van meldingen (puur, geen I/O)
import type { components } from '../api/schema';
import { formatDecimalNl, formatIsoDate } from '../shared/money';

export type AlertItem = components['schemas']['AlertView'];
/** A16: backend staat 1 t/m 30 dagen toe. */
export const SNOOZE_DAYS = [1, 3, 7, 14, 30];

export function alertTitle(a: AlertItem): string {
  const name = a.productName ?? '';
  switch (a.kind) {
    case 'out_of_stock': return `Op: ${name}`;
    case 'reorder_now': return `Nu bestellen: ${name}`;
    case 'extraction_failed': return `Factuur ${a.invoiceNumber ?? 'zonder nummer'} kon niet worden uitgelezen`;
    case 'sum_mismatch': return `Factuur ${a.invoiceNumber ?? 'zonder nummer'}: de som klopt niet`;
    default: return 'Melding';
  }
}

export function alertDetail(a: AlertItem): string {
  if (a.kind === 'extraction_failed' || a.kind === 'sum_mismatch') return 'Controleer de factuur';
  const parts: string[] = [];
  if (a.expectedQty != null) parts.push(`Verwacht ${formatDecimalNl(a.expectedQty)} ${a.unit ?? ''}`.trim());
  let text = parts.join('');
  if (text && a.predictedStockoutOn) text += `, op ${formatIsoDate(a.predictedStockoutOn)}`;
  if (a.overdue) text += `${text ? ' · ' : ''}Levering uitgebleven?`;
  return text;
}

/** Status nooit alleen met kleur: icoon + tekst (WCAG 1.4.1). */
export function alertStatusInfo(a: AlertItem): { icon: string; text: string; tone: string } {
  switch (a.status) {
    case 'open': return { icon: '🔔', text: 'Open', tone: 'warn' };
    case 'acknowledged': return { icon: '✓', text: 'Bevestigd', tone: 'info' };
    case 'snoozed': return { icon: '💤', text: `Gesnoozed tot ${formatIsoDate(a.snoozedUntil)}`, tone: 'muted' };
    default: return { icon: '✔', text: 'Opgelost', tone: 'ok' };
  }
}

/** A16: bevestigen alleen vanuit open, snoozen vanuit open of bevestigd. */
export function alertActions(status: string): { ack: boolean; snooze: boolean } {
  return { ack: status === 'open', snooze: status === 'open' || status === 'acknowledged' };
}

const RANK: Record<string, number> = { open: 0, acknowledged: 1, snoozed: 2, resolved: 3 };
export function alertRank(status: string): number {
  return RANK[status] ?? 3;
}

/** vandaag + n dagen als yyyy-mm-dd, in UTC gerekend zodat zomertijd geen dag verschuift. */
export function snoozeDate(todayIso: string, days: number): string {
  const [y, m, d] = todayIso.split('-').map(Number) as [number, number, number];
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10);
}

/** Lokale kalenderdatum van de gebruiker (niet UTC). */
export function localIsoToday(now: Date): string {
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
}
