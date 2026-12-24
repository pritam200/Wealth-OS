import { BellRing, FileText } from 'lucide-react';
import type { ChargeAlert } from '../../api/charges';
import { formatINRPrecise } from '../../utils/currency';
import { Amount } from '../shared/Amount';
import { Badge, Button, Card, EmptyState } from '../shared';
import { FLAG_META, fmtDate } from './chargeFormat';

export interface ChargeAlertsProps {
  alerts: ChargeAlert[];
  onOpenStatement: (id: number) => void;
}

/** Each alert carries the reason it was raised — a charge is never flagged without one. */
export function ChargeAlerts({ alerts, onOpenStatement }: ChargeAlertsProps) {
  return (
    <Card title="Alerts" description="New, increased or possibly wrong charges" Icon={BellRing} iconTone="neutral">
      {alerts.length === 0 ? (
        <EmptyState illustration="inbox" title="Nothing needs attention" description="No new or increased charges, and nothing that looks wrong, in this period." />
      ) : (
        <ul className="space-y-2" aria-label="Charge alerts">
          {alerts.map(a => {
            const meta = FLAG_META[a.flag];
            return (
              <li key={`${a.chargeId}-${a.flag}`} className="rounded-xl border border-surface-border bg-surface-hover/40 p-3">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <Badge tone={meta.tone}>{meta.label}</Badge>
                      <span className="text-sm font-semibold text-ink">{a.categoryLabel}</span>
                      <span className="text-xs text-gray-500">{a.institution ?? ''} {a.accountLabel} · {fmtDate(a.date)}</span>
                    </div>
                    <p className="text-xs text-gray-400 leading-relaxed">{a.message}</p>
                  </div>
                  <div className="text-right shrink-0 space-y-1">
                    <div className="text-sm font-mono font-bold text-ink"><Amount value={formatINRPrecise(a.amount)} /></div>
                    {a.statementId != null && (
                      <Button size="sm" Icon={FileText} onClick={() => onOpenStatement(a.statementId as number)} aria-label={`View statement for ${a.categoryLabel}`}>
                        Statement
                      </Button>
                    )}
                  </div>
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </Card>
  );
}
