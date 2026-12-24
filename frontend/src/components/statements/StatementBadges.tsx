import { Copy, Lock } from 'lucide-react';
import { Badge } from '../shared';
import type { StatementSummary } from '../../api/statements';
import { PROCESSING, RECONCILIATION } from './statementFormat';

export function ProcessingBadge({ status }: { status: StatementSummary['processingStatus'] }) {
  const s = PROCESSING[status] ?? PROCESSING.RECEIVED;
  return <Badge tone={s.tone} dot>{s.label}</Badge>;
}

export function ReconciliationBadge({ state }: { state: StatementSummary['reconciliationStatus'] }) {
  const s = RECONCILIATION[state] ?? RECONCILIATION.NOT_RECONCILED;
  return <Badge tone={s.tone}>{s.label}</Badge>;
}

/** Duplicates are always shown, never hidden: exact = same bytes, probable = same account and overlapping period. */
export function DuplicateIndicator({ statement }: { statement: StatementSummary }) {
  if (statement.exactDuplicate) {
    return (
      <Badge tone="neutral" Icon={Copy}>
        <span title="This exact file arrived more than once. One copy is stored; every arrival is kept.">
          Exact duplicate{statement.arrivalCount > 1 ? ` ×${statement.arrivalCount}` : ''}
        </span>
      </Badge>
    );
  }
  if (statement.probableDuplicate) {
    return (
      <Badge tone="gold" Icon={Copy}>
        <span title="Same institution and account with an overlapping period — a different file, so it was kept.">
          Probable duplicate{statement.probableDuplicateOfId ? ` of #${statement.probableDuplicateOfId}` : ''}
        </span>
      </Badge>
    );
  }
  return null;
}

export function LockedHint({ statement }: { statement: StatementSummary }) {
  if (statement.processingStatus !== 'LOCKED' && !(statement.passwordProtected && statement.processingStatus === 'FAILED')) return null;
  return <Badge tone="gold" Icon={Lock}>Password needed</Badge>;
}
