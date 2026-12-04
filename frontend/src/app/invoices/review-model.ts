// implements: [S3, A4, A5, DR4, DR6, DR8, AC40, AC42, T22] — conceptstaat van een factuur (pure functies, los van het scherm getest)
import type { components } from '../api/schema';
import { formatDecimal } from '../shared/decimal-input';
import { multiplyDecimal } from '../shared/decimal-math';

export type InvoiceDetail = components['schemas']['InvoiceDetail'];
export type LineEdit = components['schemas']['LineEdit'];
export type LinesUpdate = { version: number; lines: LineEdit[] };
export interface PickedProduct { id: string; name: string; stockUnit: string }
export interface NewProductDraft { name: string; categoryId: string | null; stockUnit: string }

export interface DraftLine {
  lineNo: number;
  description: string;
  sku: string | null;
  quantity: string;
  unitRaw: string | null;
  unitPriceCents: number | null;
  discountCents: number;
  lineTotalCents: number | null;
  lineType: string;
  product: PickedProduct | null;
  newProduct: NewProductDraft | null;
  matchStatus: string | null;
  aiConfidence: string | null;
  preselected: boolean;
  unitsPerPack: string | null;
  ignored: boolean;
  added: boolean;
}

export interface Draft { id: string; version: number; status: string; totalExclCents: number | null; lines: DraftLine[] }

/** AI-voorstellen vanaf deze zekerheid staan klaar (DR6, gelijk aan LineMatcher.AI_PRESELECT_THRESHOLD). */
export const AI_PRESELECT = 0.6;
export const SUM_TOLERANCE_MAX_CENTS = 5;

export function fromDetail(d: InvoiceDetail): Draft {
  return {
    id: d.id,
    version: d.version,
    status: d.status,
    totalExclCents: d.totalExclCents ?? null,
    lines: d.lines.map((l) => ({
      lineNo: l.lineNo,
      description: l.rawDescription,
      sku: l.supplierSku ?? null,
      quantity: l.quantity,
      unitRaw: l.unitRaw ?? null,
      unitPriceCents: l.unitPriceCents ?? null,
      discountCents: l.discountCents,
      lineTotalCents: l.lineTotalCents ?? null,
      lineType: l.lineType,
      product: l.productId ? { id: l.productId, name: l.productName ?? '', stockUnit: l.productStockUnit ?? '' } : null,
      newProduct: null,
      matchStatus: l.matchStatus ?? null,
      aiConfidence: l.aiConfidence ?? null,
      preselected: l.preselected,
      unitsPerPack: l.unitsPerPack ?? null,
      ignored: l.matchStatus === 'ignored',
      added: false,
    })),
  };
}

export function badge(l: DraftLine): string | null {
  if (l.ignored) return 'genegeerd';
  if (l.newProduct || l.matchStatus === 'new_product') return 'nieuw';
  switch (l.matchStatus) {
    case 'auto_sku': return 'auto';
    case 'ai_suggested': return `AI ${Math.round(Number(l.aiConfidence ?? 0) * 100)}%`;
    case 'confirmed': return 'bevestigd';
    default: return null;
  }
}

const isZero = (s: string | null) => s === null || s.trim() === '' || /^-?0*(\.0*)?$/.test(s);
const norm = (s: string | null) => (s === null ? null : s.includes('.') ? s.replace(/0+$/, '').replace(/\.$/, '') : s);

/** Heeft deze regel een (klaarstaand) product? AI-voorstel onder de drempel telt pas na bevestigen. */
function linked(l: DraftLine): boolean {
  if (l.newProduct) return true;
  if (!l.product) return false;
  return l.matchStatus !== 'ai_suggested' || l.preselected;
}

export function blockers(d: Draft): string[] {
  const out: string[] = [];
  for (const l of d.lines) {
    if (l.lineType !== 'product' || l.ignored) continue;
    const n = l.lineNo;
    if (!linked(l)) out.push(`Regel ${n} heeft nog geen product`);
    if (l.newProduct) {
      if (!l.newProduct.name.trim()) out.push(`Regel ${n}: vul een naam in voor het nieuwe product`);
      if (!l.newProduct.categoryId) out.push(`Regel ${n}: kies een categorie voor het nieuwe product`);
      if (!l.newProduct.stockUnit.trim()) out.push(`Regel ${n}: vul de voorraadeenheid in`);
    }
    if (isZero(l.quantity)) out.push(`Regel ${n}: vul het aantal in`);
    if (isZero(l.unitsPerPack) || (l.unitsPerPack ?? '').startsWith('-')) out.push(`Regel ${n}: vul aantal per verpakking in`);
  }
  return out;
}

