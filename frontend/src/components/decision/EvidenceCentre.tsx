import { useState } from 'react';
import { ChevronDown, ChevronRight, ExternalLink, TrendingDown, TrendingUp, Minus, ShieldCheck, ShieldAlert, ShieldQuestion, AlertOctagon } from 'lucide-react';
import type {
  Dimension, Signal, ScoreTrail, NewsDigest, MarketEvent, MarketContext, ScenarioForecast, ForecastBand, EvidenceKind,
} from '../../api/decision';

const KIND_LABEL: Record<EvidenceKind, string> = { FACT: 'Fact', CALCULATION: 'Calculated', ASSUMPTION: 'Assumption', OPINION: 'Opinion' };

const pct = (f: number | null | undefined, dp = 1) => (f == null ? '—' : `${(f * 100).toFixed(dp)}%`);
const inr = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(n);

/** Score chip that never relies on colour alone: icon + word + number. */
export function ScoreChip({ score }: { score: number | null }) {
  if (score == null) return <span className="text-2xs text-gray-500 border border-dashed border-gray-700 rounded px-1">Context — not scored</span>;
  const tone = score >= 0.5 ? 'pos' : score <= -0.5 ? 'neg' : 'mid';
  const Icon = tone === 'pos' ? TrendingUp : tone === 'neg' ? TrendingDown : Minus;
  const cls = tone === 'pos' ? 'text-bull border-bull/30 bg-bull/10' : tone === 'neg' ? 'text-bear border-bear/40 bg-bear/10' : 'text-gray-300 border-surface-border';
  const word = tone === 'pos' ? 'Positive' : tone === 'neg' ? 'Negative' : 'Neutral';
  return (
    <span className={`inline-flex items-center gap-1 text-2xs rounded border px-1 ${cls}`} aria-label={`${word}, score ${score}`}>
      <Icon size={16} aria-hidden />{word} <span className="font-mono">{score > 0 ? '+' : ''}{score.toFixed(2)}</span>
    </span>
  );
}

function SignalRow({ s }: { s: Signal }) {
  const [open, setOpen] = useState(false);
  return (
    <li className="border-b border-surface-border/40 last:border-0">
      <button type="button" onClick={() => setOpen(o => !o)} aria-expanded={open}
        className="w-full flex items-center gap-2 py-1.5 text-left hover:bg-surface-hover/40 rounded">
        {open ? <ChevronDown size={16} className="text-gray-500 shrink-0" /> : <ChevronRight size={16} className="text-gray-500 shrink-0" />}
        <span className="text-2xs text-gray-300 flex-1 min-w-0">{s.name}</span>
        {s.value && <span className="font-mono text-2xs text-ink">{s.value}</span>}
        <ScoreChip score={s.score} />
      </button>
      {open && (
        <dl className="grid grid-cols-[max-content_1fr] gap-x-3 gap-y-0.5 text-2xs text-gray-400 pl-6 pb-2">
          <dt className="text-gray-500">Type</dt><dd>{KIND_LABEL[s.kind]}</dd>
          {s.interpretation && <><dt className="text-gray-500">Result</dt><dd className="text-gray-300">{s.interpretation}</dd></>}
          {s.formula && <><dt className="text-gray-500">Formula</dt><dd>{s.formula}</dd></>}
          {s.inputs.length > 0 && (
            <><dt className="text-gray-500">Inputs</dt><dd>{s.inputs.map((i, k) => (
              <div key={k}>{i.name}: <span className="font-mono text-ink">{i.value ?? '—'}</span>{i.source && <span className="text-gray-600"> · {i.source}{i.asOf ? `, ${i.asOf}` : ''}</span>}</div>
            ))}</dd></>
          )}
          {s.threshold && <><dt className="text-gray-500">Threshold</dt><dd>{s.threshold}</dd></>}
          {s.score != null && <><dt className="text-gray-500">Weight</dt><dd>{s.weight} within {s.dimension}</dd></>}
          {s.comparison && <><dt className="text-gray-500">Comparison</dt><dd>{s.comparison}</dd></>}
          <dt className="text-gray-500">Source</dt>
          <dd>
            {s.sourceUrl ? <a href={s.sourceUrl} target="_blank" rel="noopener noreferrer" className="text-brand hover:underline inline-flex items-center gap-0.5">{s.source ?? 'Source'}<ExternalLink size={16} /></a> : (s.source ?? '—')}
            {s.dataAsOf && <span className="text-gray-600"> · data as of {s.dataAsOf}</span>}
          </dd>
          {s.limitation && <><dt className="text-gray-500">Limitation</dt><dd className="text-amber-300/80">{s.limitation}</dd></>}
          <dt className="text-gray-500">Evidence ID</dt><dd className="font-mono text-gray-600">{s.id}</dd>
        </dl>
      )}
    </li>
  );
}

