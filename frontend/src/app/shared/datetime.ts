// implements: [T23] — datum en tijd in Europe/Amsterdam (praktijk-tijdzone), d-M-yyyy uu:mm
const fmt = new Intl.DateTimeFormat('nl-NL', { timeZone: 'Europe/Amsterdam', day: 'numeric', month: 'numeric', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false });

export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  const p = Object.fromEntries(fmt.formatToParts(d).map((x) => [x.type, x.value]));
  return `${p['day']}-${p['month']}-${p['year']} ${p['hour']}:${p['minute']}`;
}

export function formatDateOnly(iso: string | null | undefined): string {
  return formatDateTime(iso).split(' ')[0] ?? '—';
}
