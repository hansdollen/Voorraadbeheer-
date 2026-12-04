// implements: [ux.a11y, T20] — nl-NL decimale invoer (komma en punt), als string zodat er geen float-afronding is
export type ParseResult = { ok: true; value: string | null } | { ok: false; error: string };
export interface DecimalOptions { allowNegative?: boolean; maxScale?: number }

const NOT_A_NUMBER: ParseResult = { ok: false, error: 'Vul een getal in' };

/**
 * Regels: komt zowel '.' als ',' voor, dan is het laatste teken het decimaalteken en het andere scheidt duizendtallen.
 * Komt één soort meerdere keren voor, dan zijn het duizendtallen ("1.000.000"). Eén keer: decimaalteken ("1.5" en "1,5").
 * Uitkomst is een canonieke decimale string ("1000.5") die de backend als BigDecimal leest.
 */
export function parseDecimal(input: string, opts: DecimalOptions = {}): ParseResult {
  const maxScale = opts.maxScale ?? 3;
  let s = input.trim().replace(/\s/g, '');
  if (s === '') return { ok: true, value: null };
  let negative = false;
  if (s.startsWith('-')) { negative = true; s = s.slice(1); }
  if (!/^[0-9.,]+$/.test(s) || !/[0-9]/.test(s)) return NOT_A_NUMBER;

  const dots = (s.match(/\./g) ?? []).length;
  const commas = (s.match(/,/g) ?? []).length;
  let intPart: string;
  let frac = '';
  if (dots > 0 && commas > 0) {
    const dec = s.lastIndexOf('.') > s.lastIndexOf(',') ? '.' : ',';
    const thousands = dec === '.' ? ',' : '.';
    if ((dec === '.' ? dots : commas) !== 1) return NOT_A_NUMBER;
    [intPart, frac] = s.split(dec) as [string, string];
    if (!validGroups(intPart, thousands)) return NOT_A_NUMBER;
    intPart = intPart.split(thousands).join('');
  } else if (dots + commas === 0) {
    intPart = s;
  } else {
    const sep = dots > 0 ? '.' : ',';
    if (dots + commas === 1) {
      [intPart, frac] = s.split(sep) as [string, string];
    } else {
      if (!validGroups(s, sep)) return NOT_A_NUMBER;
      intPart = s.split(sep).join('');
    }
  }
  if (!/^[0-9]*$/.test(intPart) || !/^[0-9]*$/.test(frac)) return NOT_A_NUMBER;

  frac = frac.replace(/0+$/, '');
  intPart = intPart.replace(/^0+(?=[0-9])/, '') || '0';
  if (frac.length > maxScale) {
    return { ok: false, error: maxScale === 0 ? 'Vul een heel getal in' : `Maximaal ${maxScale} cijfers achter de komma` };
  }
  const isZero = /^0$/.test(intPart) && frac === '';
  if (negative && !isZero && !opts.allowNegative) return { ok: false, error: 'Vul een getal van 0 of meer in' };
  const value = (negative && !isZero ? '-' : '') + intPart + (frac ? '.' + frac : '');
  return { ok: true, value };
}

/** Duizendtal-groepen: eerste groep 1-3 cijfers, daarna precies 3. */
function validGroups(s: string, sep: string): boolean {
  const groups = s.split(sep);
  return groups.every((g, i) => (i === 0 ? /^[0-9]{1,3}$/.test(g) : /^[0-9]{3}$/.test(g)));
}

/** Canonieke decimale string -> nl-NL weergave (punt voor duizendtallen, komma als decimaalteken). */
export function formatDecimal(value: string | null): string {
  if (value === null || value === '') return '';
  const negative = value.startsWith('-');
  const [intRaw, fracRaw = ''] = (negative ? value.slice(1) : value).split('.') as [string, string?];
  const frac = fracRaw.replace(/0+$/, '');
  const intPart = intRaw.replace(/\B(?=(\d{3})+(?!\d))/g, '.');
  return (negative ? '-' : '') + intPart + (frac ? ',' + frac : '');
}
