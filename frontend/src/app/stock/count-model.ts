// implements: [S5, A12, ux.a11y, AC121, T35] — regels van het tellen bouwen en groeperen (puur, geen I/O)
import { parseCount } from './stock-model';
import type { DashItem } from './stock-model';

export type { DashItem };
export interface CountEntry { productId: string; text: string }
export interface CountLineBody { productId: string; countedQty: string; countedOn?: string }
export type CountBuild = { ok: true; lines: CountLineBody[] } | { ok: false; errors: Record<string, string>; message: string };

const MAX_LINES = 500; // backend: maximaal 500 regels per keer
const ISO = /^\d{4}-\d{2}-\d{2}$/;

/** Lege regels overslaan; geen enkele geldige regel of een fout = niets versturen. Datum alleen meesturen als die van vandaag afwijkt. */
export function buildCountLines(entries: CountEntry[], date: string, today: string): CountBuild {
  const lines: CountLineBody[] = [];
  const errors: Record<string, string> = {};
  for (const e of entries) {
    if (e.text.trim() === '') continue;
    const q = parseCount(e.text);
    if (q.ok) lines.push({ productId: e.productId, countedQty: q.value });
    else errors[e.productId] = q.error;
  }
  if (Object.keys(errors).length > 0) return { ok: false, errors, message: 'Controleer de gemarkeerde aantallen' };
  if (lines.length === 0) return { ok: false, errors: {}, message: 'Vul minstens één aantal in' };
  if (lines.length > MAX_LINES) return { ok: false, errors: {}, message: `Maximaal ${MAX_LINES} producten per keer` };
  if (date !== '' && date !== today) {
    if (!ISO.test(date)) return { ok: false, errors: {}, message: 'Vul een geldige datum in' };
    if (date > today) return { ok: false, errors: {}, message: 'De datum mag niet in de toekomst liggen' };
    for (const l of lines) l.countedOn = date;
  }
  return { ok: true, lines };
}

export interface CategoryGroup { categoryId: string; name: string; items: DashItem[] }

export function groupByCategory(items: DashItem[]): CategoryGroup[] {
  const m = new Map<string, CategoryGroup>();
  for (const i of items) {
    const g = m.get(i.categoryId) ?? { categoryId: i.categoryId, name: i.categoryName, items: [] };
    g.items.push(i);
    m.set(i.categoryId, g);
  }
  const by = (a: string, b: string) => a.localeCompare(b, 'nl');
  return [...m.values()].sort((a, b) => by(a.name, b.name)).map((g) => ({ ...g, items: [...g.items].sort((a, b) => by(a.name, b.name)) }));
}