/** A4-body: alleen wat de gebruiker veranderde; ongewijzigde regels gaan niet mee (edited_by_user blijft false). */
export function toUpdate(d: Draft, original: InvoiceDetail): LinesUpdate {
  const lines: LineEdit[] = [];
  for (const l of d.lines) {
    if (l.added) {
      const e: LineEdit = { add: true, description: l.description, quantity: l.quantity, unitPriceCents: l.unitPriceCents, lineTotalCents: l.lineTotalCents, lineType: l.lineType };
      if (l.product) e.productId = l.product.id;
      if (l.newProduct) e.newProduct = l.newProduct;
      if (l.unitsPerPack) e.unitsPerPack = l.unitsPerPack;
      if (l.ignored) e.ignore = true;
      lines.push(e);
      continue;
    }
    const o = original.lines.find((x) => x.lineNo === l.lineNo);
    if (!o) continue;
    const e: LineEdit = { lineNo: l.lineNo };
    if (norm(l.quantity) !== norm(o.quantity)) e.quantity = l.quantity;
    if (l.unitPriceCents !== (o.unitPriceCents ?? null)) e.unitPriceCents = l.unitPriceCents;
    if (l.lineTotalCents !== (o.lineTotalCents ?? null)) e.lineTotalCents = l.lineTotalCents;
    if (l.lineType !== o.lineType) e.lineType = l.lineType;
    if (norm(l.unitsPerPack) !== norm(o.unitsPerPack ?? null) && l.unitsPerPack !== null) e.unitsPerPack = l.unitsPerPack;
    const wasIgnored = o.matchStatus === 'ignored';
    if (l.ignored !== wasIgnored) e.ignore = l.ignored;
    if (!l.ignored) {
      if (l.newProduct) e.newProduct = l.newProduct;
      else if (l.product && (l.product.id !== o.productId || (l.matchStatus === 'confirmed' && o.matchStatus !== 'confirmed'))) e.productId = l.product.id;
    }
    if (Object.keys(e).length > 1) lines.push(e);
  }
  return { version: d.version, lines };
}

export function sumState(d: Draft): { state: 'ok' | 'mismatch' | 'unknown'; diffCents: number } {
  const totals = d.lines.map((l) => l.lineTotalCents);
  if (d.totalExclCents === null || totals.length === 0 || totals.some((t) => t === null)) return { state: 'unknown', diffCents: 0 };
  const sum = totals.reduce<number>((a, b) => a + (b as number), 0);
  const diff = Math.abs(sum - d.totalExclCents);
  const tolerance = Math.min(totals.length, SUM_TOLERANCE_MAX_CENTS);
  return { state: diff <= tolerance ? 'ok' : 'mismatch', diffCents: diff };
}

/** DR8 live omrekening: "5 doos × 100 = 500 stuk". */
export function conversionText(l: DraftLine): string | null {
  const unit = l.product?.stockUnit || l.newProduct?.stockUnit;
  if (l.lineType !== 'product' || !unit || isZero(l.unitsPerPack) || isZero(l.quantity)) return null;
  const total = multiplyDecimal(l.quantity, l.unitsPerPack as string);
  return `${formatDecimal(norm(l.quantity))} ${l.unitRaw || 'verpakking'} × ${formatDecimal(norm(l.unitsPerPack))} = ${formatDecimal(total)} ${unit}`;
}

/** Concept (bewaarde A4-wijzigingen) terugzetten op een vers geladen factuur. */
export type DraftEdit = LineEdit & { productName?: string; productStockUnit?: string };

/** Wat lokaal bewaard wordt: de A4-wijzigingen plus naam/eenheid van gekozen producten (voor weergave na herstel). */
export function draftEdits(d: Draft, original: InvoiceDetail): DraftEdit[] {
  return toUpdate(d, original).lines.map((e) => {
    const l = d.lines.find((x) => !x.added && x.lineNo === e.lineNo);
    return e.productId && l?.product ? { ...e, productName: l.product.name, productStockUnit: l.product.stockUnit } : e;
  });
}

export function applyEdits(d: Draft, edits: DraftEdit[]): void {
  for (const e of edits) {
    if (e.add) continue; // toegevoegde regels worden niet hersteld: te weinig context, gebruiker voegt opnieuw toe
    const l = d.lines.find((x) => x.lineNo === e.lineNo);
    if (!l) continue;
    if (e.quantity != null) l.quantity = e.quantity;
    if (e.unitPriceCents !== undefined) l.unitPriceCents = e.unitPriceCents ?? null;
    if (e.lineTotalCents !== undefined) l.lineTotalCents = e.lineTotalCents ?? null;
    if (e.lineType) l.lineType = e.lineType;
    if (e.unitsPerPack != null) l.unitsPerPack = e.unitsPerPack;
    if (e.ignore != null) l.ignored = e.ignore;
    if (e.newProduct) l.newProduct = { name: e.newProduct.name ?? '', categoryId: e.newProduct.categoryId ?? null, stockUnit: e.newProduct.stockUnit ?? '' };
    if (e.productId && l.product?.id !== e.productId) {
      l.product = { id: e.productId, name: e.productName ?? '', stockUnit: e.productStockUnit ?? '' };
      l.matchStatus = 'confirmed';
    } else if (e.productId) {
      l.matchStatus = 'confirmed';
    }
  }
}
