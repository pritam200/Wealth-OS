export const fracPct = (f: number | null | undefined, dp = 1) => (f == null ? '—' : `${(f * 100).toFixed(dp)}%`);
export const numPct = (n: number | null | undefined, dp = 1) => (n == null ? '—' : `${n.toFixed(dp)}%`);
export const num = (n: number | null | undefined, dp = 1) => (n == null ? '—' : n.toFixed(dp));
/** Percentile here = share of peers that did better (0 = best), so "top X%". */
export const topPct = (p: number | null | undefined) => (p == null ? '—' : `top ${Math.max(1, p)}%`);
