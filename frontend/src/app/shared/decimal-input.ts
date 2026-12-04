// implements: [ux.a11y, T20] — nl-NL decimale invoer (komma en punt), als string zodat er geen float-afronding is
export type ParseResult = { ok: true; value: string | null } | { ok: false; error: string };
export interface DecimalOptions { allowNegative?: boolean; maxScale?: number }

export function parseDecimal(_input: string, _opts: DecimalOptions = {}): ParseResult {
  return { ok: false, error: 'TODO' };
}

export function formatDecimal(_value: string | null): string {
  return 'TODO';
}
