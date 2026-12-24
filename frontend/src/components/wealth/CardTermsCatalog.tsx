import { useState } from 'react';
import {
  BookOpenCheck, ChevronDown, ChevronUp, ExternalLink, History, Coins, Trophy, Armchair, MousePointerClick, Gift, Receipt,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import type { CardResponse } from '../../api/card';
import { rewardsApi } from '../../api/rewards';
import type { CardCatalog, CatalogBucket, CatalogChange, CatalogRow, CatalogStatus } from '../../api/rewards';
import { useCachedQuery } from '../../data/useCachedQuery';
import { CardThumb } from './CardFace';

const STATUS: Record<CatalogStatus, { label: string; pill: string }> = {
  VERIFIED: { label: 'Verified', pill: 'pill-bull' },
  PARTIAL: { label: 'Partly confirmed', pill: 'pill-neutral' },
  PENDING_VERIFICATION: { label: 'Pending verification', pill: 'pill-muted' },
  NOT_FOUND: { label: 'Not on official source', pill: 'pill-bear' },
  DISCONTINUED: { label: 'Discontinued', pill: 'pill-muted' },
};

const BUCKET_LOOK: Record<string, { Icon: LucideIcon; tone: string }> = {
  EARN_RULES: { Icon: Coins, tone: 'tone-green' },
  MILESTONES_WAIVERS: { Icon: Trophy, tone: 'tone-amber' },
  ACCESS_PERKS: { Icon: Armchair, tone: 'tone-sky' },
  ACTION_TRIGGERED_PERKS: { Icon: MousePointerClick, tone: 'tone-violet' },
  REDEMPTION_ROUTES: { Icon: Gift, tone: 'tone-teal' },
  FRICTION_COSTS: { Icon: Receipt, tone: 'tone-rose' },
};

const CYCLE: Record<string, string> = {
  CALENDAR_MONTH: 'Calendar month', STATEMENT_CYCLE: 'Statement cycle', CALENDAR_QUARTER: 'Calendar quarter',
  OFFSET_QUARTER: 'Spends quarter', CARD_YEAR: 'Card year', DAYS_FROM_ISSUE: 'From card issue',
  PER_TRANSACTION: 'Per transaction', TRANSACTION: 'Per transaction',
};

const CHANGE_KIND: Record<string, string> = {
  ISSUER_CHANGE: 'Issuer change', SOURCE_CONFLICT: 'Sources disagree', ADDED: 'Added', CHANGED: 'Changed',
  REMOVED: 'Removed', DISCONTINUED: 'Discontinued',
};

const fmtDate = (d: string | null) =>
  d == null ? null : new Date(`${d}T00:00:00`).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });

const host = (url: string) => { try { return new URL(url).hostname.replace(/^www\./, ''); } catch { return 'source'; } };

/**
 * Every stored term of one card in the six buckets a benefits review works through: earn rules,
 * milestones and waivers, access perks, perks that need an action, redemption routes, and fees. Each row
 * shows its source, when it was checked and whether it is verified; only verified rows feed the numbers
 * elsewhere on this page.
 */
