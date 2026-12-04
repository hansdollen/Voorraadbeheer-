// implements: [DR8, ux.a11y, T22] — exacte decimale rekensom (aantal x per verpakking) en euro-invoer naar centen, zonder float
import { centsToEuroInput, eurosToCents, multiplyDecimal } from './decimal-math';

describe('multiplyDecimal (HALF_UP, scale 3 zoals PackConversion)', () => {
  it.each([
    ['5', '100', '500'],
    ['2.5', '12', '30'],
    ['0.333', '3', '0.999'],
    ['1.0005', '1', '1.001'],
    ['1.0004', '1', '1'],
    ['-2', '50', '-100'],
    ['-1.0005', '1', '-1.001'],
    ['9007199254740993', '10', '90071992547409930'],
    ['0.1', '0.2', '0.02'],
  ])('%s x %s = %s', (a, b, r) => {
    expect(multiplyDecimal(a, b)).toBe(r);
  });
});

describe('eurosToCents', () => {
  it.each([
    ['12,34', 1234],
    ['12.34', 1234],
    ['1.234,5', 123450],
    ['0,07', 7],
    ['-3,50', -350],
    ['100', 10000],
  ])('%s -> %i', (input, cents) => {
    expect(eurosToCents(input, { allowNegative: true })).toEqual({ ok: true, value: cents });
  });

  it('meer dan 2 decimalen -> fout; leeg -> null', () => {
    expect(eurosToCents('1,234')).toEqual({ ok: false, error: 'Maximaal 2 cijfers achter de komma' });
    expect(eurosToCents('')).toEqual({ ok: true, value: null });
  });

  it('grens veilig geheel getal: exact tot 2^53-1 centen, daarboven fout (geen float-afronding)', () => {
    expect(eurosToCents('90071992547409,91')).toEqual({ ok: true, value: 9007199254740991 });
    expect(eurosToCents('90071992547409,93')).toEqual({ ok: false, error: 'Bedrag te groot' });
  });

  it('negatief alleen als toegestaan (kortingsregel)', () => {
    expect(eurosToCents('-1')).toEqual({ ok: false, error: 'Vul een getal van 0 of meer in' });
  });

  it('centsToEuroInput: 123450 -> "1234,50", -7 -> "-0,07", null -> ""', () => {
    expect(centsToEuroInput(123450)).toBe('1234,50');
    expect(centsToEuroInput(-7)).toBe('-0,07');
    expect(centsToEuroInput(null)).toBe('');
  });
});
