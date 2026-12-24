import { useState, useEffect } from 'react';
import { Loader2, RotateCw } from 'lucide-react';
import { inBadgeTurn } from '../../api/analyst';
import { decisionApi, type InvestmentDecision } from '../../api/decision';
import { useHorizonStore } from '../../store/horizonStore';
import { DecisionBadge } from '../decision/DecisionBadge';

interface Props {
  symbol: string;
  name?: string;
  /** Kept for existing call sites; the engine reads the position from the user's own holdings. */
  pnlPercent?: number;
  holdingValue?: number;
  totalPortfolioValue?: number;
}

// The decision engine's view of a stock, the same one AI Advisor shows. Position size, P&L and
// portfolio weight come from the server's record of the user's holdings, not from this row.
export function HoldingTrendBadge({ symbol, name }: Props) {
  const horizon = useHorizonStore(s => s.horizon);
  const setHorizon = useHorizonStore(s => s.setHorizon);
  const [data, setData] = useState<InvestmentDecision | null>(null);
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (symbol.endsWith('.MF')) return;
    let alive = true;
    const abort = new AbortController();
    setLoading(true);
    setFailed(false);
    inBadgeTurn(() => decisionApi.stock(symbol, horizon ?? undefined, abort.signal), abort.signal)
      .then(({ data }) => { if (alive) setData(data); })
      .catch(() => { if (alive) setFailed(true); })
      .finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; abort.abort(); };
  }, [symbol, horizon, attempt]);

  if (symbol.endsWith('.MF')) return <span className="text-2xs text-gray-700">—</span>;
  if (loading && !data) return <Loader2 size={16} className="animate-spin text-gray-600 inline" />;
  if (failed) {
    return (
      <button type="button" onClick={() => setAttempt(a => a + 1)}
        className="inline-flex items-center gap-1 text-2xs text-gray-500 hover:text-gray-300"
        title="Couldn't load the analysis for this holding — click to try again.">
        <RotateCw size={16} /> Retry
      </button>
    );
  }
  if (!data) return <span className="text-2xs text-gray-700">—</span>;
  return <DecisionBadge d={data} name={name ?? data.name ?? symbol} onHorizonChange={setHorizon} />;
}
