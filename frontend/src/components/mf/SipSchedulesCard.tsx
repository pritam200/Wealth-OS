import { useCallback, useEffect, useState } from 'react';
import { Repeat } from 'lucide-react';
import { recurringInvestmentApi } from '../../api/recurringInvestment';
import type { InstallmentStatus, RecurringInvestmentResponse } from '../../api/recurringInvestment';
import { Amount } from '../shared/Amount';
import { Badge } from '../shared/Badge';
import { EmptyState } from '../shared/EmptyState';
import { LoadFailure } from '../shared/LoadFailure';
import { SkeletonText } from '../shared/Skeleton';
import { Tooltip } from '../shared/Tooltip';
import type { Tone } from '../shared/cx';
import { formatINR } from '../../utils/currency';
import { daysUntil, relativeDay } from '../../pages/dashboard/dashboardData';

const STATUS: Record<InstallmentStatus['status'], { label: string; tone: Tone; dot: string }> = {
  COMPLETED: { label: 'Completed', tone: 'bull', dot: 'bg-bull' },
  PARTIAL:   { label: 'Partly invested', tone: 'neutral', dot: 'bg-neutral' },
  FAILED:    { label: 'Failed', tone: 'bear', dot: 'bg-bear' },
  MISSED:    { label: 'Missed', tone: 'bear', dot: 'bg-bear' },
  PAUSED:    { label: 'Paused', tone: 'muted', dot: 'bg-gray-600' },
  UPCOMING:  { label: 'Upcoming', tone: 'accent', dot: 'bg-accent' },
};

/** Last installments as a dot strip: the colour carries the state and the tooltip spells it out. */
function InstallmentStrip({ installments }: { installments: readonly InstallmentStatus[] }) {
  const recent = [...installments].sort((a, b) => a.dueDate.localeCompare(b.dueDate)).slice(-12);
  if (recent.length === 0) return <p className="text-xs text-gray-500">No installments recorded yet.</p>;
  return (
    <ul className="flex flex-wrap items-center gap-1.5" aria-label="Recent installments">
      {recent.map(i => {
        const st = STATUS[i.status];
        const detail = `${i.dueDate} · ${st.label}${i.actualAmount != null ? ` · ${formatINR(i.actualAmount)}` : ''}${i.note ? ` · ${i.note}` : ''}`;
        return (
          <li key={i.dueDate}>
            <Tooltip content={detail}>
              <button type="button" aria-label={detail} className={`w-3.5 h-3.5 rounded-full ${st.dot} ${i.status === 'UPCOMING' ? 'opacity-40' : ''} focus-visible:outline-offset-2`} />
            </Tooltip>
          </li>
        );
      })}
    </ul>
  );
}

function ScheduleRow({ s }: { s: RecurringInvestmentResponse }) {
  const days = daysUntil(s.nextInstallmentDate);
  const issues = (s.missedCount ?? 0) + (s.failedCount ?? 0) + (s.partialCount ?? 0);
  return (
    <li className="py-3 first:pt-0 last:pb-0 space-y-2 min-w-0">
      <div className="flex items-start gap-3 min-w-0">
        <span className="icon-badge-accent icon-badge-sm shrink-0"><Repeat size={16} aria-hidden /></span>
        <div className="min-w-0 flex-1">
          <p className="text-sm font-semibold text-ink truncate">{s.label}</p>
          <p className="text-xs text-gray-500 truncate">
            <Amount value={formatINR(s.amount)} />{s.frequency ? ` ${s.frequency.toLowerCase()}` : ''}
            {s.nextInstallmentDate && s.status === 'ACTIVE' && <> · next {s.nextInstallmentDate}{days !== null && ` (${relativeDay(days).toLowerCase()})`}</>}
          </p>
        </div>
        <Badge tone={s.status === 'ACTIVE' ? 'bull' : 'muted'} dot>{s.status === 'ACTIVE' ? 'Active' : s.status.charAt(0) + s.status.slice(1).toLowerCase()}</Badge>
      </div>
      <InstallmentStrip installments={s.installments ?? []} />
      <p className="text-2xs text-gray-500">
        {s.completedCount} completed
        {issues > 0 && <span className="text-neutral font-semibold"> · {issues} need attention</span>}
      </p>
    </li>
  );
}

/** SIP schedules with their installment history, from the existing recurring-investments API. */
export function SipSchedulesCard() {
  const [items, setItems] = useState<RecurringInvestmentResponse[] | null>(null);
  const [failed, setFailed] = useState(false);

  const load = useCallback(() => {
    setFailed(false);
    recurringInvestmentApi.list().then(r => setItems(r.data)).catch(() => { setItems(null); setFailed(true); });
  }, []);
  useEffect(() => { load(); }, [load]);

  if (failed) return <LoadFailure what="your SIP schedules" onRetry={load} />;
  if (!items) return <SkeletonText lines={4} />;
  const sips = items.filter(i => i.type === 'SIP' || i.type === 'ETF_SIP' || i.type === 'STOCK_SIP');
  if (sips.length === 0) {
    return <EmptyState illustration="growth" title="No SIP schedules yet" description="SIPs detected from your statements and emails, or added in Financial Planning, are tracked here with every installment." />;
  }
  return <ul className="divide-y divide-surface-border">{sips.map(s => <ScheduleRow key={s.id} s={s} />)}</ul>;
}
