// implements: [S4, S5, A27, A28, AC147, T42] — modelregels: welke telling kan worden ingetrokken/gecorrigeerd, voorbeeldbestand, samenvatting voorbeeld
import type { components } from '../api/schema';

export type CountView = components['schemas']['CountView'];
export interface ImportLine {
  line: number; productId?: string | null; productName?: string | null; foundVia?: string | null; qty?: string | null; countedOn?: string | null;
  expectedNow?: string | null; lastCountOn?: string | null; warning?: string | null; error?: string | null;
}
export interface ImportPreview { lines: ImportLine[]; valid: boolean; importToken?: string | null }

/** Statisch voorbeeldbestand (S5): kopregel + 2 regels, zoals Excel NL het opslaat (puntkomma, BOM, CRLF). */
export const EXAMPLE_CSV = '\uFEFFproduct;aantal;datum\r\nHandschoenen nitril M;12;\r\n6033A2;4,5;15-03-2026\r\n';

/** A27: alleen de laatste niet-ingetrokken telling (nieuwste telldatum; bij gelijke datum de eerste in serververvolgorde); merge-startpunt nooit. */
export function voidableCountId(counts: CountView[]): string | null {
  let latest: CountView | null = null;
  for (const c of counts) {
    if (c.voidedAt) continue;
    if (latest === null || c.countedOn > latest.countedOn) latest = c;
  }
  return latest && latest.kind !== 'merge' ? latest.id : null;
}

const regels = (n: number) => `${n} ${n === 1 ? 'regel' : 'regels'}`;

export function importSummary(p: ImportPreview): string {
  const errors = p.lines.filter((l) => l.error).length;
  const ok = p.lines.length - errors;
  const warnings = p.lines.filter((l) => !l.error && l.warning).length;
  const w = warnings > 0 ? ` (${warnings} met waarschuwing)` : '';
  return errors === 0 ? `${regels(ok)} klaar om te importeren${w}` : `${regels(errors)} met fout, ${regels(ok)} goed${w}`;
}
