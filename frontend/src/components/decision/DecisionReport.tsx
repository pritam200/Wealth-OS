import { CheckCircle2, XCircle, AlertTriangle, ExternalLink } from 'lucide-react';
import {
  RECOMMENDATION_META, TONE_CLASS, GRADE_META, HORIZONS, CONCENTRATION_LABEL,
  type InvestmentDecision, type Dimension, type Evidence, type EvidenceKind, type Horizon,
} from '../../api/decision';
import { EvidenceCentre, ScoreTrailView, NewsPanel, MarketContextPanel, ForecastPanel } from './EvidenceCentre';
import { AnalystReportPanel } from './AnalystReportPanel';

const KIND_META: Record<EvidenceKind, { label: string; cls: string; title: string }> = {
  FACT:        { label: 'Fact',        cls: 'text-sky-300/90 border-sky-400/30',     title: 'Reported by a data provider' },
  CALCULATION: { label: 'Calculated',  cls: 'text-gray-300 border-surface-border',   title: 'Computed here from reported data' },
  ASSUMPTION:  { label: 'Assumption',  cls: 'text-amber-300/90 border-amber-400/30', title: 'A parameter chosen by the model' },
  OPINION:     { label: 'Opinion',     cls: 'text-violet-300/90 border-violet-400/30', title: 'A judgement, e.g. AI research' },
};

export function KindTag({ kind }: { kind: EvidenceKind }) {
  const m = KIND_META[kind];
  return <span title={m.title} className={`text-[10px] uppercase tracking-wide px-1 rounded border ${m.cls}`}>{m.label}</span>;
}

function ScoreBar({ score }: { score: number | null }) {
  if (score == null) return <span className="text-2xs text-gray-600">not assessed</span>;
  const pct = ((score + 2) / 4) * 100;
  const tone = score >= 0.5 ? 'bg-bull/70' : score <= -0.5 ? 'bg-bear/70' : 'bg-gray-500';
  return (
    <span className="inline-flex items-center gap-1.5" aria-label={`score ${score} on a −2 to +2 scale`}>
      <span className="relative w-20 h-1.5 rounded bg-surface-hover overflow-hidden">
        <span className="absolute inset-y-0 left-1/2 w-px bg-gray-600" />
        <span className={`absolute inset-y-0 ${tone}`} style={score >= 0 ? { left: '50%', width: `${pct - 50}%` } : { left: `${pct}%`, width: `${50 - pct}%` }} />
      </span>
      <span className="font-mono text-2xs text-gray-400">{score > 0 ? '+' : ''}{score.toFixed(2)}</span>
    </span>
  );
}

function EvidenceRow({ e }: { e: Evidence }) {
  return (
    <div className="flex items-baseline gap-1.5 flex-wrap text-2xs text-gray-400">
      <KindTag kind={e.kind} />
      <span className="text-gray-300">{e.label}</span>
      {e.value && <span className="font-mono text-ink">{e.value}</span>}
      {e.source && e.kind === 'FACT' && <span className="text-gray-600">· {e.source}{e.asOf ? `, ${e.asOf}` : ''}</span>}
      {e.note && <span className="text-gray-600">— {e.note}</span>}
    </div>
  );
}

function DimensionBlock({ d }: { d: Dimension }) {
  return (
    <div className="rounded-lg border border-surface-border/60 p-2.5 space-y-1.5">
      <div className="flex items-center justify-between gap-2 flex-wrap">
        <span className="text-xs font-semibold text-ink">{d.name}</span>
        <span className="flex items-center gap-2">
          <ScoreBar score={d.score} />
          <span className="text-2xs text-gray-600">{Math.round(d.coverage * 100)}% of inputs</span>
        </span>
      </div>
      <ul className="space-y-0.5">
        {d.findings.map((f, i) => (
          <li key={i} className={`text-2xs ${f.startsWith('Not available') ? 'text-gray-600 italic' : 'text-gray-400'}`}>{f}</li>
        ))}
      </ul>
      {d.evidence.length > 0 && <div className="space-y-0.5 pt-1 border-t border-surface-border/40">{d.evidence.map((e, i) => <EvidenceRow key={i} e={e} />)}</div>}
    </div>
  );
}

function Section({ title, children, collapsible, defaultOpen = true }: { title: string; children: React.ReactNode; collapsible?: boolean; defaultOpen?: boolean }) {
  if (collapsible) {
    return (
      <details open={defaultOpen}>
        <summary className="text-2xs uppercase tracking-wide text-gray-500 mb-1.5 cursor-pointer">{title}</summary>
        {children}
      </details>
    );
  }
  return (
    <section>
      <h4 className="text-2xs uppercase tracking-wide text-gray-500 mb-1.5">{title}</h4>
      {children}
    </section>
  );
}