/** Every signal behind every dimension, one click from its formula, inputs, threshold and source. */
export function EvidenceCentre({ dimensions, generatedAt }: { dimensions: Dimension[]; generatedAt?: string }) {
  const withSignals = dimensions.filter(d => (d.signals?.length ?? 0) > 0);
  if (withSignals.length === 0) return null;
  const negatives = withSignals.flatMap(d => d.signals!).filter(s => s.score != null && s.score <= -0.5).length;
  return (
    <div className="space-y-2">
      <p className="text-2xs text-gray-500">
        Open any signal to see how it was calculated, the threshold it was judged against and the source.
        {negatives > 0 && <span className="text-bear"> {negatives} negative signal{negatives > 1 ? 's' : ''} marked <TrendingDown size={16} className="inline" aria-hidden /> Negative.</span>}
        {generatedAt && <> Calculated {new Date(generatedAt).toLocaleString('en-IN')}.</>}
      </p>
      {withSignals.map(d => (
        <details key={d.name} className="rounded-lg border border-surface-border/60 px-2.5 py-1.5" open={withSignals.length <= 2}>
          <summary className="cursor-pointer flex items-center justify-between gap-2 text-xs text-ink font-semibold">
            <span>{d.name} <span className="text-2xs font-normal text-gray-500">· {d.signals!.length} signals</span></span>
            <ScoreChip score={d.score} />
          </summary>
          <ul className="mt-1">{d.signals!.map(s => <SignalRow key={s.id} s={s} />)}</ul>
        </details>
      ))}
    </div>
  );
}

/** Dimension score × weight → composite → base rule → named overrides → final label. */
export function ScoreTrailView({ trail }: { trail: ScoreTrail }) {
  return (
    <div className="space-y-2 text-2xs">
      <table className="w-full text-left">
        <thead className="text-gray-500"><tr><th className="font-normal">Dimension</th><th className="font-normal">Score</th><th className="font-normal">Weight</th><th className="font-normal">Contribution</th><th className="font-normal">Inputs available</th></tr></thead>
        <tbody>
          {trail.steps.map(s => (
            <tr key={s.dimension} className="border-t border-surface-border/40">
              <td className="py-0.5 text-gray-300">{s.dimension}</td>
              <td><ScoreChip score={s.score} /></td>
              <td className="font-mono text-gray-400">{(s.weight * 100).toFixed(0)}%</td>
              <td className="font-mono text-gray-300">{s.contribution == null ? <span className="text-gray-600">excluded ({s.status.toLowerCase()})</span> : (s.contribution > 0 ? '+' : '') + s.contribution.toFixed(3)}</td>
              <td className="text-gray-500">{Math.round(s.coverage * 100)}% · {s.signalCount} signals</td>
            </tr>
          ))}
          <tr className="border-t border-surface-border">
            <td className="py-0.5 text-ink font-semibold">Composite</td>
            <td colSpan={4} className="font-mono text-ink">{trail.composite == null ? '—' : trail.composite.toFixed(2)} <span className="text-gray-500 font-sans">· {Math.round(trail.coverage * 100)}% of weighted evidence available</span></td>
          </tr>
        </tbody>
      </table>
      <div className="text-gray-400"><span className="text-gray-500">Base rule: </span>{trail.baseRule}</div>
      {trail.adjustments.length > 0 && (
        <div>
          <div className="text-gray-500">Rules that changed the label</div>
          <ul className="list-disc pl-4 text-gray-300">{trail.adjustments.map((a, i) => <li key={i}>{a}</li>)}</ul>
        </div>
      )}
      <div className="text-gray-300">Final: <span className="font-semibold text-ink">{trail.finalLabel}</span></div>
      <div className="text-gray-600">Snapshot <span className="font-mono">{trail.snapshotId}</span> — the same engine, inputs and data date always give this ID, so two reports can be compared.</div>
    </div>
  );
}

