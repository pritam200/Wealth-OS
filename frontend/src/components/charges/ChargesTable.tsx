import { Check, FileText, X } from 'lucide-react';
import type { Charge } from '../../api/charges';
import { formatINRPrecise } from '../../utils/currency';
import { Amount } from '../shared/Amount';
import { Badge, Button, TableScroll } from '../shared';
import { FlagBadge, StatusBadge } from './ChargeBadges';
import { fmtDate } from './chargeFormat';
import { useIsPhone } from '../../hooks/useIsPhone';

export interface ChargesTableProps {
  items: Charge[];
  busyId: number | null;
  onOpenStatement: (id: number) => void;
  onDecide: (charge: Charge, confirmed: boolean) => void;
}

function ChargeActions({ c, busyId, onDecide }: { c: Charge; busyId: number | null; onDecide: ChargesTableProps['onDecide'] }) {
  return (
    <>
      {c.possible ? (
        <div className="flex gap-1">
          <Button size="sm" variant="primary" Icon={Check} loading={busyId === c.id} onClick={() => onDecide(c, true)} aria-label={`Confirm ${c.description} is a charge`}>Confirm</Button>
          <Button size="sm" Icon={X} disabled={busyId === c.id} onClick={() => onDecide(c, false)} aria-label={`Reject ${c.description}, not a charge`}>Reject</Button>
        </div>
      ) : c.status === 'REJECTED' ? (
        <Button size="sm" disabled={busyId === c.id} onClick={() => onDecide(c, true)} aria-label={`Count ${c.description} as a charge after all`}>Count it</Button>
      ) : (
        <Button size="sm" variant="ghost" disabled={busyId === c.id} onClick={() => onDecide(c, false)} aria-label={`${c.description} is not a charge`}>Not a charge</Button>
      )}
    </>
  );
}

export function ChargesTable({ items, busyId, onOpenStatement, onDecide }: ChargesTableProps) {
  const phone = useIsPhone();
  if (phone) return (
    <ul className="space-y-2" aria-label="Banking charges">
      {items.map(c => (
        <li key={c.id} className={`card !p-3 space-y-2 ${c.counted ? '' : 'opacity-80'}`}>
          <div className="flex items-start justify-between gap-3">
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-1.5">
                <span className="text-sm font-semibold text-ink">{c.categoryLabel}</span>
                <StatusBadge charge={c} />
              </div>
              <p className="text-xs text-gray-500 truncate">{fmtDate(c.date)} · {c.institution ?? '—'} {c.accountLabel ?? c.accountMask ?? ''}</p>
            </div>
            <span className="font-mono font-semibold text-ink shrink-0"><Amount value={formatINRPrecise(c.totalAmount)} /></span>
          </div>
          {c.flags.map(f => (
            <div key={f.flag}><FlagBadge flag={f} /><p className="text-2xs text-gray-500 mt-0.5">{f.reason}</p></div>
          ))}
          <div className="flex flex-wrap items-center gap-2">
            {c.statementId != null && (
              <Button size="sm" Icon={FileText} onClick={() => onOpenStatement(c.statementId as number)} aria-label={`Open source statement of ${c.categoryLabel} on ${fmtDate(c.date)}`}>Statement</Button>
            )}
            <ChargeActions c={c} busyId={busyId} onDecide={onDecide} />
          </div>
        </li>
      ))}
    </ul>
  );
  return (
    <TableScroll>
      <table className="data-table" aria-label="Banking charges">
        <thead>
          <tr>
            <th>Date</th>
            <th>Account</th>
            <th>Charge</th>
            <th className="text-right">Amount</th>
            <th className="text-right">GST</th>
            <th className="text-right">Total</th>
            <th>Flags</th>
            <th>Source</th>
            <th><span className="sr-only">Actions</span></th>
          </tr>
        </thead>
        <tbody>
          {items.map(c => (
            <tr key={c.id} className={c.counted ? undefined : 'opacity-80'}>
              <td className="whitespace-nowrap text-xs">{fmtDate(c.date)}</td>
              <td className="text-xs">
                <span className="block text-ink">{c.institution ?? '—'}</span>
                <span className="block text-gray-500 font-mono">{c.accountLabel ?? c.accountMask ?? ''}</span>
              </td>
              <td className="max-w-[22rem]">
                <div className="flex flex-wrap items-center gap-1.5">
                  <span className="text-sm font-semibold text-ink">{c.categoryLabel}</span>
                  <StatusBadge charge={c} />
                  {c.recurring && <Badge tone="muted">Recurring</Badge>}
                  {c.expected && c.flags.length === 0 && <Badge tone="muted">Expected</Badge>}
                </div>
                <p className="text-2xs text-gray-500 truncate" title={c.description}>{c.description}</p>
                {c.evidence && <p className="text-2xs text-gray-600 truncate" title={c.evidence}>Why: {c.evidence}</p>}
              </td>
              <td className="text-right font-mono"><Amount value={formatINRPrecise(c.baseAmount)} /></td>
              <td className="text-right font-mono text-gray-400"><Amount value={c.gstAmount ? formatINRPrecise(c.gstAmount) : '—'} /></td>
              <td className="text-right font-mono font-semibold"><Amount value={formatINRPrecise(c.totalAmount)} /></td>
              <td className="max-w-[18rem]">
                {c.flags.length === 0 ? <span className="text-xs text-gray-600">—</span> : (
                  <div className="space-y-1">
                    {c.flags.map(f => (
                      <div key={f.flag}>
                        <FlagBadge flag={f} />
                        <p className="text-2xs text-gray-500 leading-snug mt-0.5">{f.reason}</p>
                      </div>
                    ))}
                  </div>
                )}
              </td>
              <td>
                {c.statementId != null ? (
                  <Button size="sm" Icon={FileText} onClick={() => onOpenStatement(c.statementId as number)} aria-label={`Open source statement of ${c.categoryLabel} on ${fmtDate(c.date)}`}>
                    Statement
                  </Button>
                ) : <span className="text-2xs text-gray-600" title="No statement is linked to this record">No file</span>}
              </td>
              <td className="whitespace-nowrap"><ChargeActions c={c} busyId={busyId} onDecide={onDecide} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </TableScroll>
  );
}
