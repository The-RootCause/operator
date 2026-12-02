/**
 * Runtime access to the theme's CSS variables. Defines NO values — every value lives in
 * `src/styles/theme.css` (the single source of truth). Code that needs concrete values instead of
 * `var(--x)` (antd's theme algorithm does color math on seed tokens) reads them from the computed
 * style of <html>, after mount, and re-reads when the `.dark` class toggles.
 */

/** Read one CSS custom property from <html> (trimmed); '' on the server or if unset. */
export function readCssVar(name: string): string {
  if (typeof document === 'undefined') return '';
  return getComputedStyle(document.documentElement).getPropertyValue(name).trim();
}

/** Read a px-valued custom property as a number (e.g. `--radius` → 12). */
export function readCssPx(name: string): number | undefined {
  const raw = readCssVar(name);
  if (!raw) return undefined;
  // Resolve calc()/var() chains by letting the browser compute a real length.
  if (!/^-?[\d.]+px$/.test(raw)) {
    const probe = document.createElement('div');
    probe.style.position = 'absolute';
    probe.style.visibility = 'hidden';
    probe.style.width = raw;
    document.body.appendChild(probe);
    const px = probe.getBoundingClientRect().width;
    probe.remove();
    return Number.isFinite(px) ? px : undefined;
  }
  return parseFloat(raw);
}

/** Read a unitless numeric custom property (e.g. `--font-weight-semibold` → 600). */
export function readCssNumber(name: string): number | undefined {
  const raw = readCssVar(name);
  const n = parseFloat(raw);
  return Number.isFinite(n) ? n : undefined;
}