const VERIFY: Record<MarketEvent['verification'], { label: string; cls: string; Icon: typeof ShieldCheck }> = {
  VERIFIED: { label: 'Exchange filing', cls: 'text-bull border-bull/30', Icon: ShieldCheck },
  CORROBORATED: { label: 'Corroborated', cls: 'text-sky-300 border-sky-400/30', Icon: ShieldQuestion },
  UNVERIFIED: { label: 'Unverified report', cls: 'text-amber-300 border-amber-400/30', Icon: ShieldAlert },
};

function EventRow({ e }: { e: MarketEvent }) {
  const v = VERIFY[e.verification];
  const neg = e.sentiment === 'NEGATIVE', high = e.materiality === 'HIGH';
  return (
    <li className={`rounded border px-2 py-1.5 space-y-0.5 ${neg && high ? 'border-bear/50 bg-bear/5' : 'border-surface-border/50'}`}>
      <div className="flex items-start gap-1.5">
        {neg && high && <AlertOctagon size={16} className="text-bear shrink-0 mt-px" aria-label="Material negative event" />}
        {e.url ? <a href={e.url} target="_blank" rel="noopener noreferrer" className="text-2xs text-ink hover:underline flex-1">{e.headline}</a>
          : <span className="text-2xs text-ink flex-1">{e.headline}</span>}
      </div>
      <div className="flex flex-wrap items-center gap-1.5 text-2xs text-gray-500">
        <span className={`inline-flex items-center gap-0.5 border rounded px-1 ${v.cls}`}><v.Icon size={16} aria-hidden />{v.label}</span>
        <span>{e.publisher}{e.alsoReportedBy.length > 0 ? ` +${e.alsoReportedBy.length} more` : ''}</span>
        <span>· {e.publishedAt ? new Date(e.publishedAt).toLocaleDateString('en-IN') : 'undated'} ({e.ageDays}d ago)</span>
        <span>· {e.category.replace(/_/g, ' ').toLowerCase()}</span>
        <span className={high ? 'text-ink' : ''}>· {e.materiality.toLowerCase()} materiality</span>
        <span className={neg ? 'text-bear' : e.sentiment === 'POSITIVE' ? 'text-bull' : ''}>· {e.sentiment.toLowerCase()}</span>
      </div>
      <div className="text-2xs text-gray-400">{e.impact}</div>
    </li>
  );
}

