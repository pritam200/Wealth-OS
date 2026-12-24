import { useEffect, useState } from 'react';
import { valuationApi } from '../../api/valuation';
import type { StockValuation } from '../../api/valuation';

const fmt = (n: number) => n.toLocaleString('en-IN', { maximumFractionDigits: 2 });

export function ValuationCard({ symbol }: { symbol: string }) {
  const [v, setV] = useState<StockValuation | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    setV(null); setFailed(false);
    valuationApi.get(symbol)
      .then(r => { if (!cancelled) setV(r.data); })
      .catch(() => { if (!cancelled) setFailed(true); });
    return () => { cancelled = true; };
  }, [symbol]);

  if (failed) return <div className="card text-xs text-bear">Long-run valuation could not be loaded.</div>;
  if (!v) return null;
  const band = v.fiveYearPriceBand;

  return (
    <div className="card space-y-3">
      <div>
        <h2 className="font-semibold text-ink">Long-run valuation</h2>
        <p className="text-2xs text-gray-600 mt-0.5">What the stored history supports, and what it cannot.</p>
      </div>
      <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
        <div className="bg-surface-hover rounded-lg p-3">
          <div className="stat-label">ROCE</div>
          <div className="text-ink font-medium text-sm mt-1">Unavailable</div>
          <div className="text-2xs text-gray-600 mt-1">{v.roceStatus}</div>
        </div>
        <div className="bg-surface-hover rounded-lg p-3">
          <div className="stat-label">5-year price range</div>
          {band ? (
            <>
              <div className="text-ink font-medium font-mono text-sm mt-1">
                ₹{fmt(band.low)} – ₹{fmt(band.high)} · median ₹{fmt(band.median)}
              </div>
              <div className="text-2xs text-gray-600 mt-1">
                Last close ₹{fmt(band.lastClose)}, at the {fmt(band.lastClosePercentile)}th percentile of {band.observations} daily closes
                ({band.from} to {band.to}).
              </div>
            </>
          ) : (
            <div className="text-2xs text-gray-600 mt-1">{v.notes.join(' ') || 'No stored closes.'}</div>
          )}
        </div>
      </div>
      <p className="text-2xs text-gray-600">{v.peBandStatus}</p>
      {v.fundamentalsUpdatedAt && (
        <p className="text-2xs text-gray-600">Fundamentals last refreshed {v.fundamentalsUpdatedAt.slice(0, 10)}.</p>
      )}
    </div>
  );
}
