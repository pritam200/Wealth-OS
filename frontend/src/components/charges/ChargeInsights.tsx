import { CalendarClock, GitCompare } from 'lucide-react';
import type { AnnualFee, Comparison } from '../../api/charges';
import { formatINRPrecise } from '../../utils/currency';
import { Amount } from '../shared/Amount';
import { Badge, Card, EmptyState } from '../shared';
import { fmtDate } from './chargeFormat';

export function AnnualFeesCard({ fees }: { fees: AnnualFee[] }) {
  return (
    <Card title="Annual fees and renewals" description="When the next one is likely due" Icon={CalendarClock} iconTone="accent">
      {fees.length === 0 ? (
        <EmptyState illustration="ledger" illustrationSize="sm" title="No annual fees found" description="A card or demat annual fee shows up here once one has been charged." />
      ) : (
        <ul className="space-y-2" aria-label="Annual fees">
          {fees.map(f => (
            <li key={`${f.accountLabel}-${f.category}`} className="flex items-start justify-between gap-3 rounded-xl border border-surface-border bg-surface-hover/40 p-3">
              <div className="min-w-0">
                <p className="text-sm font-semibold text-ink truncate">{f.institution ? `${f.institution} · ` : ''}{f.accountLabel}</p>
                <p className="text-xs text-gray-500">{f.categoryLabel} · last charged {fmtDate(f.lastChargeDate)}</p>
                <p className="text-xs text-gray-400 mt-1">{f.renewalNote}</p>
              </div>
              <div className="text-right shrink-0">
                <div className="text-sm font-mono font-bold text-ink"><Amount value={formatINRPrecise(f.lastAmount)} /></div>
                <div className="text-xs text-gray-400 mt-0.5">
                  Next {fmtDate(f.nextRenewal)}
                </div>
                {f.estimated && <Badge tone="muted">Estimated</Badge>}
              </div>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}

export function ComparisonCard({ items }: { items: Comparison[] }) {
  return (
    <Card title="Compare across accounts" description="The same kind of charge on different accounts" Icon={GitCompare} iconTone="violet">
      {items.length === 0 ? (
        <EmptyState illustration="search" illustrationSize="sm" title="Nothing to compare yet" description="A comparison appears when two or more accounts were charged for the same thing." />
      ) : (
        <ul className="space-y-3" aria-label="Account comparison">
          {items.map(c => (
            <li key={c.category}>
              <p className="text-sm font-semibold text-ink">{c.categoryLabel}</p>
              <p className="text-xs text-gray-500 mb-1.5">{c.note}</p>
              <div className="space-y-1">
                {c.accounts.map(a => (
                  <div key={a.key} className="flex items-center justify-between text-xs rounded-lg bg-surface-hover/50 px-3 py-1.5">
                    <span className="text-gray-400 truncate">{a.label}</span>
                    <span className="font-mono text-ink"><Amount value={formatINRPrecise(a.total)} /> <span className="text-gray-500">· {a.count}×</span></span>
                  </div>
                ))}
              </div>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}
