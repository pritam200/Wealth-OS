import { FileSpreadsheet, FileText } from 'lucide-react';
import type { StatementSummary } from '../../api/statements';
import { Badge, TableScroll } from '../shared';
import { DuplicateIndicator, LockedHint, ProcessingBadge, ReconciliationBadge } from './StatementBadges';
import { fmtDate, fmtIST, fmtPeriod, maskLabel } from './statementFormat';

export interface StatementsTableProps {
  items: StatementSummary[];
  onOpen: (id: number) => void;
  /** Extra classes for the scroll container (e.g. `flex-1 min-h-0 !max-h-none` to fill a workspace). */
  className?: string;
}

export function StatementsTable({ items, onOpen, className }: StatementsTableProps) {
  return (
    <TableScroll className={className} {...(className ? { role: 'region', 'aria-label': 'Statements list', tabIndex: 0, 'data-scroll-region': true } : {})}>
      <table className="data-table" aria-label="Statements">
        <thead>
          <tr>
            <th>Statement</th>
            <th>Type</th>
            <th>Period</th>
            <th>Imported</th>
            <th>Status</th>
            <th>Reconciliation</th>
            <th className="text-right">Rows</th>
            <th>Duplicate</th>
          </tr>
        </thead>
        <tbody>
          {items.map(s => {
            const Icon = s.format === 'PDF' ? FileText : FileSpreadsheet;
            return (
              <tr
                key={s.id}
                className="cursor-pointer hover:bg-surface-hover/60"
                onClick={() => onOpen(s.id)}
              >
                <td className="max-w-[18rem]">
                  <button
                    type="button"
                    className="flex items-center gap-2 text-left min-w-0 max-w-full"
                    onClick={e => { e.stopPropagation(); onOpen(s.id); }}
                    aria-label={`Open ${s.originalFilename ?? `statement ${s.id}`}`}
                  >
                    <Icon size={16} className="text-gray-500 shrink-0" aria-hidden />
                    <span className="min-w-0">
                      <span className="block text-sm font-semibold text-ink truncate">
                        {s.institution ?? 'Unknown institution'} {s.accountMask && <span className="font-mono text-gray-500">{maskLabel(s.accountMask)}</span>}
                      </span>
                      <span className="block text-2xs text-gray-500 truncate">{s.originalFilename ?? `Statement #${s.id}`} · {s.format}</span>
                    </span>
                  </button>
                </td>
                <td><Badge>{s.typeLabel}</Badge></td>
                <td className="whitespace-nowrap text-xs">
                  {fmtPeriod(s.periodStart, s.periodEnd)}
                  {s.statementDate && <span className="block text-2xs text-gray-500">Statement {fmtDate(s.statementDate)}</span>}
                </td>
                <td className="whitespace-nowrap text-xs">{fmtIST(s.importedAt)}</td>
                <td>
                  <div className="flex flex-wrap gap-1">
                    <ProcessingBadge status={s.processingStatus} />
                    <LockedHint statement={s} />
                  </div>
                </td>
                <td><ReconciliationBadge state={s.reconciliationStatus} /></td>
                <td className="text-right font-mono text-xs whitespace-nowrap">
                  {s.extractedCount}
                  {s.failedCount > 0 && <span className="block text-bear">{s.failedCount} failed</span>}
                </td>
                <td><DuplicateIndicator statement={s} /></td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </TableScroll>
  );
}