/** Filings and headlines, current first; stale items are labelled, never shown as current. */
export function NewsPanel({ news }: { news: NewsDigest }) {
  const current = news.events.filter(e => e.current), older = news.events.filter(e => !e.current);
  const dropped = news.droppedUndated + news.droppedOld + news.droppedUnrelated;
  return (
    <div className="space-y-2">
      <p className="text-2xs text-gray-500">
        News can only make a decision more cautious — a verified, material negative event pauses buying. It never creates a buy or sell.
        {' '}Retrieved {new Date(news.retrievedAt).toLocaleString('en-IN')}.
      </p>
      {news.sourcesFailed.length > 0 && (
        <p className="text-2xs text-amber-300/90 flex items-center gap-1"><ShieldAlert size={16} aria-hidden />Could not reach: {news.sourcesFailed.join(', ')} — absence of news here is not proof of no news.</p>
      )}
      {current.length === 0 ? <p className="text-2xs text-gray-500">No current (last 30 days) filings or company-specific headlines found in {news.sourcesOk.join(', ') || 'the connected sources'}.</p>
        : <ul className="space-y-1.5">{current.slice(0, 12).map(e => <EventRow key={e.id} e={e} />)}</ul>}
      {older.length > 0 && (
        <details><summary className="text-2xs text-gray-500 cursor-pointer">Older than 30 days — not current ({older.length})</summary>
          <ul className="space-y-1.5 mt-1 opacity-75">{older.slice(0, 10).map(e => <EventRow key={e.id} e={e} />)}</ul>
        </details>
      )}
      <p className="text-2xs text-gray-600">
        {news.mergedDuplicates > 0 && `${news.mergedDuplicates} syndicated copies merged. `}
        {dropped > 0 && `${dropped} items dropped (undated ${news.droppedUndated}, older than 180 days ${news.droppedOld}, not about this company ${news.droppedUnrelated}). `}
        Sources: {news.sourcesOk.join(', ') || 'none answered'}.
      </p>
    </div>
  );
}

const REGIME: Record<MarketContext['regime'], { label: string; cls: string }> = {
  UPTREND: { label: 'Uptrend', cls: 'text-bull border-bull/30' },
  SIDEWAYS: { label: 'Sideways', cls: 'text-gray-300 border-surface-border' },
  DOWNTREND: { label: 'Downtrend', cls: 'text-amber-300 border-amber-400/30' },
  CORRECTION: { label: 'Correction', cls: 'text-bear border-bear/40' },
  BEAR_MARKET: { label: 'Bear market', cls: 'text-bear border-bear/40' },
  UNKNOWN: { label: 'Unknown', cls: 'text-gray-500 border-dashed border-gray-700' },
};

export function MarketContextPanel({ m }: { m: MarketContext }) {
  const r = REGIME[m.regime];
  return (
    <div className="space-y-1.5 text-2xs">
      <div className="flex flex-wrap items-center gap-2">
        <span className={`border rounded px-1.5 py-0.5 font-semibold ${r.cls}`}>{m.index}: {r.label}</span>
        <span className="text-gray-400">Level <span className="font-mono text-ink">{m.level?.toLocaleString('en-IN', { maximumFractionDigits: 0 }) ?? '—'}</span>{m.asOf && ` as of ${m.asOf}`}</span>
        {m.aboveSma200 != null && <span className={m.aboveSma200 ? 'text-bull' : 'text-bear'}>{m.aboveSma200 ? 'Above' : 'Below'} 200-day average</span>}
        <span className="text-gray-400">12M {pct(m.return12M)} · 3M {pct(m.return3M)} · off high {pct(m.drawdownFromHigh)}</span>
        {m.vix != null && <span className={m.vix >= 20 ? 'text-bear' : 'text-gray-400'}>India VIX {m.vix.toFixed(1)}</span>}
      </div>
      <p className="text-gray-300">{m.interpretation}</p>
      <p className="text-gray-600">Context only — it shapes entry advice, never the score. Source: <a href={m.sourceUrl} target="_blank" rel="noopener noreferrer" className="text-brand hover:underline">{m.source}</a></p>
      {m.unavailable.length > 0 && <p className="text-gray-600">Not connected: {m.unavailable.join('; ')}.</p>}
    </div>
  );
}

/** Empirical bear/base/bull ranges with their historical calibration. */
const METHOD_LABEL: Record<ForecastBand['method'], { label: string; title: string }> = {
  VOLATILITY: { label: 'Volatility band', title: 'σ of the last 120 daily returns, scaled to the horizon, zero drift' },
  EMPIRICAL: { label: 'Past windows', title: 'Distribution of this instrument’s own returns over every past window of the same length' },
};

