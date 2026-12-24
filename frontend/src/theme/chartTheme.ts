/**
 * Single source of truth for chart colours and recharts defaults.
 * Recharts styles axes, grids, tooltips and legends through inline props rather than CSS, so these values
 * come from the CSS variables in index.css (they flip with the theme).
 * Features: finer axis/grid/tooltip, gradient helper, 10 colour-blind-checked series, patterns, sparkline defaults,
 * reduced-motion aware animation, a11y summary helper. Series values come from --series-N (tokens.css).
 */
import type { CSSProperties } from 'react';
import type { LucideIcon } from 'lucide-react';
import {
  Banknote, Laptop, Coins, Percent, Home, Briefcase, Tag, Utensils, Plane, Zap,
  Clapperboard, HeartPulse, ShoppingBag, CreditCard, TrendingUp, Bike, ShoppingCart,
  UtensilsCrossed, ArrowLeftRight, Fuel, ShieldCheck, Smartphone, Repeat,
} from 'lucide-react';

/* ── Semantic (unchanged names; values now follow the Ink & Indigo tokens) ── */
export const CHART = {
  bull: 'rgb(var(--bull-fill))',     // FILL tone: vivid green for lines/bars (the text tone --bull is darker on light)
  bear: 'rgb(var(--bear-fill))',
  neutral: 'rgb(var(--warn-fill))',
  brand: 'rgb(var(--brand))',
  ai: 'rgb(var(--ai-fill))',
  info: 'rgb(var(--info-fill))',
  ink: 'rgb(var(--ink))',
  text: 'rgb(var(--gray-500))',
  muted: 'rgb(var(--gray-600))',
  grid: 'rgb(var(--surface-border))',
  surface: 'rgb(var(--surface-panel))',
  border: 'rgb(var(--surface-border))',
  card: 'rgb(var(--surface-card))',
  /** The page's section hue (violet on funds, blue on stocks…) and its gradient partner. */
  sec: 'rgb(var(--sec))',
  secTo: 'rgb(var(--sec-to))',
  teal: 'rgb(var(--teal))',
  violet: 'rgb(var(--violet))',
  amber: 'rgb(var(--amber))',
  rose: 'rgb(var(--rose))',
  blue: 'rgb(var(--blue))',
} as const;

/** 12 series: 1–6 are six distinct hue families (indigo, emerald, amber, rose, sky, orange); 7–12 need a label or marker. */
export const CHART_SERIES = Array.from({ length: 12 }, (_, i) => `rgb(var(--series-${i + 1}))`) as readonly string[];
export const seriesColor = (i: number) => CHART_SERIES[i % CHART_SERIES.length];

/** Dash patterns for the same series (use on lines when > 4 series are shown, or in print / high-contrast). */
export const SERIES_DASH = [undefined, '6 4', '2 3', '10 4 2 4', undefined, '6 4', '2 3', '10 4 2 4'] as const;
/** Marker shapes for scatter / line end-points. */
export const SERIES_MARKER = ['circle', 'square', 'diamond', 'triangle', 'circle', 'square', 'diamond', 'triangle'] as const;

/* ── Recharts props ── */
export const tooltipStyle: CSSProperties = {
  background: 'rgb(var(--surface-panel) / 0.92)',
  backdropFilter: 'blur(10px) saturate(1.4)',
  WebkitBackdropFilter: 'blur(10px) saturate(1.4)',
  border: '1px solid rgb(var(--sec) / 0.25)',
  borderRadius: 12,
  fontSize: 12,
  padding: '8px 12px',
  boxShadow: 'var(--shadow-lg)',
  color: CHART.ink,
};
export const tooltipItemStyle: CSSProperties = { color: CHART.ink, padding: 0 };
export const tooltipLabelStyle: CSSProperties = { color: CHART.muted, fontSize: 12, marginBottom: 4 };
export const tooltipCursor = { stroke: 'rgb(var(--gray-700))', strokeDasharray: '3 3', strokeWidth: 1 };
export const barCursor = { fill: 'rgb(var(--sec) / 0.08)' };

export const axisProps = {
  stroke: 'transparent',            // no axis line: the grid carries the structure
  tick: { fill: CHART.text, fontSize: 12 },
  tickLine: false,
  axisLine: false,
  tickMargin: 8,
} as const;

