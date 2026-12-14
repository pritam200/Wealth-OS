import { TrendingUp } from 'lucide-react';
import type { CardResponse } from '../../api/card';
import { useMaskedText } from '../../hooks/useMasked';
import { cardVerdict } from '../../utils/cardVerdict';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);

export function CardBreakEven({ card, assumedAnnualSpend }: {
  card: CardResponse; assumedAnnualSpend: number;
}) {
  const maskText = useMaskedText();
  const { verdict, bestRate, breakEvenSpend, rewardsAtSpend, netValue, progress } =
    cardVerdict(card, assumedAnnualSpend);

  const pill = verdict === 'KEEP' ? 'pill-bull' : verdict === 'REPLACE' ? 'pill-bear' : 'pill-neutral';
  const label = verdict === 'KEEP' ? 'Worth keeping'
    : verdict === 'REPLACE' ? 'Consider replacing' : 'Fee not covered';

  if (bestRate === 0 && (card.annualFee ?? 0) === 0) {
    return (
      <div className="text-2xs text-gray-600">
        No reward rates recorded for this card — add them to see fee viability.
      </div>
    );
  }

  return (
    <div>
      <div className="flex items-center justify-between mb-2">
        <span className="stat-label flex items-center gap-1.5">
          <TrendingUp size={16} /> Fee viability
        </span>
        <span className={pill}>{label}</span>
      </div>

      <div className="grid grid-cols-3 gap-2 mb-2.5">
        <div>
          <div className="stat-label mb-0.5">Rewards</div>
          <div className="text-xs font-mono tabular-nums text-gray-200">{maskText(fmt(rewardsAtSpend))}</div>
        </div>
        <div>
          <div className="stat-label mb-0.5">Annual fee</div>
          <div className="text-xs font-mono tabular-nums text-gray-200">{fmt(card.annualFee ?? 0)}</div>
        </div>
        <div>
          <div className="stat-label mb-0.5">Net value</div>
          <div className={`text-xs font-mono tabular-nums font-semibold ${netValue >= 0 ? 'text-bull' : 'text-bear'}`}>
            {netValue >= 0 ? '+' : ''}{maskText(fmt(netValue))}
          </div>
        </div>
      </div>

      {breakEvenSpend == null ? (
        <p className="text-2xs text-gray-500">
          No annual fee — every reward earned is net gain.
        </p>
      ) : (
        <>
          <div className="w-full h-1.5 rounded-full bg-surface-hover overflow-hidden">
            <div className={`h-full rounded-full ${netValue >= 0 ? 'bg-bull' : 'bg-neutral'}`}
                 style={{ width: `${progress}%` }} />
          </div>
          <p className="text-2xs text-gray-500 mt-1.5">
            Break even at <span className="font-mono tabular-nums text-gray-300">{fmt(breakEvenSpend)}</span> annual
            spend at <span className="font-mono tabular-nums">{bestRate.toFixed(2)}%</span>
            {netValue < 0 && (
              <> — <span className="text-neutral font-mono tabular-nums">{fmt(breakEvenSpend - assumedAnnualSpend)}</span> more needed</>
            )}
          </p>
        </>
      )}
    </div>
  );
}
