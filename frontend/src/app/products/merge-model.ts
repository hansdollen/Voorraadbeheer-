// implements: [S4, A10, A24, DR9, AS28, AC126, AC127, T35] — samenvoegen: factor en preview-regels (puur, geen I/O)
import type { components } from '../api/schema';
import { parseDecimal } from '../shared/decimal-input';
import { formatDecimalNl } from '../shared/money';
import { multiplyDecimal } from '../shared/decimal-math';

export type MergePreview = components['schemas']['MergePreview'];

/** Backend (MergeMath.checkFactor): groter dan 0, maximaal 6 decimalen, kleiner dan 1.000.000. */
export function parseFactor(text: string): { ok: true; value: string } | { ok: false; error: string } {
  const r = parseDecimal(text, { maxScale: 6, allowNegative: true });
  if (!r.ok) return r;
  if (r.value === null) return { ok: false, error: 'Vul een factor in' };
  if (r.value.startsWith('-') || /^0(\.0+)?$/.test(r.value)) return { ok: false, error: 'Factor moet groter dan 0 zijn' };
  if (r.value.split('.')[0]!.length > 6) return { ok: false, error: 'Factor moet kleiner dan 1.000.000 zijn' };
  return { ok: true, value: r.value };
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** Het effect van het samenvoegen in gewone taal (A24), voor het voorbeeld en de bevestiging. */
export function previewLines(p: MergePreview, targetUnit: string, sourceUnit: string): string[] {
  const lines = [
    `Doelproduct nu: ${formatDecimalNl(p.expectedBefore)} ${targetUnit}`,
    `Dit product nu: ${formatDecimalNl(p.expectedSource)} ${sourceUnit}`,
    `Na samenvoegen: ${formatDecimalNl(p.expectedAfter)} ${targetUnit}`,
    p.articlesMoving === 0 ? 'Geen artikelen om te verhuizen' : p.articlesMoving === 1 ? '1 artikel verhuist naar het doelproduct' : `${p.articlesMoving} artikelen verhuizen naar het doelproduct`,
    p.alertsClosing === 0 ? 'Geen meldingen die sluiten' : `${plural(p.alertsClosing, 'melding wordt', 'meldingen worden')} gesloten`,
  ];
  if (p.newUsagePerDay != null) lines.push(`Verbruik wordt: ${formatDecimalNl(multiplyDecimal(p.newUsagePerDay, '7', 2))} ${targetUnit} per week`);
  return lines;
}
