// implements: [ux.a11y] — Tab en Shift+Tab blijven binnen een modale dialoog (WCAG 2.4.3)
const FOCUSABLE = 'button, input, a[href], select, textarea';

export function trapFocus(e: KeyboardEvent, dialog: HTMLElement | null | undefined): void {
  if (e.key !== 'Tab' || !dialog) return;
  const nodes = [...dialog.querySelectorAll<HTMLElement>(FOCUSABLE)];
  if (nodes.length === 0) return;
  const first = nodes[0]!;
  const last = nodes[nodes.length - 1]!;
  const active = document.activeElement as HTMLElement | null;
  const outside = !active || !nodes.includes(active);
  if (e.shiftKey && (active === first || outside)) { e.preventDefault(); last.focus(); }
  else if (!e.shiftKey && (active === last || outside)) { e.preventDefault(); first.focus(); }
}
