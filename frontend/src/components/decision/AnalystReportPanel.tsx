import { useState } from 'react';
import { FileText, RefreshCw, ExternalLink } from 'lucide-react';
import { analystReportApi, MISSING, type AnalystReport, type Claim, type ReportRow } from '../../api/analystReport';
import type { InvestmentDecision } from '../../api/decision';

function Heading({ n, title }: { n: number; title: string }) {
  return <h5 className="text-2xs uppercase tracking-wide text-gray-400 font-semibold mt-3 mb-1.5">{n}. {title}</h5>;
}

function ClaimText({ label, c }: { label?: string; c: Claim | null }) {
  if (!c) return null;
  return (
    <p className="text-gray-300 leading-relaxed">
      {label && <span className="text-ink font-semibold">{label}: </span>}
      {c.text}
      {c.evidence.length > 0 && <span className="text-gray-600 font-mono text-[10px]"> [{c.evidence.join(', ')}]</span>}
    </p>
  );
}

function Rows({ rows }: { rows: ReportRow[] }) {
  return (
    <table className="w-full text-2xs">
      <tbody>
        {rows.map(r => (
          <tr key={r.id} className="border-b border-surface-border/40 align-top">
            <td className="py-1 pr-2 font-mono text-gray-600 w-8">{r.id}</td>
            <td className="py-1 pr-2 text-gray-400">{r.label}</td>
            <td className="py-1 pr-2 text-right whitespace-nowrap">
              {r.value == null
                ? <span className="text-amber-300/70 italic">{MISSING}</span>
                : <span className="font-mono text-ink">{r.value}</span>}
            </td>
            <td className="py-1 text-gray-600">{[r.note, r.asOf && `as of ${r.asOf}`, r.source].filter(Boolean).join(' · ')}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function Audit({ r }: { r: AnalystReport }) {
  const a = r.audit;
  const item = (k: string, v: React.ReactNode) => (
    <div className="flex gap-2"><span className="text-gray-500 w-44 shrink-0">{k}</span><span className="text-gray-300">{v}</span></div>
  );
  return (
    <div className="space-y-1 text-2xs">
      {item('Rating (engine, fixed)', <span className="text-ink font-semibold">{a.ratingLabel}{a.confidence ? ` · confidence ${a.confidence}` : ''}</span>)}
      {item('Horizon', `${a.horizonLabel ?? a.horizon ?? '—'}${a.horizonAssumed ? ' (assumed default)' : ''}`)}
      {a.composite != null && item('Composite score', <span className="font-mono">{a.composite.toFixed(2)} on −2…+2</span>)}
      {a.baseRule && item('Base rule', a.baseRule)}
      {item('Data-quality gate', `${a.checksPassed} of ${a.checksTotal} checks passed${a.failedChecks.length ? ` — failed: ${a.failedChecks.join('; ')}` : ''}`)}
      {item('Low-confidence fallback', a.lowConfidenceFallback ? 'Applied' : 'Not applied')}
      {item('Adjustments', a.adjustments.length ? a.adjustments.join(' · ') : 'None')}
      {item('Single-stock cap (10% of assets)', a.singleHoldingCap)}
      {item('Sector cap (35% of stocks)', a.sectorCap)}
      {item('Thematic-fund cap (10% of assets)', a.thematicCap)}
      {item('Caps measured on', <span className={a.capsWarnings.length ? 'text-amber-300/80' : undefined}>{a.capsBasis}</span>)}
      <p className="text-gray-600">{a.capsScope}</p>
      {a.capsDisclosures.length > 0 && (
        <ul className="list-disc pl-4 text-gray-500">{a.capsDisclosures.map((x, i) => <li key={i}>{x}</li>)}</ul>
      )}
      {a.capsWarnings.length > 0 && (
        <div className="text-amber-300/80">
          Data-quality warnings (the rating is not blocked):
          <ul className="list-disc pl-4">{a.capsWarnings.map((x, i) => <li key={i}>{x}</li>)}</ul>
        </div>
      )}
    </div>
  );
}

function Report({ r }: { r: AnalystReport }) {
  const n = r.narrative;
  const fund = r.assetType === 'MUTUAL_FUND';
  return (
    <div className="space-y-1.5 text-xs">
      <div className="text-2xs text-gray-500">
        Rating date <span className="text-gray-300">{r.ratingDate ?? '—'}</span> — nothing dated later is used.
        {r.status === 'UNAVAILABLE' && <div className="text-amber-300/80 mt-1">{r.statusReason}</div>}
      </div>

      <Heading n={1} title="Executive verdict & engine audit" />
      <ClaimText c={n?.executiveVerdict ?? null} />
      <Audit r={r} />

      <Heading n={2} title="Current financial health" />
      {!fund && (
        <>
          <ClaimText label="Operating reality" c={n?.operatingReality ?? null} />
          <ClaimText label="Debt & solvency" c={n?.debtAndSolvency ?? null} />
          <ClaimText label="Governance & liquidity" c={n?.governanceAndLiquidity ?? null} />
        </>
      )}
      <Rows rows={r.snapshot} />

      <Heading n={3} title="5-year trend & valuation" />
      {!fund && (
        <>
          <ClaimText label="Compounding vs cyclicality" c={n?.compoundingVsCyclicality ?? null} />
          <ClaimText label="Balance-sheet trajectory" c={n?.balanceSheetTrajectory ?? null} />
          <ClaimText label="Price vs fundamentals" c={n?.priceVsFundamentals ?? null} />
        </>
      )}
      {fund && <ClaimText label="Price vs fundamentals" c={n?.priceVsFundamentals ?? null} />}
      <Rows rows={r.trend} />

      <Heading n={4} title="News & catalysts (do not change the rating)" />
      {r.news.length === 0 && <p className="text-2xs text-gray-600">No dated news on or before the rating date.</p>}
      <ul className="space-y-1.5">
        {r.news.map(x => (
          <li key={x.id} className="text-2xs">
            <div className="flex gap-1.5 flex-wrap items-baseline">
              <span className="font-mono text-gray-600">{x.id}</span>
              <span className="text-gray-500">{x.date}</span>
              {x.classification && (
                <span className={`px-1 rounded border text-[10px] ${x.classification === 'HOLD_BACK_RISK'
                  ? 'text-amber-300/90 border-amber-400/30' : 'text-gray-400 border-surface-border'}`}>
                  {x.classification === 'HOLD_BACK_RISK' ? 'Hold-back risk' : 'Neutral / supportive'}
                </span>
              )}
              <span className="text-gray-300">{x.headline}</span>
              {x.publisher && <span className="text-gray-600">· {x.publisher}</span>}
              {x.url && <a href={x.url} target="_blank" rel="noreferrer" className="text-gray-500 hover:text-ink"><ExternalLink className="w-3 h-3 inline" /></a>}
            </div>
            {x.commentary && <p className="text-gray-400 ml-6">{x.commentary}</p>}
          </li>
        ))}
      </ul>

      <Heading n={5} title="Pillars, missing data & scenario ranges" />
      <div className="grid grid-cols-1 md:grid-cols-2 gap-2">
        {r.pillars.map(p => (
          <div key={p.pillar} className="rounded border border-surface-border/60 p-2 text-2xs space-y-0.5">
            <div className="flex justify-between gap-2">
              <span className="text-ink font-semibold">{p.pillar}</span>
              <span className="font-mono text-gray-400">
                {p.score == null ? <span className="text-amber-300/70 italic">{MISSING}</span> : `${p.score > 0 ? '+' : ''}${p.score.toFixed(2)}`}
                {p.weightPct != null && <span className="text-gray-600"> · weight {p.weightPct}%</span>}
              </span>
            </div>
            {p.findings.map((f, i) => <p key={i} className="text-gray-500">{f}</p>)}
            {p.commentary && <p className="text-gray-300">{p.commentary}{p.evidence.length > 0 && <span className="text-gray-600 font-mono text-[10px]"> [{p.evidence.join(', ')}]</span>}</p>}
          </div>
        ))}
      </div>
      <div className="text-2xs">
        <div className="text-gray-400 font-semibold mt-2 mb-1">Missing / un-scored data ledger</div>
        {r.missingLedger.length === 0
          ? <p className="text-gray-600">Nothing missing.</p>
          : <ul className="space-y-0.5">{r.missingLedger.map((m, i) => <li key={i} className="text-gray-500">▸ {m}</li>)}</ul>}
      </div>
      {r.scenarios.length > 0 && (
        <div className="text-2xs">
          <div className="text-gray-400 font-semibold mt-2 mb-1">Bear / base / bull — past outcomes, not targets</div>
          <Rows rows={r.scenarios} />
        </div>
      )}

      <p className="text-[10px] text-gray-600 pt-2">
        {n ? `Commentary by ${r.model ?? 'the AI model'} (${r.promptVersion}); it explains the engine's rating and cannot change it.` : 'No AI commentary — engine output only.'}
        {r.removedFigures.length > 0 && ` ${r.removedFigures.length} figure(s) not found in the inputs were removed.`}
        {' '}Generated {new Date(r.generatedAt).toLocaleString('en-IN')}.
      </p>
    </div>
  );
}

/** The analyst report on demand: the model is only called when the user asks for it. */
export function AnalystReportPanel({ d }: { d: InvestmentDecision }) {
  const [report, setReport] = useState<AnalystReport | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const horizon = d.horizonAssumed ? undefined : d.horizon;

  const load = async (refresh: boolean) => {
    setLoading(true);
    setError(null);
    try {
      const r = d.instrumentType === 'MUTUAL_FUND'
        ? await analystReportApi.fund({ symbol: d.symbol, schemeCode: d.schemeCode ?? undefined, horizon }, refresh)
        : await analystReportApi.stock(d.symbol, horizon, refresh);
      setReport(r);
    } catch {
      setError('The report could not be generated. Try again shortly.');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="space-y-2">
      <div className="flex items-center gap-2 flex-wrap">
        <button type="button" className="btn-secondary text-2xs inline-flex items-center gap-1.5" disabled={loading} onClick={() => load(report != null)}>
          {report ? <RefreshCw className={`w-3 h-3 ${loading ? 'animate-spin' : ''}`} /> : <FileText className="w-3 h-3" />}
          {loading ? 'Writing report…' : report ? 'Regenerate' : 'Generate analyst report'}
        </button>
        <span className="text-2xs text-gray-600">Uses your AI model to explain the engine's rating. Missing inputs are shown as {MISSING}.</span>
      </div>
      {error && <p className="text-2xs text-bear">{error}</p>}
      {report && <Report r={report} />}
    </div>
  );
}
