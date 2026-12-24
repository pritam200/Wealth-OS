import { Badge } from '../shared';
import type { Charge, ChargeFlag } from '../../api/charges';
import { FLAG_META, STATUS_META } from './chargeFormat';

/** A flag is never shown without the reason it was raised — hover shows it, and the table prints it underneath. */
export function FlagBadge({ flag }: { flag: ChargeFlag }) {
  const m = FLAG_META[flag.flag];
  return (
    <span title={flag.reason}>
      <Badge tone={m.tone}>{m.label}</Badge>
    </span>
  );
}

export function StatusBadge({ charge }: { charge: Charge }) {
  if (charge.status === 'DETECTED') return null;
  const m = STATUS_META[charge.status];
  return <Badge tone={m.tone}>{m.label}</Badge>;
}
