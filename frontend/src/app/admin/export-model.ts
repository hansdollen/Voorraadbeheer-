// implements: [S7, A29, A30, AC136, T39] — periodekeuze voor exports (zelfde regels als de server, A29)
export type CsvKind = 'stock' | 'movements' | 'invoice-lines';

function parse(iso: string): Date | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
  if (!m) return null;
  const d = new Date(Date.UTC(+m[1]!, +m[2]! - 1, +m[3]!));
  return d.getUTCMonth() === +m[2]! - 1 ? d : null;
}

/** from en to inclusief; maximaal 7 jaar: to < from + 7 jaar; 29-02 + 7 jaar = 28-02 (zoals java.time op de server). */
export function validatePeriod(from: string, to: string): string | null {
  const f = parse(from);
  const t = parse(to);
  if (!f || !t) return 'Kies een begin- en einddatum';
  if (f > t) return 'Begindatum ligt na de einddatum';
  const limit = new Date(Date.UTC(f.getUTCFullYear() + 7, f.getUTCMonth(), 1));
  const lastDay = new Date(Date.UTC(limit.getUTCFullYear(), limit.getUTCMonth() + 1, 0)).getUTCDate();
  limit.setUTCDate(Math.min(f.getUTCDate(), lastDay));
  return t < limit ? null : 'Kies een periode van maximaal 7 jaar';
}

export function exportUrl(kind: CsvKind, from: string, to: string): string {
  return kind === 'stock' ? '/api/exports/stock.csv' : `/api/exports/${kind}.csv?from=${from}&to=${to}`;
}

/** Bestandsnaam uit Content-Disposition, anders [fallback]. */
export function fileNameFrom(header: string | null, fallback: string): string {
  const m = header ? /filename="([^"]+)"/.exec(header) : null;
  return m?.[1] ?? fallback;
}
