import { useState, useEffect } from 'react';
import { Loader2 } from 'lucide-react';
import { inBadgeTurn } from '../../api/analyst';
import { decisionApi, type InvestmentDecision } from '../../api/decision';
import { useHorizonStore } from '../../store/horizonStore';
import { DecisionBadge } from '../decision/DecisionBadge';

interface Props {
  symbol: string;
  fundName?: string;
  /** AMFI scheme code — lets the engine use the fund's own NAV record and category peers. */
  schemeCode?: string | null;
  /** Kept for existing call sites. The fund's quality is judged on its own record, never on when you bought it. */
  investedValue?: number;
  currentValue?: number;
  quantity?: number;
  xirr?: number | null;
  buyDate?: string | null;
  totalMfPortfolioValue?: number;
}

export function MfTrendBadge({ symbol, fundName, schemeCode }: Props) {
  const horizon = useHorizonStore(s => s.horizon);
  const setHorizon = useHorizonStore(s => s.setHorizon);
  const [data, setData] = useState<InvestmentDecision | null>(null);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let alive = true;
    const abort = new AbortController();
    setLoading(true);
    setFailed(false);
    inBadgeTurn(() => decisionApi.fund({ symbol, fundName, schemeCode: schemeCode ?? undefined, horizon: horizon ?? undefined }, abort.signal), abort.signal)
      .then(({ data }) => { if (alive) setData(data); })
      .catch(() => { if (alive) setFailed(true); })
      .finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; abort.abort(); };
  }, [symbol, fundName, schemeCode, horizon]);

  if (loading) return <Loader2 size={16} className="animate-spin text-gray-600 inline" />;
  if (failed || !data) return <span className="text-2xs text-gray-700" title="The analysis could not be loaded.">—</span>;
  return <DecisionBadge d={data} name={fundName || data.name || symbol} onHorizonChange={setHorizon} />;
}
