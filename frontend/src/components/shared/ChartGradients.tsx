/**
 * Gradient <defs> for recharts. Render inside a chart, then reference by id:
 *
 *   <AreaChart …>
 *     <ChartGradients id="nw" color={CHART.sec} />
 *     <Area fill="url(#nw-area)" stroke={CHART.sec} … />
 *   </AreaChart>
 *
 * `-area` fades the colour to transparent top-to-bottom; `-bar` is a vertical gradient for bar fills. Strokes stay
 * solid: an objectBoundingBox gradient on a perfectly flat line has a zero-height box and would not paint. Colours may be CSS-variable based (`rgb(var(--sec))`), so they
 * are applied through `style`, which resolves custom properties (SVG presentation attributes do not everywhere).
 */
export function ChartGradients({ id, color, to, opacity = 0.32 }: { id: string; color: string; to?: string; opacity?: number }) {
  const end = to ?? color;
  return (
    <defs>
      <linearGradient id={`${id}-area`} x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" style={{ stopColor: color, stopOpacity: opacity }} />
        <stop offset="70%" style={{ stopColor: end, stopOpacity: opacity * 0.25 }} />
        <stop offset="100%" style={{ stopColor: end, stopOpacity: 0 }} />
      </linearGradient>
      <linearGradient id={`${id}-bar`} x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" style={{ stopColor: color, stopOpacity: 1 }} />
        <stop offset="100%" style={{ stopColor: end, stopOpacity: 0.7 }} />
      </linearGradient>
    </defs>
  );
}
