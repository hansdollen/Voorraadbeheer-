// implements: [S2, ux.a11y, T21] — statuschips: tekst + icoon (nooit alleen kleur)
export interface StatusInfo { status: string; label: string; icon: string; tone: 'info' | 'warn' | 'error' | 'ok' | 'muted'; filter?: string }

export const STATUS: StatusInfo[] = [
  { status: 'needs_review', label: 'Te controleren', icon: '✎', tone: 'warn', filter: 'needs_review' },
  { status: 'extracting', label: 'Wordt gelezen', icon: '⟳', tone: 'info', filter: 'extracting' },
  { status: 'uploaded', label: 'Wordt gelezen', icon: '⟳', tone: 'info' },
  { status: 'extraction_failed', label: 'Mislukt', icon: '✕', tone: 'error', filter: 'extraction_failed' },
  { status: 'booked', label: 'Geboekt', icon: '✓', tone: 'ok', filter: 'booked' },
  { status: 'rejected', label: 'Afgewezen', icon: '⊘', tone: 'muted', filter: 'rejected' },
  { status: 'reversed', label: 'Teruggedraaid', icon: '↺', tone: 'muted', filter: 'reversed' },
];

export const READING = new Set(['uploaded', 'extracting']);

export function statusInfo(s: string): StatusInfo {
  return STATUS.find((x) => x.status === s) ?? { status: s, label: 'Onbekend', icon: '?', tone: 'muted' };
}
