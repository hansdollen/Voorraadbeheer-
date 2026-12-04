// implements: [S1, A11, A12, A13, A9, ux.a11y, AC109, AC110, AC111, T34] — rekenwerk en weergave van het voorraaddashboard (puur, geen I/O)
import { parseDecimal } from '../shared/decimal-input';
import { multiplyDecimal } from '../shared/decimal-math';
import { formatDecimalNl } from '../shared/money';
import type { components } from '../api/schema';

export type DashItem = components['schemas']['StockItem'];
export type Parsed = { ok: true; value: string } | { ok: false; error: string };
export type SortKey = 'name' | 'category' | 'expected' | 'usage' | 'stockout';
export type SortDir = 'asc' | 'desc';

const MAX_INT_DIGITS = 9; // numeric(12,3)
const MAX_DAILY_USAGE = 10000n * 10000n; // backend: max 10.000 per dag, geschaald op 4 decimalen

function tooBig(value: string): boolean {
  return (value.startsWith('-') ? value.slice(1) : value).split('.')[0]!.length > MAX_INT_DIGITS;
}

/** Telling (A12): 0 of meer, max 3 decimalen. */
export function parseCount(text: string): Parsed {
  const r = parseDecimal(text, { maxScale: 3 });
  if (!r.ok) return r;
  if (r.value === null) return { ok: false, error: 'Vul het aantal in' };
  if (tooBig(r.value)) return { ok: false, error: 'Aantal is te groot' };
  return { ok: true, value: r.value };
}

/** Correctie (A13): met + of -, niet 0; ook het typografische minteken (−) van een telefoontoetsenbord. */
export function parseDelta(text: string): Parsed {
  const clean = text.trim().replace(/[−‒–]/g, '-').replace(/^\+/, '');
  const r = parseDecimal(clean, { maxScale: 3, allowNegative: true });
  if (!r.ok) return r;
  if (r.value === null) return { ok: false, error: 'Vul het aantal in' };
  if (r.value === '0') return { ok: false, error: 'Een correctie van 0 heeft geen effect' };
  if (tooBig(r.value)) return { ok: false, error: 'Aantal is te groot' };
  return { ok: true, value: r.value };
}

/** Verbruik per week -> per dag (A9 slaat per dag op), 4 decimalen half-up. */
export function parseWeeklyUsage(text: string): Parsed {
  const r = parseDecimal(text, { maxScale: 4 });
  if (!r.ok) return r;
  if (r.value === null) return { ok: false, error: 'Vul het verbruik per week in' };
  const [i, f = ''] = r.value.split('.') as [string, string?];
  const n = BigInt(i + f);
  const den = 7n * 10n ** BigInt(f.length);
  const num = n * 10_000n;
  const daily = (2n * num + den) / (2n * den); // half-up op 4 decimalen
  if (daily > MAX_DAILY_USAGE) return { ok: false, error: 'Verbruik is te groot' };
  const digits = daily.toString().padStart(5, '0');
  const frac = digits.slice(-4).replace(/0+$/, '');
  return { ok: true, value: digits.slice(0, -4) + (frac ? '.' + frac : '') };
}

/** Verbruik per dag (string van de backend) -> per week in nl-notatie. */
export function weeklyUsage(daily: string | null | undefined): string {
  if (daily === null || daily === undefined || daily === '') return '—';
  return formatDecimalNl(multiplyDecimal(daily, '7', 2));
}

const STATUS: Record<string, { icon: string; text: string; tone: string }> = {
  out: { icon: '⛔', text: 'Op', tone: 'error' },
  reorder_now: { icon: '⚠', text: 'Nu bestellen', tone: 'warn' },
  reorder_soon: { icon: '⏳', text: 'Binnenkort', tone: 'info' },
  unknown: { icon: '❔', text: 'Onbekend', tone: 'muted' },
  ok: { icon: '✓', text: 'Voldoende', tone: 'ok' },
};

/** Status nooit alleen met kleur: altijd icoon + tekst (WCAG 1.4.1). */
export function statusInfo(status: string): { icon: string; text: string; tone: string } {
  return STATUS[status] ?? STATUS['unknown']!;
}

const METHOD: Record<string, string> = { counts: 'geteld', orders: 'uit bestellingen', manual: 'handmatig', insufficient_data: 'te weinig data' };
export function methodLabel(method: string): string {
  return METHOD[method] ?? 'te weinig data';
}

export function filterItems(items: DashItem[], q: string, categoryId: string): DashItem[] {
  const needle = q.trim().toLowerCase();
  return items.filter((i) => (needle === '' || i.name.toLowerCase().includes(needle)) && (categoryId === '' || i.categoryId === categoryId));
}

/** Zonder sleutel: volgorde van de server (status, dan verwacht-op). Lege waarden staan altijd onderaan; gelijke waarden behouden hun volgorde. */
export function sortItems(items: DashItem[], key: SortKey | null, dir: SortDir): DashItem[] {
  if (key === null) return [...items];
  const sign = dir === 'asc' ? 1 : -1;
  const value = (i: DashItem): string | number | null => {
    switch (key) {
      case 'name': return i.name.toLowerCase();
      case 'category': return i.categoryName.toLowerCase();
      case 'expected': return Number(i.expectedQty);
      case 'usage': return i.dailyUsage == null ? null : Number(i.dailyUsage);
      case 'stockout': return i.predictedStockoutOn ?? null;
    }
  };
  return items
    .map((item, index) => ({ item, index, v: value(item) }))
    .sort((a, b) => {
      if (a.v === null && b.v === null) return a.index - b.index;
      if (a.v === null) return 1;
      if (b.v === null) return -1;
      const c = typeof a.v === 'string' ? a.v.localeCompare(b.v as string, 'nl') : a.v - (b.v as number);
      return c !== 0 ? sign * c : a.index - b.index;
    })
    .map((x) => x.item);
}
