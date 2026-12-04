// implements: [ux.error_ux.anon, S3, T22] — concept per factuur in sessionStorage; alleen geldig voor dezelfde versie
const key = (id: string) => `voorraad.concept.${id}`;

export function saveDraft(id: string, version: number, lines: unknown[]): void {
  try {
    sessionStorage.setItem(key(id), JSON.stringify({ version, lines }));
  } catch {
    /* opslag vol of uitgeschakeld: concept gaat alleen bij herladen verloren */
  }
}

export function loadDraft(id: string, version: number): unknown[] | null {
  try {
    const raw = sessionStorage.getItem(key(id));
    if (!raw) return null;
    const d = JSON.parse(raw) as { version?: unknown; lines?: unknown };
    if (d.version !== version || !Array.isArray(d.lines)) {
      sessionStorage.removeItem(key(id));
      return null;
    }
    return d.lines;
  } catch {
    return null;
  }
}

export function clearDraft(id: string): void {
  try {
    sessionStorage.removeItem(key(id));
  } catch {
    /* niets te doen */
  }
}
