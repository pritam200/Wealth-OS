/**
 * Logo map for banks, card issuers, AMCs, brokers and merchants.
 *
 * A LOCAL "logo map" for banks, card issuers, AMCs, brokers and merchants. No external assets, no trademarks bundled:
 *   1. If /public/logos/<slug>.svg|png exists it is used (drop real logos in later, if licensed — nothing else changes).
 *   2. Otherwise a deterministic coloured MONOGRAM: initials on a tint of one of the 10 chart-series colours.
 *      The same name always yields the same colour (hash), and the tint is theme-aware (series vars flip in dark mode).
 * Consumed by <Avatar name=… kind=… /> (shared/Image.tsx) — same 36/40/48 sizes, same Img fallback path.
 */
import type { CSSProperties } from 'react';

export type InstitutionKind = 'bank' | 'card' | 'amc' | 'broker' | 'merchant' | 'stock' | 'person';

interface Entry { slug: string; label: string; initials?: string; series?: number; aliases?: string[] }

/** Curated entries: stable initials + colour for names users see every day. series = 1..10 (index into --series-N). */
const ENTRIES: Entry[] = [
  // banks / card issuers
  { slug: 'hdfc-bank', label: 'HDFC Bank', initials: 'HD', series: 5, aliases: ['hdfc'] },
  { slug: 'icici-bank', label: 'ICICI Bank', initials: 'IC', series: 3, aliases: ['icici'] },
  { slug: 'sbi', label: 'State Bank of India', initials: 'SB', series: 5, aliases: ['sbi', 'state bank', 'sbi card'] },
  { slug: 'axis-bank', label: 'Axis Bank', initials: 'AX', series: 4, aliases: ['axis'] },
  { slug: 'kotak', label: 'Kotak Mahindra Bank', initials: 'KO', series: 4, aliases: ['kotak'] },
  { slug: 'idfc-first', label: 'IDFC FIRST Bank', initials: 'ID', series: 1, aliases: ['idfc'] },
  { slug: 'yes-bank', label: 'YES Bank', initials: 'YE', series: 5 },
  { slug: 'indusind', label: 'IndusInd Bank', initials: 'IN', series: 6 },
  { slug: 'amex', label: 'American Express', initials: 'AE', series: 5, aliases: ['amex'] },
  { slug: 'federal', label: 'Federal Bank', initials: 'FE', series: 1 },
  { slug: 'rbl', label: 'RBL Bank', initials: 'RB', series: 4 },
  { slug: 'au-small-finance', label: 'AU Small Finance Bank', initials: 'AU', series: 6 },
  // brokers
  { slug: 'zerodha', label: 'Zerodha', initials: 'ZE', series: 5 },
  { slug: 'groww', label: 'Groww', initials: 'GR', series: 2 },
  { slug: 'upstox', label: 'Upstox', initials: 'UP', series: 7 },
  { slug: 'angel-one', label: 'Angel One', initials: 'AO', series: 3 },
  { slug: 'dhan', label: 'Dhan', initials: 'DH', series: 2 },
  { slug: 'indmoney', label: 'INDmoney', initials: 'IM', series: 7 },
  // AMCs
  { slug: 'ppfas', label: 'Parag Parikh', initials: 'PP', series: 2, aliases: ['parag parikh', 'ppfas'] },
  { slug: 'hdfc-mf', label: 'HDFC Mutual Fund', initials: 'HF', series: 5, aliases: ['hdfc mid', 'hdfc flexi', 'hdfc top'] },
  { slug: 'icici-pru', label: 'ICICI Prudential', initials: 'IP', series: 3, aliases: ['icici prudential'] },
  { slug: 'axis-mf', label: 'Axis Mutual Fund', initials: 'AM', series: 4, aliases: ['axis bluechip', 'axis midcap'] },
  { slug: 'sbi-mf', label: 'SBI Mutual Fund', initials: 'SM', series: 5 },
  { slug: 'mirae', label: 'Mirae Asset', initials: 'MA', series: 6 },
  { slug: 'nippon', label: 'Nippon India', initials: 'NI', series: 4 },
  { slug: 'uti', label: 'UTI', initials: 'UT', series: 5 },
  { slug: 'quant', label: 'Quant', initials: 'QU', series: 1 },
  { slug: 'kotak-mf', label: 'Kotak Mutual Fund', initials: 'KM', series: 4 },
  // merchants
  { slug: 'swiggy', label: 'Swiggy', initials: 'SW', series: 6 },
  { slug: 'zomato', label: 'Zomato', initials: 'ZO', series: 4 },
  { slug: 'amazon', label: 'Amazon', initials: 'AZ', series: 3 },
  { slug: 'flipkart', label: 'Flipkart', initials: 'FK', series: 5 },
  { slug: 'uber', label: 'Uber', initials: 'UB', series: 9 },
  { slug: 'bigbasket', label: 'BigBasket', initials: 'BB', series: 8 },
  { slug: 'netflix', label: 'Netflix', initials: 'NF', series: 4 },
  { slug: 'airtel', label: 'Airtel', initials: 'AT', series: 4 },
  { slug: 'jio', label: 'Jio', initials: 'JI', series: 5 },
];

