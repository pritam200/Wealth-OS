import { AlertTriangle, CalendarDays, CalendarRange, PiggyBank } from 'lucide-react';
import { StatGrid, StatTile } from '../shared';
import type { ChargeSummary } from '../../api/charges';
import { formatINR } from '../../utils/currency';

const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? '' : 's'}`;

export function ChargeKpis({ summary }: { summary: ChargeSummary }) {
  return (
    <StatGrid>
      <StatTile
        label="This month" Icon={CalendarDays} tone="brand"
        value={formatINR(summary.thisMonth.total)}
        sub={`${plural(summary.thisMonth.count, 'charge')} · GST ${formatINR(summary.thisMonth.gst)}`}
      />
      <StatTile
        label={`This year (${summary.year})`} Icon={CalendarRange} tone="accent"
        value={formatINR(summary.thisYear.total)}
        sub={`${plural(summary.thisYear.count, 'charge')} · GST ${formatINR(summary.thisYear.gst)}`}
      />
      <StatTile
        label="Needs a look" Icon={AlertTriangle} tone={summary.flaggedCount > 0 ? 'neutral' : 'muted'}
        value={formatINR(summary.flaggedAmount)}
        sub={`${plural(summary.flaggedCount, 'flagged charge')}`}
      />
      <StatTile
        label="Avoidable" Icon={PiggyBank} tone={summary.avoidableCount > 0 ? 'gold' : 'muted'}
        value={formatINR(summary.avoidableAmount)}
        sub={`${plural(summary.avoidableCount, 'charge')} you could avoid`}
      />
    </StatGrid>
  );
}
