// implements: [T21] — centen (integer) -> euro in nl-NL zonder float-rekenwerk op het bedrag zelf
export function formatCents(cents: number | null | undefined): string {
  if (cents === null || cents === undefined) return '—';
  const neg = cents < 0;
  const abs = Math.abs(cents);
  const euros = Math.trunc(abs / 100).toString().replace(/\B(?=(\d{3})+(?!\d))/g, '.');
  const rest = (abs % 100).toString().padStart(2, '0');
  return `${neg ? '-' : ''}€ ${euros},${rest}`;
}

/** ISO-datum (yyyy-mm-dd) -> d-M-yyyy zoals de backend-meldingen; zonder tijdzone-omrekening. */
export function formatIsoDate(iso: string | null | undefined): string {
  const m = iso?.match(/^(\d{4})-(\d{2})-(\d{2})$/);
  return m ? `${Number(m[3])}-${Number(m[2])}-${m[1]}` : '—';
}

/** Decimale string van de backend ("12.500") -> nl-weergave zonder overbodige nullen ("12,5"), duizendtallen met punt. */
export function formatDecimalNl(s: string | null | undefined): string {
  const m = s?.trim().match(/^(-?)(\d+)(?:\.(\d+))?$/);
  if (!m) return '—';
  const frac = (m[3] ?? '').replace(/0+$/, '');
  const int = m[2]!.replace(/^0+(?=\d)/, '').replace(/\B(?=(\d{3})+(?!\d))/g, '.');
  return `${m[1] && (int !== '0' || frac) ? '-' : ''}${int}${frac ? ',' + frac : ''}`;
}
