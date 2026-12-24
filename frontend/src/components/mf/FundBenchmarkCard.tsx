import { useEffect, useState } from 'react';
import { amfiNavApi } from '../../api/amfiNav';
import type { FundComparison } from '../../api/amfiNav';

const pct = (n: number | null) => (n == null ? '—' : `${n.toFixed(2)}%`);
const signed = (n: number | null) => (n == null ? '—' : `${n > 0 ? '+' : ''}${n.toFixed(2)}%`);

export function FundBenchmarkCard({ schemeCode }: { schemeCode: string }) {
  const [c, setC] = useState<FundComparison | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    setC(null);
    setFailed(false);
    amfiNavApi.comparison(schemeCode)
      .then(r => { if (!cancelled) setC(r.data); })
      .catch(() => { if (!cancelled) setFailed(true); });
    return () => { cancelled = true; };
  }, [schemeCode]);

  if (failed) return <p className="text-2xs text-bear">The benchmark comparison could not be loaded.</p>;
  if (!c) return null;

  const rows: { label: string; fund: number | null; bench: number | null; excess: number | null }[] = [
    { label: '1 year', fund: c.fund1Y, bench: c.benchmark1Y, excess: c.excess1Y },
    { label: '3 years (CAGR)', fund: c.fund3YCagr, bench: c.benchmark3YCagr, excess: c.excess3YCagr },
    { label: '5 years (CAGR)', fund: c.fund5YCagr, bench: c.benchmark5YCagr, excess: c.excess5YCagr },
  ];

  return (
    <div className="space-y-2">
      <div className="text-2xs uppercase tracking-wider text-gray-500">Against {c.benchmarkName}</div>
      <table className="w-full text-2xs">
        <thead className="text-gray-500 text-left">
          <tr><th className="py-1">Window</th><th>Fund</th><th>Benchmark</th><th>Difference</th></tr>
        </thead>
        <tbody>
          {rows.map(r => (
            <tr key={r.label} className="border-t border-surface-border/60">
              <td className="py-1">{r.label}</td>
              <td className="font-mono">{pct(r.fund)}</td>
              <td className="font-mono">{c.benchmarkAvailable ? pct(r.bench) : 'Unavailable'}</td>
              <td className="font-mono">{signed(r.excess)}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <div className="text-2xs text-gray-500 space-y-0.5">
        <div>
          Expense ratio: {c.expenseRatioPercent == null
            ? 'not recorded'
            : `${c.expenseRatioPercent.toFixed(2)}% a year${c.expenseRatioSource ? ` (${c.expenseRatioSource})` : ''}`}
        </div>
        <div>Holdings overlap with the benchmark: {c.constituentOverlapStatus}</div>
        {c.notes.map((n, i) => <div key={i} className="text-amber-300/80">{n}</div>)}
      </div>
    </div>
  );
}
