// implements: [S9, A23, DR7, AC123, AC125, T35] — bestellijst: aanpasbare aantallen, totalen en CSV zoals de server (puur, geen I/O)
import type { components } from '../api/schema';
import { parseDecimal } from '../shared/decimal-input';
import { multiplyDecimal } from '../shared/decimal-math';

export type OrderList = components['schemas']['OrderList'];
export type OrderGroupView = components['schemas']['OrderGroup'];
export type OrderItemView = components['schemas']['OrderItem'];

export interface OrderLine {
  productId: string; name: string; unit: string; status: string; expectedQty: string; suggestedUnits: number; priceCents: number | null;
  sku: string | null; orderUnit: string | null; unitsPerPack: string | null; packs: number | null; alertId: string | null; alertStatus: string | null;
}

export function toLine(i: OrderItemView): OrderLine {
  return {
    productId: i.productId, name: i.name, unit: i.unit, status: i.status, expectedQty: i.expectedQty, suggestedUnits: i.suggestedUnits, priceCents: i.lastUnitPriceCents ?? null,
    sku: i.article?.sku ?? null, orderUnit: i.article?.orderUnit ?? null, unitsPerPack: i.article?.unitsPerPack ?? null, packs: i.article?.packs ?? null,
    alertId: i.alertId ?? null, alertStatus: i.alertStatus ?? null,
  };
}

/** Met artikel bestel je in verpakkingen, anders in eenheden. */
export function qtyText(l: OrderLine): string {
  return String(l.unitsPerPack !== null && l.packs !== null ? l.packs : l.suggestedUnits);
}

const trimDecimal = (s: string): string => (s.includes('.') ? s.replace(/0+$/, '').replace(/\.$/, '') : s);

/** Eenheden die bij dit aantal horen: verpakkingen x per verpakking, of het aantal zelf. */
export function unitsFor(l: OrderLine, qty: number): string {
  return l.unitsPerPack !== null ? trimDecimal(multiplyDecimal(String(qty), l.unitsPerPack, 3)) : String(qty);
}

/** Regeltotaal in hele centen, half-up (zoals de server). */
export function lineTotalCents(units: string, priceCents: number | null): number | null {
  return priceCents === null ? null : Number(multiplyDecimal(units, String(priceCents), 0));
}

export function totals(lineTotals: (number | null)[]): { subtotal: number | null } {
  const known = lineTotals.filter((x): x is number => x !== null);
  return { subtotal: known.length === 0 ? null : known.reduce((a, b) => a + b, 0) };
}

const MAX_QTY = 100_000;
export function parseOrderQty(text: string): { ok: true; value: number } | { ok: false; error: string } {
  const r = parseDecimal(text, { maxScale: 0 });
  if (!r.ok) return r;
  if (r.value === null) return { ok: false, error: 'Vul het aantal in' };
  const n = Number(r.value);
  if (n > MAX_QTY) return { ok: false, error: 'Aantal is te groot' };
  return { ok: true, value: n };
}

/** CSV-veld: formuleteken vooraan krijgt een ' (CSV-injectie); ; " en regeleinden worden aangehaald. */
export function csvText(value: string | null): string {
  const v = value ?? '';
  const safe = v !== '' && '=+-@\t\r'.includes(v[0]!) ? `'${v}` : v;
  return /[;"\n\r]/.test(safe) ? `"${safe.replace(/"/g, '""')}"` : safe;
}

const euro = (cents: number | null): string => (cents === null ? '' : `${Math.trunc(cents / 100)},${String(cents % 100).padStart(2, '0')}`);
const scale3 = (s: string): string => { const [i, f = ''] = s.split('.') as [string, string?]; return `${i},${f.padEnd(3, '0').slice(0, 3)}`; };
const HEADER = ['Leverancier', 'Product', 'SKU', 'Verwacht', 'Eenheid', 'Voorgesteld aantal (eenheden)', 'Besteleenheid', 'Aantal verpakkingen', 'Laatste prijs per eenheid (EUR)', 'Regeltotaal (EUR)'];

export interface CsvLine { name: string; sku: string | null; expectedQty: string; unit: string; units: string; orderUnit: string | null; packs: number | null; priceCents: number | null; totalCents: number | null }

/** Zelfde indeling als de server (OrderCsv): BOM, ; als scheiding, decimaalkomma, CRLF. */
export function orderCsv(groups: { supplierName: string | null; lines: CsvLine[] }[]): string {
  const rows = groups.flatMap((g) => g.lines.map((l) => [
    csvText(g.supplierName ?? 'Onbekend'), csvText(l.name), csvText(l.sku), scale3(l.expectedQty), csvText(l.unit), l.units, csvText(l.orderUnit),
    l.packs === null ? '' : String(l.packs), euro(l.priceCents), euro(l.totalCents),
  ].join(';')));
  return '﻿' + [HEADER.join(';'), ...rows].map((r) => r + '\r\n').join('');
}