export function CardTermsCatalog({ cards }: { cards: CardResponse[] }) {
  const [cardId, setCardId] = useState<number | null>(null);
  const selected = cardId ?? cards[0]?.id ?? null;
  const q = useCachedQuery<CardCatalog>(selected == null ? null : `/api/cards/rewards/cards/${selected}/catalog`,
    () => rewardsApi.cardCatalog(selected as number).then(r => r.data), { keepPrevious: true });
  const data = q.data;

  if (cards.length === 0) return null;
  return (
    <div className="card">
      <div className="flex items-center justify-between gap-3 flex-wrap mb-3">
        <h3 className="section-title mb-0">
          <span className="icon-badge icon-badge-sm" aria-hidden><BookOpenCheck size={16} /></span> Card terms, checked
        </h3>
      </div>
      {cards.length > 1 && (
        <div role="radiogroup" aria-label="Card" className="flex gap-2 overflow-x-auto scrollbar-none pb-1 mb-3">
          {cards.map(c => {
            const on = c.id === selected;
            return (
              <button key={c.id} type="button" role="radio" aria-checked={on} onClick={() => setCardId(c.id)}
                className={`flex items-center gap-2.5 shrink-0 rounded-xl border px-2.5 py-2 text-left transition-colors ${
                  on ? 'border-brand/50 bg-brand/10 ring-1 ring-brand/20' : 'border-surface-border bg-surface-card hover:border-brand/30'}`}>
                <CardThumb name={c.name} issuer={c.issuer} network={c.network} />
                <span className="min-w-0">
                  <span className={`block text-xs font-semibold truncate ${on ? 'text-ink' : 'text-gray-300'}`}>{c.name}</span>
                  <span className="block text-2xs text-gray-500">{c.issuer}{c.lastFour ? ` ·· ${c.lastFour}` : ''}</span>
                </span>
              </button>
            );
          })}
        </div>
      )}
      {!data && q.error == null && <p className="text-2xs text-gray-500">Loading this card's terms…</p>}
      {q.error != null && !data && <p className="text-2xs text-bear" role="alert">Could not load this card's terms.</p>}
      {data && (
        <>
          <p className="text-2xs text-gray-500 mb-3">
            {data.programName ? <>Terms for <span className="text-gray-300">{data.programName}</span>. </> : null}
            {data.notes.join(' ')}
          </p>
          <div className="space-y-2">
            {data.buckets.map(b => <Bucket key={b.bucket} b={b} />)}
          </div>
          <Changelog changes={data.changelog} />
        </>
      )}
    </div>
  );
}

function Bucket({ b }: { b: CatalogBucket }) {
  const [open, setOpen] = useState(b.bucket === 'ACTION_TRIGGERED_PERKS' || b.bucket === 'MILESTONES_WAIVERS');
  const { Icon, tone } = BUCKET_LOOK[b.bucket] ?? BUCKET_LOOK.EARN_RULES;
  return (
    <section className="tint-surface">
      <button type="button" onClick={() => setOpen(o => !o)} aria-expanded={open}
              className="w-full flex items-center justify-between gap-2 px-3 py-2.5 text-left">
        <span className="flex items-center gap-2.5 min-w-0">
          <span className={`icon-badge ${tone}`} aria-hidden><Icon size={16} /></span>
          <span className="text-sm text-ink font-semibold">{b.label}</span>
        </span>
        <span className="flex items-center gap-2 text-2xs text-gray-500">
          {b.rows.length === 0
            ? <span>Nothing stored</span>
            : <span className="font-mono tabular-nums">{b.verified} verified{b.notVerified > 0 ? ` · ${b.notVerified} not` : ''}</span>}
          {open ? <ChevronUp size={16} aria-hidden /> : <ChevronDown size={16} aria-hidden />}
        </span>
      </button>
      {open && (
        <div className="px-3 pb-3">
          {b.rows.length === 0
            ? <p className="text-2xs text-gray-600">No terms of this kind are stored for this card. Nothing is assumed in their place.</p>
            : <ul className="divide-y divide-surface-border">{b.rows.map(r => <Row key={`${r.origin}-${r.key}`} r={r} />)}</ul>}
        </div>
      )}
    </section>
  );
}

function Row({ r }: { r: CatalogRow }) {
  const [more, setMore] = useState(false);
  const s = STATUS[r.status] ?? STATUS.PENDING_VERIFICATION;
  const cycle = r.cycle ? CYCLE[r.cycle] ?? r.cycle : null;
  const from = fmtDate(r.effectiveFrom);
  const to = fmtDate(r.effectiveTo);
  return (
    <li className="py-2">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-2xs text-gray-200 font-medium">{r.title}</p>
          {r.detail && <p className="text-2xs text-gray-400 mt-0.5">{r.detail}</p>}
        </div>
        <span className={`${s.pill} shrink-0`}>{s.label}</span>
      </div>
      <div className="flex items-center gap-x-3 gap-y-0.5 flex-wrap mt-1 text-2xs text-gray-600">
        {cycle && <span>{cycle}</span>}
        {(from || to) && <span>{from ? `From ${from}` : ''}{from && to ? ' ' : ''}{to ? `until ${to}` : ''}</span>}
        {r.verifiedOn && <span>Checked {fmtDate(r.verifiedOn)}</span>}
        {r.origin === 'PIPELINE' && <span>Read by the benefits refresh</span>}
        {r.sourceUrl && (
          <a href={r.sourceUrl} target="_blank" rel="noopener noreferrer"
             className="inline-flex items-center gap-0.5 text-brand-light hover:underline">
            {host(r.sourceUrl)} <ExternalLink size={16} aria-hidden />
          </a>
        )}
        {r.notes && (
          <button type="button" className="text-brand-light" onClick={() => setMore(m => !m)} aria-expanded={more}>
            {more ? 'Hide conditions' : 'Conditions'}
          </button>
        )}
      </div>
      {more && r.notes && <p className="text-2xs text-gray-500 mt-1">{r.notes}</p>}
    </li>
  );
}

function Changelog({ changes }: { changes: CatalogChange[] }) {
  const [all, setAll] = useState(false);
  if (changes.length === 0) return null;
  const shown = all ? changes : changes.slice(0, 5);
  return (
    <div className="mt-4">
      <h4 className="stat-label flex items-center gap-1.5 mb-1.5"><History size={16} aria-hidden /> What changed</h4>
      <ul className="space-y-1.5">
        {shown.map((c, i) => (
          <li key={`${c.date}-${c.title}-${i}`} className="text-2xs">
            <span className="font-mono tabular-nums text-gray-500 mr-2">{fmtDate(c.date) ?? '—'}</span>
            <span className={c.kind === 'SOURCE_CONFLICT' ? 'pill-neutral' : 'pill-muted'}>{CHANGE_KIND[c.kind] ?? c.kind}</span>
            <span className="text-gray-200 ml-2">{c.title}</span>
            {c.detail && c.kind !== 'CHANGED' && <p className="text-gray-500 mt-0.5">{c.detail}</p>}
            {c.sourceUrl && (
              <a href={c.sourceUrl} target="_blank" rel="noopener noreferrer"
                 className="inline-flex items-center gap-0.5 text-brand-light hover:underline mt-0.5">
                {host(c.sourceUrl)} <ExternalLink size={16} aria-hidden />
              </a>
            )}
          </li>
        ))}
      </ul>
      {changes.length > 5 && (
        <button type="button" className="text-2xs text-brand-light mt-1.5" onClick={() => setAll(a => !a)}>
          {all ? 'Show fewer' : `Show all ${changes.length}`}
        </button>
      )}
    </div>
  );
}