const fmtPrice = (n: number) => new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 4 }).format(n);

/** The full decision report in the fixed order: status, call, analysis, plan, data quality, sources. */
export function DecisionReport({ d, onHorizonChange }: { d: InvestmentDecision; onHorizonChange?: (h: Horizon) => void }) {
  const meta = RECOMMENDATION_META[d.recommendation];
  const grade = GRADE_META[d.dataQuality];
  const insufficient = d.recommendation === 'INSUFFICIENT_DATA';
  const plan = d.actionPlan;
  const failed = d.qualityChecks.filter(c => !c.passed);

  return (
    <div className="space-y-4 text-xs">
      <div className="flex items-center gap-2 flex-wrap">
        <span className={`text-xs font-bold px-2 py-0.5 rounded border ${TONE_CLASS[meta.tone]}`}>{d.recommendationLabel}</span>
        {!insufficient && <span className="text-2xs text-gray-400">Confidence <span className="text-ink font-semibold">{d.confidence}</span></span>}
        <span className={`text-2xs px-1.5 py-0.5 rounded border ${grade.cls}`}>Data: {grade.label}</span>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2 text-2xs">
        <div className="text-gray-500">
          {d.instrumentType === 'MUTUAL_FUND' ? 'NAV' : 'Last close'}{' '}
          <span className="font-mono text-ink">{d.price != null ? fmtPrice(d.price) : '—'}</span>
          {d.priceDate && <> as of <span className="text-gray-300">{d.priceDate}</span></>}
          {d.priceKind && <span className="text-gray-600"> · {d.priceKind === 'END_OF_DAY' ? 'end-of-day, not real-time' : d.priceKind.toLowerCase()}</span>}
          {d.priceSource && <div className="text-gray-600">{d.priceSource}</div>}
        </div>
        <div className="text-gray-500 sm:text-right">
          <label className="inline-flex items-center gap-1.5">
            Horizon
            {onHorizonChange ? (
              <select className="input-field py-0.5 text-2xs w-auto" value={d.horizon} onChange={e => onHorizonChange(e.target.value as Horizon)}>
                {HORIZONS.map(h => <option key={h.value} value={h.value}>{h.label}</option>)}
              </select>
            ) : <span className="text-ink">{d.horizonLabel}</span>}
          </label>
          {d.horizonAssumed && <div className="text-amber-300/80">Assumed — choose your horizon for a view that fits it</div>}
          <div className="text-gray-600">Generated {new Date(d.generatedAt).toLocaleString('en-IN')}</div>
        </div>
      </div>

      <p className="text-gray-300 leading-relaxed">{d.summary}</p>
      {d.holdJustification && (
        <div className="rounded-lg border border-surface-border bg-surface-hover/40 p-2.5 text-gray-300">
          <span className="text-ink font-semibold">Why hold: </span>{d.holdJustification}
        </div>
      )}

      {!insufficient && d.keyReasons.length > 0 && (
        <Section title="Key reasons">
          <ul className="space-y-1">{d.keyReasons.map((r, i) => <li key={i} className="flex gap-1.5 text-gray-300"><span className="text-bull">▸</span>{r}</li>)}</ul>
        </Section>
      )}
      {d.risks.length > 0 && (
        <Section title={insufficient ? 'Why no decision' : 'What could go wrong'}>
          <ul className="space-y-1">{d.risks.map((r, i) => <li key={i} className="flex gap-1.5 text-gray-400"><span className="text-bear">▸</span>{r}</li>)}</ul>
        </Section>
      )}

      {d.dimensions.length > 0 && (
        <Section title="Analysis">
          <div className="grid grid-cols-1 md:grid-cols-2 gap-2">{d.dimensions.map(dim => <DimensionBlock key={dim.name} d={dim} />)}</div>
        </Section>
      )}

      <Section title="Analyst report — explains the rating, cannot change it" collapsible defaultOpen={false}>
        <AnalystReportPanel d={d} />
      </Section>

      {d.dimensions.some(dim => (dim.signals?.length ?? 0) > 0) && (
        <Section title="Evidence centre — proof behind every signal" collapsible defaultOpen={false}>
          <EvidenceCentre dimensions={d.dimensions} generatedAt={d.generatedAt} />
        </Section>
      )}

      {d.scoreTrail && (
        <Section title="How the score was built" collapsible defaultOpen={false}>
          <ScoreTrailView trail={d.scoreTrail} />
        </Section>
      )}

      {d.news && (
        <Section title="News & exchange filings" collapsible defaultOpen={d.news.events.some(e => e.current && e.materiality === 'HIGH')}>
          <NewsPanel news={d.news} />
        </Section>
      )}

      {d.marketContext && (
        <Section title="Market conditions" collapsible>
          <MarketContextPanel m={d.marketContext} />
        </Section>
      )}

      {d.forecast && (
        <Section title="Scenarios — historical ranges, not targets" collapsible defaultOpen={false}>
          <ForecastPanel f={d.forecast} unit={d.instrumentType === 'MUTUAL_FUND' ? 'NAV' : 'price'} />
        </Section>
      )}

      {plan && (
        <Section title="Action plan">
          <dl className="grid grid-cols-[max-content_1fr] gap-x-3 gap-y-1 text-gray-400">
            {plan.entry && <><dt className="text-gray-500">Entry</dt><dd>{plan.entry}</dd></>}
            {plan.exit && <><dt className="text-gray-500">Exit</dt><dd>{plan.exit}</dd></>}
            {plan.positionSizing && <><dt className="text-gray-500">Sizing</dt><dd>{plan.positionSizing}</dd></>}
            {plan.stopLoss && <><dt className="text-gray-500">Stop-loss</dt><dd>{plan.stopLoss}</dd></>}
            {plan.taxAndCost && <><dt className="text-gray-500">Tax &amp; cost</dt><dd>{plan.taxAndCost}</dd></>}
          </dl>
          {plan.reconsiderIf && plan.reconsiderIf.length > 0 && (
            <div className="mt-2">
              <div className="text-2xs text-gray-500 mb-0.5">Reconsider if</div>
              <ul className="list-disc pl-4 space-y-0.5 text-gray-400">{plan.reconsiderIf.map((r, i) => <li key={i}>{r}</li>)}</ul>
            </div>
          )}
        </Section>
      )}

      {d.alternative && <Section title="Alternative"><p className="text-gray-300">{d.alternative}</p></Section>}

      <Section title="Data quality">
        <div className="space-y-1">
          {d.qualityChecks.map((c, i) => (
            <div key={i} className="flex items-start gap-1.5 text-2xs">
              {c.passed ? <CheckCircle2 size={16} className="text-bull/80 shrink-0 mt-px" />
                : c.critical ? <XCircle size={16} className="text-bear shrink-0 mt-px" />
                : <AlertTriangle size={16} className="text-neutral shrink-0 mt-px" />}
              <span className={c.passed ? 'text-gray-500' : 'text-gray-300'}>
                <span className="font-medium">{c.name}</span>{c.critical && !c.passed ? ' (blocks the decision)' : ''} — {c.detail}
              </span>
            </div>
          ))}
        </div>
        {d.concentration && (
          <div className="mt-2 text-2xs text-gray-500">
            Concentration caps measured on: <span className={d.concentration.warnings.length ? 'text-amber-300/80' : 'text-gray-300'}>{CONCENTRATION_LABEL[d.concentration.basis]}</span>
            {d.concentration.disclosures.filter(x => x.status === 'USED' && x.asOf).length > 0 && (
              <> · fund disclosures of {[...new Set(d.concentration.disclosures.filter(x => x.status === 'USED').map(x => x.asOf))].join(', ')}</>
            )}
          </div>
        )}
        {d.dataGaps.length > failed.length && (
          <details className="mt-2">
            <summary className="text-2xs text-gray-500 cursor-pointer">Data not available to the model ({d.dataGaps.length})</summary>
            <ul className="mt-1 space-y-0.5 text-2xs text-gray-600">{d.dataGaps.map((g, i) => <li key={i}>{g}</li>)}</ul>
          </details>
        )}
      </Section>

      {d.sources.length > 0 && (
        <Section title="Sources">
          <ul className="space-y-1 text-2xs">
            {d.sources.map((s, i) => (
              <li key={i} className="text-gray-400">
                {s.url ? <a href={s.url} target="_blank" rel="noopener noreferrer" className="text-brand hover:underline inline-flex items-center gap-0.5">{s.name}<ExternalLink size={16} /></a> : s.name}
                {s.asOf && <span className="text-gray-600"> · as of {s.asOf}</span>}
                {s.role && <span className="text-gray-600"> · {s.role}</span>}
              </li>
            ))}
          </ul>
        </Section>
      )}

      {d.assumptions.length > 0 && (
        <Section title="Assumptions">
          <div className="space-y-0.5">{d.assumptions.map((a, i) => <EvidenceRow key={i} e={a} />)}</div>
        </Section>
      )}

      {d.methodology && <p className="text-2xs text-gray-600">{d.methodology}</p>}
      <p className="text-2xs text-gray-600">{d.disclaimer} <span className="font-mono">{d.engineVersion}</span></p>
    </div>
  );
}
