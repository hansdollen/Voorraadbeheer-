// implements: [S4, S5, A27, A28, AC147, T42] — modelregels: welke telling kan worden ingetrokken/gecorrigeerd, voorbeeldbestand, samenvatting voorbeeld
import { EXAMPLE_CSV, importSummary, voidableCountId } from './import-model';
import type { CountView, ImportPreview } from './import-model';

const c = (id: string, countedOn: string, extra: Partial<CountView> = {}): CountView =>
  ({ id, kind: 'physical', countedOn, countedQty: '1.000', expectedQtyAtCount: '0.000', source: 'manual', ...extra });

describe('import-model', () => {
  it('AC147: alleen de laatste niet-ingetrokken telling is te corrigeren; merge-startpunt niet; geen tellingen -> null', () => {
    expect(voidableCountId([c('c3', '2026-03-15', { voidedAt: '2026-12-05T10:00:00Z' }), c('c2', '2026-03-01'), c('c1', '2026-02-01')])).toBe('c2');
    // server-volgorde is niet leidend: nieuwste datum wint
    expect(voidableCountId([c('c1', '2026-02-01'), c('c2', '2026-03-01')])).toBe('c2');
    // gelijke datum: de eerste in serververvolgorde (nieuwste aangemaakt) wint
    expect(voidableCountId([c('nieuw', '2026-03-01'), c('oud', '2026-03-01')])).toBe('nieuw');
    expect(voidableCountId([c('m', '2026-03-01', { kind: 'merge' }), c('c1', '2026-02-01')])).toBeNull();
    expect(voidableCountId([c('c1', '2026-02-01', { voidedAt: 'x' })])).toBeNull();
    expect(voidableCountId([])).toBeNull();
  });

  it('AC147: voorbeeldbestand = kopregel + 2 regels, puntkomma, met BOM en CRLF', () => {
    expect(EXAMPLE_CSV.startsWith('﻿product;aantal;datum\r\n')).toBe(true);
    const lines = EXAMPLE_CSV.replace('﻿', '').split('\r\n').filter((l) => l !== '');
    expect(lines.length).toBe(3);
    expect(lines.slice(1).every((l) => l.split(';').length === 3)).toBe(true);
  });

  it('AC147: samenvatting telt fouten en waarschuwingen (enkelvoud/meervoud)', () => {
    const line = (error?: string, warning?: string) => ({ line: 1, qty: '1', countedOn: '2026-12-05', error, warning });
    const p = (lines: ImportPreview['lines'], valid: boolean): ImportPreview => ({ lines, valid });
    expect(importSummary(p([line(), line()], true))).toBe('2 regels klaar om te importeren');
    expect(importSummary(p([line('x'), line()], false))).toBe('1 regel met fout, 1 regel goed');
    expect(importSummary(p([line('x'), line('y'), line(undefined, 'w')], false))).toBe('2 regels met fout, 1 regel goed (1 met waarschuwing)');
    expect(importSummary(p([line(undefined, 'w')], true))).toBe('1 regel klaar om te importeren (1 met waarschuwing)');
    // een waarschuwing op een foute regel telt niet mee (de fout gaat voor)
    expect(importSummary(p([line('x', 'w'), line()], false))).toBe('1 regel met fout, 1 regel goed');
  });
});
