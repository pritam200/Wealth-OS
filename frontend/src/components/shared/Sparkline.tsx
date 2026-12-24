import { SPARK, trendColor } from '../../theme/chartTheme';

export interface SparklineProps {
  values: readonly number[];
  /** Sign of the change; drives the colour (green up, red down, neutral otherwise). */
  trend?: number | null;
  className?: string;
}

/** 56x28 trend line for KPI tiles: no axes, 1.5px stroke, last-point dot. Decorative (`aria-hidden`): the delta text carries the meaning. */
export function Sparkline({ values, trend, className }: SparklineProps) {
  const pts = values.filter(Number.isFinite);
  if (pts.length < 2) return null;
  const { width: w, height: h, strokeWidth } = SPARK;
  const pad = 3;
  const lo = Math.min(...pts), hi = Math.max(...pts);
  const span = hi - lo || 1;
  const xy = pts.map((v, i): [number, number] => [
    pad + (i * (w - pad * 2)) / (pts.length - 1),
    h - pad - ((v - lo) / span) * (h - pad * 2),
  ]);
  const d = xy.map(([x, y], i) => `${i ? 'L' : 'M'}${x.toFixed(1)},${y.toFixed(1)}`).join(' ');
  const [lx, ly] = xy[xy.length - 1];
  const color = trendColor(trend ?? pts[pts.length - 1] - pts[0]);
  return (
    <svg viewBox={`0 0 ${w} ${h}`} width={w} height={h} fill="none" aria-hidden className={className}>
      <path d={d} stroke={color} strokeWidth={strokeWidth} strokeLinecap="round" strokeLinejoin="round" />
      <circle cx={lx} cy={ly} r={2.5} fill={color} />
    </svg>
  );
}
