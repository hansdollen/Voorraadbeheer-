// implements: [A17, A18, A9, A20, S7, S4, T23] — pure invoerregels (instellingen, aliassen, uitnodiging, productwijzigingen)
export interface ProductOriginal { id: string; name: string; categoryId: string; stockUnit: string; leadTimeDays?: number | null; safetyDays?: number | null; tracking: boolean; status: string; hasMovements: boolean; version: number }
export interface ProductDraft { name: string; categoryId: string; stockUnit: string; leadTime: string; safety: string; tracking: boolean; archived: boolean }

const MAX_ALIASES = 20;
const MAX_ALIAS_LEN = 200;
const UNIT_LOCKED = 'Eenheid kan niet meer gewijzigd worden: er zijn al voorraadbewegingen';

/** Heel getal binnen [0, max]; leeg of iets anders -> null. */
function wholeDays(s: string, max: number): number | null {
  const t = s.trim();
  if (!/^[0-9]{1,3}$/.test(t)) return null;
  const n = Number(t);
  return n <= max ? n : null;
}
const daysError = (max: number) => `Vul een heel getal van 0 tot ${max} in`;

export function validateSettings(v: { lead: string; safety: string; time: string }):
  { ok: true; value: { defaultLeadTimeDays: number; defaultSafetyDays: number; notifyTime: string } } | { ok: false; errors: Record<string, string> } {
  const errors: Record<string, string> = {};
  const lead = wholeDays(v.lead, 60);
  const safety = wholeDays(v.safety, 90);
  if (lead === null) errors['lead'] = daysError(60);
  if (safety === null) errors['safety'] = daysError(90);
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(v.time.trim())) errors['time'] = 'Vul een tijd in als uu:mm, bijvoorbeeld 07:30';
  if (Object.keys(errors).length) return { ok: false, errors };
  return { ok: true, value: { defaultLeadTimeDays: lead as number, defaultSafetyDays: safety as number, notifyTime: v.time.trim() } };
}

/** Regels of komma's; getrimd, lege weg, dubbelen (hoofdletterongevoelig) weg, volgorde behouden. Gelijk aan de backend (A18). */
export function parseAliases(text: string): { ok: true; value: string[] } | { ok: false; error: string } {
  const seen = new Set<string>();
  const out: string[] = [];
  for (const raw of text.split(/[\n,]/)) {
    const a = raw.trim();
    if (!a) continue;
    if (a.length > MAX_ALIAS_LEN) return { ok: false, error: `Een alias mag maximaal ${MAX_ALIAS_LEN} tekens hebben` };
    const k = a.toLowerCase();
    if (seen.has(k)) continue;
    seen.add(k);
    out.push(a);
  }
  if (out.length > MAX_ALIASES) return { ok: false, error: `Maximaal ${MAX_ALIASES} aliassen` };
  return { ok: true, value: out };
}

export function validateInvite(v: { name: string; email: string; role: string }):
  { ok: true; value: { name: string; email: string; role: string } } | { ok: false; errors: Record<string, string> } {
  const errors: Record<string, string> = {};
  const name = v.name.trim();
  const email = v.email.trim();
  if (!name) errors['name'] = 'Vul een naam in';
  else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) errors['email'] = 'Vul een geldig e-mailadres in';
  else if (!['R1', 'R2'].includes(v.role)) errors['role'] = 'Kies een rol';
  if (Object.keys(errors).length) return { ok: false, errors };
  return { ok: true, value: { name, email, role: v.role } };
}

/** PATCH-body voor A9: alleen wat veranderde. Leeg levertijd/veiligheid = terug naar de praktijkstandaard (null). */
export function diffProduct(o: ProductOriginal, d: ProductDraft): { ok: true; patch: Record<string, unknown> } | { ok: false; errors: Record<string, string> } {
  const errors: Record<string, string> = {};
  const patch: Record<string, unknown> = {};
  const name = d.name.trim();
  if (!name) errors['name'] = 'Vul een naam in';
  else if (name !== o.name) patch['name'] = name;
  if (d.categoryId !== o.categoryId) patch['categoryId'] = d.categoryId;
  const unit = d.stockUnit.trim();
  if (unit !== o.stockUnit) {
    if (o.hasMovements) errors['stockUnit'] = UNIT_LOCKED;
    else if (!unit) errors['stockUnit'] = 'Vul een eenheid in';
    else patch['stockUnit'] = unit;
  }
  const days = (key: 'leadTime' | 'safety', max: number, field: 'leadTimeDays' | 'safetyDays') => {
    const t = d[key].trim();
    const next = t === '' ? null : wholeDays(t, max);
    if (t !== '' && next === null) { errors[key] = daysError(max); return; }
    if (next !== (o[field] ?? null)) patch[field] = next;
  };
  days('leadTime', 60, 'leadTimeDays');
  days('safety', 90, 'safetyDays');
  if (d.tracking !== o.tracking) patch['tracking'] = d.tracking;
  const wasArchived = o.status === 'archived';
  if (d.archived !== wasArchived) patch['status'] = d.archived ? 'archived' : 'active';
  return Object.keys(errors).length ? { ok: false, errors } : { ok: true, patch };
}