export function ForecastPanel({ f, unit = 'price' }: { f: ScenarioForecast; unit?: 'price' | 'NAV' }) {
  if (f.horizons.length === 0) {
    return <p className="text-2xs text-gray-500">No scenario range. {f.note ?? 'Too little price history for any range.'}</p>;
  }
  return (
    <div className="space-y-2 text-2xs">
      <p className="text-gray-500">
        Not a price target. Up to 6 months the range comes from current volatility; from 12 months it is what happened over past windows
        of the same length for this {unit === 'NAV' ? 'fund' : 'instrument'}{f.asOf ? `, from ${unit} ${inr(f.startValue)} on ${f.asOf}` : ''}.
      </p>
      <div className="overflow-x-auto">
        <table className="w-full text-left min-w-[620px]">
          <thead className="text-gray-500"><tr><th className="font-normal">Horizon</th><th className="font-normal">Method</th><th className="font-normal">Bear (10th pct)</th><th className="font-normal">Base (median)</th><th className="font-normal">Bull (90th pct)</th><th className="font-normal">Sample</th><th className="font-normal">Past band held</th></tr></thead>
          <tbody>
            {f.horizons.map(b => b.status === 'AVAILABLE' ? (
              <tr key={b.horizon} className="border-t border-surface-border/40 align-top">
                <td className="py-0.5 text-gray-300">{b.horizon}</td>
                <td className="text-gray-400" title={METHOD_LABEL[b.method]?.title}>{METHOD_LABEL[b.method]?.label ?? b.method}</td>
                <td className={b.bear != null && b.bear < 0 ? 'text-bear' : 'text-gray-300'}>{inr(b.bearValue)} <span className="text-gray-500">({pct(b.bear)})</span></td>
                <td className="text-gray-300">{inr(b.baseValue)} <span className="text-gray-500">({pct(b.base)})</span></td>
                <td className="text-bull">{inr(b.bullValue)} <span className="text-gray-500">({pct(b.bull)})</span></td>
                <td className="text-gray-500">
                  {b.method === 'VOLATILITY' ? `${b.windows} daily returns` : `${b.independentWindows} independent`}
                  {b.lossFrequency != null && <div>lost money in {pct(b.lossFrequency, 0)} of windows</div>}
                </td>
                <td className="text-gray-400">
                  {b.calibration?.coverage != null ? `${pct(b.calibration.coverage, 0)} of ${b.calibration.tests} tests` : 'not testable'}
                  {b.note && <div className={b.method === 'VOLATILITY' ? 'text-gray-500' : 'text-amber-300/80'}>{b.note}</div>}
                </td>
              </tr>
            ) : (
              <tr key={b.horizon} className="border-t border-surface-border/40"><td className="py-0.5 text-gray-300">{b.horizon}</td><td className="text-gray-500">{METHOD_LABEL[b.method]?.label ?? ''}</td><td colSpan={5} className="text-gray-500 italic">{b.note}</td></tr>
            ))}
          </tbody>
        </table>
      </div>
      {f.horizons.some(b => b.calibration?.verdict) && (
        <ul className="text-gray-500 list-disc pl-4">{f.horizons.filter(b => b.calibration?.coverage != null).map(b => <li key={b.horizon}>{b.horizon}: {b.calibration!.verdict}</li>)}</ul>
      )}
      <details><summary className="text-gray-500 cursor-pointer">Method, assumptions and limitations</summary>
        <p className="text-gray-500 mt-1">{f.method}</p>
        <ul className="list-disc pl-4 text-gray-500">{[...f.assumptions, ...f.limitations].map((x, i) => <li key={i}>{x}</li>)}</ul>
      </details>
    </div>
  );
}