/** Words that do not help identify an institution. */
const NOISE = /\b(ltd|limited|pvt|private|bank|of|india|mutual|fund|asset|management|amc|direct|plan|growth|the|co|corp)\b/g;
export const normalise = (s: string) => s.toLowerCase().replace(/[^a-z0-9 ]+/g, ' ').replace(/\s+/g, ' ').trim();
const stripped = (s: string) => normalise(s).replace(NOISE, ' ').replace(/\s+/g, ' ').trim();

const INDEX = new Map<string, Entry>();
for (const e of ENTRIES) for (const k of [e.label, e.slug.replace(/-/g, ' '), ...(e.aliases ?? [])]) {
  for (const key of [normalise(k), stripped(k)]) if (key && !INDEX.has(key)) INDEX.set(key, e);   // first entry wins (banks before AMCs)
}

/** FNV-1a — tiny, stable, no deps. */
export function hash(s: string): number {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 0x01000193); }
  return h >>> 0;
}

export function initialsOf(name: string): string {
  const words = name.replace(/[^\p{L}\p{N}\s&]/gu, ' ').trim().split(/\s+/).filter(Boolean);
  if (words.length === 0) return '?';
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}

export interface InstitutionVisual {
  slug: string;
  /** Optional real logo path under /public/logos (used only if the file exists — the Img fallback handles absence). */
  logoSrc: string;
  initials: string;
  /** 1..10 → CSS variable --series-N. */
  series: number;
}

/**
 * Slugs that have a real file in /public/logos. Avatar only requests a logo listed here, so the empty folder
 * costs no 404s; add a slug (e.g. 'hdfc-bank') when a licensed `<slug>.svg` is dropped in.
 */
export const AVAILABLE_LOGOS: ReadonlySet<string> = new Set<string>();

/** Resolve any display name ("HDFC Bank Ltd", "Parag Parikh Flexi Cap Fund - Direct", "RELIANCE") to a visual. */
export function institutionVisual(name: string, kind: InstitutionKind = 'merchant'): InstitutionVisual {
  const n = normalise(name), s = stripped(name);
  let hit = INDEX.get(n) ?? INDEX.get(s);
  if (!hit) {                                   // prefix / contains match on the longest alias
    let best = 0;
    for (const [k, e] of INDEX) if (k.length > best && k.length >= 4 && (n.startsWith(k) || n.includes(` ${k}`))) { hit = e; best = k.length; }
  }
  if (hit) return { slug: hit.slug, logoSrc: `/logos/${hit.slug}.svg`, initials: hit.initials ?? initialsOf(hit.label), series: hit.series ?? 1 + (hash(hit.slug) % 10) };
  const slug = n.replace(/ /g, '-') || 'unknown';
  // Stocks use the ticker (RELIANCE → RE) so the monogram matches what the user sees in the row.
  const initials = kind === 'stock' ? name.replace(/[^A-Za-z0-9]/g, '').slice(0, 2).toUpperCase() : initialsOf(name);
  return { slug, logoSrc: `/logos/${slug}.svg`, initials, series: 1 + (hash(n) % 10) };
}

/** Inline style for the tinted monogram: 14% series tint, text = series mixed 72% into ink (>= 4.5:1 on the tint). */
export const monogramStyle = (series: number): CSSProperties => ({
  background: `color-mix(in srgb, rgb(var(--series-${series})) 14%, transparent)`,
  color: `color-mix(in srgb, rgb(var(--series-${series})) 72%, rgb(var(--ink)))`,
});
