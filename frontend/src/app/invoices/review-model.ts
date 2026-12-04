import type { components } from '../api/schema';
export type InvoiceDetail = components['schemas']['InvoiceDetail'];
export type LineEdit = components['schemas']['LineEdit'];
export interface DraftLine { lineNo: number; quantity: string; unitsPerPack: string | null; lineTotalCents: number | null; product: { id: string; name: string; stockUnit: string } | null; newProduct: { name: string; categoryId: string | null; stockUnit: string } | null; ignored: boolean; added: boolean; description: string; lineType: string; matchStatus: string | null; [k: string]: unknown }
export interface Draft { lines: DraftLine[]; totalExclCents: number | null; [k: string]: unknown }
export function fromDetail(_d: InvoiceDetail): Draft { return { lines: [], totalExclCents: null }; }
export function badge(_l: DraftLine): string | null { return 'TODO'; }
export function blockers(_d: Draft): string[] { return ['TODO']; }
export function toUpdate(_d: Draft, _o: InvoiceDetail): { version: number; lines: LineEdit[] } { return { version: -1, lines: [] }; }
export function sumState(_d: Draft): { state: string; diffCents: number } { return { state: 'TODO', diffCents: -1 }; }
export function conversionText(_l: DraftLine): string | null { return 'TODO'; }
