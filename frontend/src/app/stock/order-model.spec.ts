// implements: [S9, A23, DR7, AC123, AC125, T35] — bestellijst: aanpasbare aantallen, totalen en CSV
import { csvText, lineTotalCents, orderCsv, parseOrderQty, qtyText, toLine, totals, unitsFor, type OrderItemView } from './order-model';

const item = (over: Partial<OrderItemView> = {}): OrderItemView => ({
  productId: 'p', name: 'Handschoen S', unit: 'stuk', status: 'reorder_now', expectedQty: '4.000', suggestedUnits: 250, lastUnitPriceCents: 12, lineTotalCents: 3000, ...over,
});
const art = { id: 'a1', sku: 'HS-1', orderUnit: 'doos', unitsPerPack: '100.000', packs: 3 };

describe('AC123 bestellijst: aantallen en totalen', () => {
  it('aantal-tekst: met artikel het aantal verpakkingen, zonder artikel het aantal eenheden', () => {
    expect(qtyText(toLine(item({ article: art })))).toBe('3');
    expect(qtyText(toLine(item()))).toBe('250');
  });

  it('eenheden = verpakkingen x per verpakking (decimaal), zonder artikel gelijk aan het aantal', () => {
    expect(unitsFor(toLine(item({ article: art })), 3)).toBe('300');
    expect(unitsFor(toLine(item({ article: { ...art, unitsPerPack: '0.500' } })), 3)).toBe('1.5');
    expect(unitsFor(toLine(item()), 250)).toBe('250');
    expect(unitsFor(toLine(item({ article: art })), 0)).toBe('0');
  });

  it('regeltotaal = eenheden x prijs per eenheid, half-up op hele centen; zonder prijs leeg', () => {
    expect(lineTotalCents('300', 12)).toBe(3600);
    expect(lineTotalCents('1.5', 5)).toBe(8); // 7,5 -> 8
    expect(lineTotalCents('1.5', 3)).toBe(5); // 4,5 -> 5
    expect(lineTotalCents('0.3', 5)).toBe(2); // 1,5 -> 2
    expect(lineTotalCents('2', 5)).toBe(10);
    expect(lineTotalCents('0', 5)).toBe(0);
    expect(lineTotalCents('3', null)).toBeNull();
  });

  it('subtotaal telt alleen regels met prijs; zonder enige prijs is het leeg; totaal telt alles', () => {
    expect(totals([3600, null, 400])).toEqual({ subtotal: 4000 });
    expect(totals([null, null])).toEqual({ subtotal: null });
    expect(totals([])).toEqual({ subtotal: null });
    expect(totals([0, 5])).toEqual({ subtotal: 5 });
  });

  it('invoer: heel getal 0 of meer, grens 100.000; komma-decimaal, negatief en leeg worden geweigerd', () => {
    expect(parseOrderQty('3')).toEqual({ ok: true, value: 3 });
    expect(parseOrderQty(' 0 ')).toEqual({ ok: true, value: 0 });
    expect(parseOrderQty('100000')).toEqual({ ok: true, value: 100000 });
    expect(parseOrderQty('100001')).toEqual({ ok: false, error: 'Aantal is te groot' });
    expect(parseOrderQty('2,5')).toEqual({ ok: false, error: 'Vul een heel getal in' });
    expect(parseOrderQty('-1')).toEqual({ ok: false, error: 'Vul een getal van 0 of meer in' });
    expect(parseOrderQty('')).toEqual({ ok: false, error: 'Vul het aantal in' });
    expect(parseOrderQty('abc')).toEqual({ ok: false, error: 'Vul een getal in' });
  });
});

describe('AC125 bestellijst: CSV zoals de server', () => {
  it('tekstvelden: formuleteken-prefix en aanhalen bij ; " of regeleinde', () => {
    expect(csvText('Handschoen')).toBe('Handschoen');
    expect(csvText('=SOM(A1)')).toBe("'=SOM(A1)");
    expect(csvText('+31')).toBe("'+31");
    expect(csvText('-x')).toBe("'-x");
    expect(csvText('@a')).toBe("'@a");
    expect(csvText('a;b')).toBe('"a;b"');
    expect(csvText('zeg "hoi"')).toBe('"zeg ""hoi"""');
    expect(csvText('regel\nbreak')).toBe('"regel\nbreak"');
    expect(csvText(null)).toBe('');
  });

  it('bestand: BOM, kop, ; als scheiding, decimaalkomma, aangepaste aantallen, onbekende leverancier', () => {
    const csv = orderCsv([
      { supplierName: 'Henry Schein', lines: [{ name: 'Handschoen S', sku: 'HS-1', expectedQty: '4.000', unit: 'stuk', units: '300', orderUnit: 'doos', packs: 3, priceCents: 12, totalCents: 3600 }] },
      { supplierName: null, lines: [{ name: '=Rare;naam', sku: null, expectedQty: '0.5', unit: 'fles', units: '2', orderUnit: null, packs: null, priceCents: null, totalCents: null }] },
    ]);
    expect(csv).toBe(
      '﻿Leverancier;Product;SKU;Verwacht;Eenheid;Voorgesteld aantal (eenheden);Besteleenheid;Aantal verpakkingen;Laatste prijs per eenheid (EUR);Regeltotaal (EUR)\r\n' +
      'Henry Schein;Handschoen S;HS-1;4,000;stuk;300;doos;3;0,12;36,00\r\n' +
      'Onbekend;"\'=Rare;naam";;0,500;fles;2;;;;\r\n',
    );
  });
});
