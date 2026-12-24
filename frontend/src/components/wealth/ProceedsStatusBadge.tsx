import { Clock, CheckCircle2 } from 'lucide-react';
import type { MfRedemption } from '../../api/redemption';
import { isProceedsInProgress, pendingProceeds } from '../../api/redemption';
import { useMaskedText } from '../../hooks/useMasked';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);

/** Whether a redemption's payout is still on its way to the bank or has landed. */
export function ProceedsStatusBadge({ r }: { r: MfRedemption }) {
  const maskText = useMaskedText();
  if (isProceedsInProgress(r)) {
    return (
      <span className="pill-neutral !h-auto min-h-[1.375rem] py-0.5 whitespace-normal font-semibold" title="Units have left the fund; the payout has not reached your bank yet.">
        <Clock size={16} className="w-3.5 h-3.5 shrink-0" aria-hidden /> In progress, awaiting bank credit · est. {maskText(fmtINR(pendingProceeds(r)))}
      </span>
    );
  }
  return (
    <span className="pill-bull font-semibold">
      <CheckCircle2 size={16} className="w-3.5 h-3.5 shrink-0" aria-hidden /> Settled{r.settlementDate ? ` ${r.settlementDate}` : ''}
    </span>
  );
}
