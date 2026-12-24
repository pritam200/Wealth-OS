import type { HoldingDto } from '../../types';

const PILL = 'inline-flex items-center mt-0.5 px-1.5 py-px rounded text-2xs font-medium';

/** Whether an institution has confirmed this position (from the canonical ledger). Renders nothing when the ledger has no view. */
export function VerificationBadge({ h }: { h: HoldingDto }) {
  if (!h.verificationState) return null;
  const when = h.lastVerifiedAt ? new Date(h.lastVerifiedAt).toLocaleDateString('en-IN') : null;
  if (h.verificationState === 'VERIFIED')
    return <div className={`${PILL} bg-bull/[0.1] text-bull`} title={`Confirmed by ${h.verificationSource ?? 'an institution'}${when ? ` on ${when}` : ''}`}>verified{when ? ` · ${when}` : ''}</div>;
  if (h.verificationState === 'NEEDS_RECONCILIATION')
    return <div className={`${PILL} bg-bear/[0.1] text-bear`} title="The institution reports a different quantity — see Needs Review → Data Platform → Reconciliation">
      institution shows {h.institutionQuantity ?? '?'} units — review
    </div>;
  return <div className={`${PILL} bg-surface-hover text-gray-500`} title="Built from emails and manual entries; no institution has confirmed it">unverified</div>;
}
