// implements: [DR8, ux.a11y, T22] — exact rekenen met decimale strings via BigInt (geen float), HALF_UP zoals de backend
import { parseDecimal } from './decimal-input';

function toScaled(s: string): { n: bigint; scale: number } {
  const neg = s.startsWith('-');
  const [i, f = ''] = (neg ? s.slice(1) : s).split('.') as [string, string?];
  const n = BigInt((i || '0') + f);
  return { n: neg ? -n : n, scale: f.length };
}

function fromScaled(n: bigint, scale: number): string {
  const neg = n < 0n;
  let digits = (neg ? -n : n).toString().padStart(scale + 1, '0');
  let out = scale > 0 ? `${digits.slice(0, -scale)}.${digits.slice(-scale)}` : digits;
  if (out.includes('.')) out = out.replace(/0+$/, '').replace(/\.$/, '');
  digits = out;
  return neg && digits !== '0' ? '-' + digits : digits;
}

/** a x b afgerond op `scale` decimalen, HALF_UP (weg van nul bij precies .5), zoals BigDecimal.setScale(scale, HALF_UP). */
export function multiplyDecimal(a: string, b: string, scale = 3): string {
  const x = toScaled(a);
  const y = toScaled(b);
  let prod = x.n * y.n;
  const s = x.scale + y.scale;
  if (s > scale) {
    const div = 10n ** BigInt(s - scale);
    const neg = prod < 0n;
    const abs = neg ? -prod : prod;
    let q = abs / div;
    if ((abs % div) * 2n >= div) q += 1n;
    prod = neg ? -q : q;
    return fromScaled(prod, scale);
  }
  return fromScaled(prod, s);
}

export type CentsResult = { ok: true; value: number | null } | { ok: false; error: string };

/** Euro-invoer (nl-NL, komma of punt) -> centen als geheel getal. */
export function eurosToCents(input: string, opts: { allowNegative?: boolean } = {}): CentsResult {
  const r = parseDecimal(input, { maxScale: 2, allowNegative: opts.allowNegative });
  if (!r.ok) return r;
  if (r.value === null) return { ok: true, value: null };
  const { n, scale } = toScaled(r.value);
  const cents = n * 10n ** BigInt(2 - scale);
  if (cents > BigInt(Number.MAX_SAFE_INTEGER) || cents < -BigInt(Number.MAX_SAFE_INTEGER)) return { ok: false, error: 'Bedrag te groot' };
  return { ok: true, value: Number(cents) };
}

/** Centen -> invoerwaarde "1234,50" (zonder duizendtalpunten, zodat bewerken eenduidig blijft). */
export function centsToEuroInput(cents: number | null): string {
  if (cents === null) return '';
  const neg = cents < 0;
  const abs = Math.abs(cents);
  return `${neg ? '-' : ''}${Math.trunc(abs / 100)},${(abs % 100).toString().padStart(2, '0')}`;
}