export const gridProps = {
  stroke: CHART.grid,
  strokeDasharray: '3 4',
  strokeOpacity: 0.9,
  vertical: false,
} as const;

export const legendStyle: CSSProperties = { fontSize: 12, color: CHART.text };

/** Line / area defaults. */
export const lineProps = { strokeWidth: 2.25, dot: false, activeDot: { r: 4, strokeWidth: 2, stroke: CHART.card }, strokeLinecap: 'round' } as const;
export const barProps = { radius: [6, 6, 0, 0] as [number, number, number, number], maxBarSize: 28 };
export const pieProps = { innerRadius: '62%', outerRadius: '92%', paddingAngle: 2, stroke: CHART.card, strokeWidth: 2 } as const;

/** Sparkline (KPI cards): 56×28, no axes, 1.5px, last-point dot, colour from the trend sign. */
export const SPARK = { width: 56, height: 28, strokeWidth: 1.5 } as const;
export const trendColor = (delta: number | null) => (delta == null || delta === 0 ? CHART.text : delta > 0 ? CHART.bull : CHART.bear);

/**
 * Gradient for <Area>: <defs>{areaGradient('nw', CHART.brand)}</defs> … <Area fill="url(#nw)" />
 * (returns the props for a <linearGradient>'s stops; render in JSX.)
 */
export const areaGradientStops = (color: string, from = 0.26, to = 0) => [
  { offset: '0%', color, opacity: from }, { offset: '100%', color, opacity: to },
] as const;

/** Animate unless the user asked for reduced motion. Use as <Line isAnimationActive={chartAnimates()} animationDuration={600} />. */
export const chartAnimates = () => typeof window === 'undefined' || !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
export const CHART_ANIM = { animationDuration: 600, animationEasing: 'ease-out' } as const;

/** One-sentence text alternative for ChartFrame's role="img": "Net worth rose from ₹16 L (Jan) to ₹20.1 L (Dec), +26%". */
export function chartSummary(label: string, first: { x: string; v: string }, last: { x: string; v: string }, pct?: string) {
  return `${label}: ${first.v} (${first.x}) to ${last.v} (${last.x})${pct ? `, ${pct}` : ''}`;
}

/* ── Category colours + icons: unchanged API ── */
export const CATEGORY_COLORS: Record<string, string> = {
  Salary: seriesColor(1), Freelance: seriesColor(0), Dividend: seriesColor(2),
  Interest: seriesColor(5), Rental: seriesColor(3), Business: seriesColor(7), Other: seriesColor(8),
  Food: seriesColor(2), Travel: seriesColor(0), Utilities: seriesColor(3),
  Entertainment: seriesColor(6), Health: seriesColor(9), Shopping: seriesColor(4),
  EMI: seriesColor(10), Investment: seriesColor(5),
  'Food Delivery': seriesColor(10), Groceries: seriesColor(7), 'Restaurant / Outing': seriesColor(11),
  'Bank Charges': seriesColor(4), Bills: seriesColor(8), Fuel: seriesColor(2), Medical: seriesColor(9),
  'Account Transfer': 'rgb(var(--gray-600))',
  'Online Shopping': seriesColor(4), Dining: seriesColor(11), Insurance: seriesColor(9), UPI: seriesColor(1),
  Subscriptions: seriesColor(6), Rent: seriesColor(3),
};
export const categoryColor = (key: string) => CATEGORY_COLORS[key] ?? 'rgb(var(--gray-500))';

export const CATEGORY_ICONS: Record<string, LucideIcon> = {
  Salary: Banknote, Freelance: Laptop, Dividend: Coins, Interest: Percent,
  Rental: Home, Business: Briefcase, Other: Tag,
  Food: Utensils, Travel: Plane, Utilities: Zap, Entertainment: Clapperboard,
  Health: HeartPulse, Shopping: ShoppingBag, EMI: CreditCard, Investment: TrendingUp,
  'Food Delivery': Bike, Groceries: ShoppingCart, 'Restaurant / Outing': UtensilsCrossed,
  'Account Transfer': ArrowLeftRight,
  'Online Shopping': ShoppingBag, Dining: UtensilsCrossed, Fuel, Insurance: ShieldCheck, UPI: Smartphone,
  Subscriptions: Repeat, Rent: Home,
};
export const categoryIcon = (key: string): LucideIcon => CATEGORY_ICONS[key] ?? Tag;
