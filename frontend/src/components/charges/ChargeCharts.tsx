import { memo } from 'react';
import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import type { Bucket, ChargeSummary } from '../../api/charges';
import { useMaskedText } from '../../hooks/useMasked';
import { CHART, tooltipStyle } from '../../theme/chartTheme';
import { formatINR } from '../../utils/currency';
import { Card, ChartFrame } from '../shared';
import { monthLabel, shortINR } from './chargeFormat';

const AXIS = { fontSize: 10, fill: CHART.text } as const;

interface HBarProps { data: Bucket[]; ariaLabel: string; maskText: (s: string) => string }

/** Horizontal bars suit labels as long as "Credit card annual fee"; GST is stacked so base and tax read separately. */
function HBar({ data, ariaLabel, maskText }: HBarProps) {
  const rows = data.slice(0, 8).map(b => ({ name: b.label, base: b.base, gst: b.gst }));
  return (
    <ChartFrame height={Math.max(180, rows.length * 34 + 40)} empty={rows.length === 0} ariaLabel={ariaLabel}>
      <ResponsiveContainer width="100%" height="100%">
        <BarChart data={rows} layout="vertical" margin={{ top: 4, right: 12, left: 0, bottom: 0 }}>
          <CartesianGrid strokeDasharray="3 3" stroke={CHART.grid} horizontal={false} />
          <XAxis type="number" tick={AXIS} tickLine={false} stroke={CHART.grid} tickFormatter={(v: number) => maskText(shortINR(v))} />
          <YAxis type="category" dataKey="name" width={118} tick={AXIS} tickLine={false} stroke={CHART.grid} />
          <Tooltip formatter={(v) => maskText(formatINR(Number(v ?? 0)))} contentStyle={tooltipStyle} labelStyle={{ color: CHART.muted }} itemStyle={{ color: CHART.ink }} />
          <Bar dataKey="base" name="Charge" stackId="a" fill={CHART.brand} />
          <Bar dataKey="gst" name="GST" stackId="a" fill={CHART.neutral} />
        </BarChart>
      </ResponsiveContainer>
    </ChartFrame>
  );
}

function ChargeChartsImpl({ summary }: { summary: ChargeSummary }) {
  const maskText = useMaskedText();
  const months = summary.byMonth.map(b => ({ name: monthLabel(b.key, b.label), base: b.base, gst: b.gst }));
  return (
    <div className="grid grid-cols-1 xl:grid-cols-2 gap-4">
      <Card title="By month" description={`Charges and GST in ${summary.year}`}>
        <ChartFrame height={240} empty={months.every(m => m.base + m.gst === 0)} ariaLabel={`Banking charges by month in ${summary.year}`}>
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={months} margin={{ top: 4, right: 8, left: 0, bottom: 0 }}>
              <CartesianGrid strokeDasharray="3 3" stroke={CHART.grid} vertical={false} />
              <XAxis dataKey="name" tick={AXIS} tickLine={false} stroke={CHART.grid} />
              <YAxis tick={AXIS} tickLine={false} stroke={CHART.grid} width={48} tickFormatter={(v: number) => maskText(shortINR(v))} />
              <Tooltip formatter={(v) => maskText(formatINR(Number(v ?? 0)))} contentStyle={tooltipStyle} labelStyle={{ color: CHART.muted }} itemStyle={{ color: CHART.ink }} />
              <Legend wrapperStyle={{ fontSize: 11 }} />
              <Bar dataKey="base" name="Charge" stackId="a" fill={CHART.brand} />
              <Bar dataKey="gst" name="GST" stackId="a" fill={CHART.neutral} radius={[3, 3, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        </ChartFrame>
      </Card>
      <Card title="By category" description="Where the money goes">
        <HBar data={summary.byCategory} maskText={maskText} ariaLabel="Banking charges by category" />
      </Card>
      <Card title="By bank" description="Total including GST, split into charge and GST">
        <HBar data={summary.byBank} maskText={maskText} ariaLabel="Banking charges by bank" />
      </Card>
      <Card title="By account or card" description="The same charges, per account">
        <HBar data={summary.byAccount} maskText={maskText} ariaLabel="Banking charges by account" />
      </Card>
    </div>
  );
}
export const ChargeCharts = memo(ChargeChartsImpl);
