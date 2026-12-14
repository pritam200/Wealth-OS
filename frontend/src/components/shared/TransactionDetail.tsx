import { useMaskedText } from '../../hooks/useMasked';
import { PeekDrawer } from './Workspace';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(n || 0);

interface Field {
  label: string;
  value: string | null | undefined;
}

interface Props {
  open: boolean;
  onClose: () => void;
  title: string;
  /** Any CSS colour (including a `rgb(var(--series-n))` token). */
  badgeColor: string;
  badgeLabel: string;
  amount: number;
  fields: Field[];
}

export function TransactionDetail({ open, onClose, title, badgeColor, badgeLabel, amount, fields }: Props) {
  const maskText = useMaskedText();

  return (
    <PeekDrawer
      open={open}
      onClose={onClose}
      label={`${badgeLabel}: ${title}`}
      title={
        <span className="flex items-center gap-2 min-w-0">
          <span
            className="px-2 py-0.5 rounded text-2xs font-semibold shrink-0"
            style={{ backgroundColor: `color-mix(in srgb, ${badgeColor} 14%, transparent)`, color: badgeColor }}
          >
            {badgeLabel}
          </span>
          <span className="truncate">{title}</span>
        </span>
      }
    >
      <div className="text-center mb-4">
        <div className="text-2xs text-gray-500 mb-1">Amount</div>
        <div className="text-2xl font-bold font-mono" style={{ color: badgeColor }}>
          {maskText(fmtINR(amount))}
        </div>
      </div>

      <dl className="space-y-2.5">
        {fields.filter(f => f.value).map(f => (
          <div key={f.label} className="flex justify-between items-start gap-4 py-1.5 border-b border-surface-border/40 last:border-0">
            <dt className="text-2xs text-gray-500 shrink-0 w-28">{f.label}</dt>
            <dd className="text-xs text-ink text-right break-words min-w-0">{f.value}</dd>
          </div>
        ))}
      </dl>
    </PeekDrawer>
  );
}
