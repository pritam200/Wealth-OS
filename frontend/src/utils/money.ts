/**
 * Indian-rupee display formatters (the <Money> / <DeltaChip> components live in components/shared/Money.tsx)
 *
 * Purpose: one place that decides how a rupee figure LOOKS, so the hero, KPI cards, tables and drawers agree.
 * Additive: `formatINR`, `formatINRPrecise`, `formatINROrDash`, `formatINRCompact`, `formatPct` in
 * utils/currency.ts are untouched.
 *
 * Conventions (Indian market):
 *   - Digit grouping is lakh/crore (12,34,567) via Intl 'en-IN'.
 *   - Negative uses the true minus sign U+2212 (not a hyphen) and is NEVER shown in parentheses.
 *   - Up = green, down = red, always with an arrow glyph + explicit sign so colour is never the only cue.
 *   - Short form only at >= 1 lakh: ₹1.24 L, ₹4.5 Cr. Below that the full grouped figure (₹12,500) — Indians read "k" poorly.
 *   - The ₹ glyph is drawn smaller/quieter than the digits (.num-sym); paise (if shown) are quieter still (.num-dec).
 *   - Privacy: when masked, the real digits are NOT rendered at all (so devtools / copy / screen-readers can't leak them).
 */
const MINUS = '\u2212';
const GROUP = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 0 });
const GROUP_2 = new Intl.NumberFormat('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const trim = (n: number, d: number) => String(Number(n.toFixed(d)));   // 1.20 -> "1.2", 4.00 -> "4"

/** ₹1.24 L · ₹4.5 Cr · ₹12,500. Sign-aware. For tiles and hero sub-lines where the full figure will not fit. */
export function formatINRShort(n: number | null | undefined, opts: { sign?: boolean } = {}): string {
  const v = n ?? 0;
  const a = Math.abs(v);
  const sign = v < 0 ? MINUS : opts.sign && v > 0 ? '+' : '';
  if (a >= 1_00_00_000) return `${sign}₹${trim(a / 1_00_00_000, 2)} Cr`;
  if (a >= 1_00_000) return `${sign}₹${trim(a / 1_00_000, 2)} L`;
  return `${sign}₹${GROUP.format(Math.round(a))}`;
}

/** "12.5 lakh" / "1.2 crore" / "8 thousand" — the helper line under an amount input. Empty below ₹1,000. */
export function formatINRWords(n: number | null | undefined): string {
  const a = Math.abs(n ?? 0);
  if (a >= 1_00_00_000) return `${trim(a / 1_00_00_000, 2)} crore`;
  if (a >= 1_00_000) return `${trim(a / 1_00_000, 2)} lakh`;
  if (a >= 1_000) return `${trim(a / 1_000, 1)} thousand`;
  return '';
}

/** "+₹5,120" / "−₹12,400". */
export function formatINRSigned(n: number | null | undefined, decimals = 0): string {
  const v = n ?? 0;
  const body = (decimals ? GROUP_2 : GROUP).format(Math.abs(v));
  return `${v < 0 ? MINUS : v > 0 ? '+' : ''}₹${body}`;
}

/** "+12.40%" / "−4.64%" (true minus). Use with an arrow icon. */
export function formatPctSigned(n: number | null | undefined, decimals = 2): string {
  const v = n ?? 0;
  return `${v < 0 ? MINUS : v > 0 ? '+' : ''}${Math.abs(v).toFixed(decimals)}%`;
}

export interface MoneyParts { sign: '' | '+' | '\u2212'; whole: string; fraction: string }
/** Split into parts so <Money> can style ₹ / digits / paise separately. */
export function splitINR(n: number | null | undefined, decimals = 0, showPlus = false): MoneyParts {
  const v = n ?? 0;
  const s = (decimals ? GROUP_2 : GROUP).format(Math.abs(v));
  const [whole, fraction = ''] = s.split('.');
  return { sign: v < 0 ? MINUS : showPlus && v > 0 ? '+' : '', whole, fraction };
}
