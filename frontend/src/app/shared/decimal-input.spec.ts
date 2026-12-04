// implements: [ux.a11y, T20] — stack trap: nl-NL komma en punt bij invoer; nooit via float (BigDecimal-strings)
import { formatDecimal, parseDecimal } from './decimal-input';

describe('parseDecimal (nl-NL invoer -> decimale string)', () => {
  it.each([
    ['1,5', '1.5'],
    ['1.5', '1.5'],
    [' 12 ', '12'],
    ['0,125', '0.125'],
    ['1.000,5', '1000.5'],
    ['1,000.5', '1000.5'],
    ['1.000.000', '1000000'],
    ['10,', '10'],
    [',5', '0.5'],
    ['007', '7'],
  ])('%s -> %s', (input, expected) => {
    expect(parseDecimal(input)).toEqual({ ok: true, value: expected });
  });

  it('leeg -> null zonder fout (veld optioneel)', () => {
    expect(parseDecimal('  ')).toEqual({ ok: true, value: null });
  });

  it.each(['abc', '1,2,3x', '1e3', '--1', '1..2', 'NaN', 'Infinity'])('%s -> fout "Vul een getal in"', (input) => {
    expect(parseDecimal(input)).toEqual({ ok: false, error: 'Vul een getal in' });
  });

  it('negatief alleen als toegestaan', () => {
    expect(parseDecimal('-2,5')).toEqual({ ok: false, error: 'Vul een getal van 0 of meer in' });
    expect(parseDecimal('-2,5', { allowNegative: true })).toEqual({ ok: true, value: '-2.5' });
  });

  it('maximaal 3 decimalen (backend scale 3), standaard', () => {
    expect(parseDecimal('1,2345')).toEqual({ ok: false, error: 'Maximaal 3 cijfers achter de komma' });
    expect(parseDecimal('1,25', { maxScale: 0 })).toEqual({ ok: false, error: 'Vul een heel getal in' });
  });

  it('geen float-afronding: grote waarde blijft exact', () => {
    expect(parseDecimal('9007199254740993,125')).toEqual({ ok: true, value: '9007199254740993.125' });
  });
});

describe('formatDecimal (decimale string -> nl-NL weergave)', () => {
  it.each([
    ['1.5', '1,5'],
    ['1000.5', '1.000,5'],
    ['-1234567.125', '-1.234.567,125'],
    ['12', '12'],
    ['0.100', '0,1'],
  ])('%s -> %s', (input, expected) => {
    expect(formatDecimal(input)).toBe(expected);
  });

  it('null -> lege string', () => {
    expect(formatDecimal(null)).toBe('');
  });
});
