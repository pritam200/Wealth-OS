import { useEffect, useMemo, useRef, useState } from 'react';
import { ChevronDown, ChevronRight, Inbox, Loader, RotateCw, Search, X } from 'lucide-react';
import { gmailApi } from '../../api/gmail';
import { LoadFailure } from '../shared/LoadFailure';
import { errorText } from '../../utils/dates';
import { ReviewItemCard } from './ReviewItemCard';
import { REVIEW_GROUP_META, DEFAULT_FILTERS } from './reviewGrouping';
import type { ReviewBucket, ReviewGroup, ReviewSort } from './reviewGrouping';
import type { ReviewQueueController } from './useReviewQueue';

const PAGE = 15;
const AUTO_OPEN_CLUSTERS = 12;

const GROUP_TONE: Record<string, string> = {
  bear: 'tone-bear',
  neutral: 'tone-amber',
  info: 'tone-blue',
  muted: 'tone-muted',
};

const SORTS: { value: ReviewSort; label: string }[] = [
  { value: 'AMOUNT_DESC', label: 'Amount: high to low' },
  { value: 'AMOUNT_ASC', label: 'Amount: low to high' },
  { value: 'DATE_DESC', label: 'Date: newest first' },
  { value: 'DATE_ASC', label: 'Date: oldest first' },
];

const n = (value: number) => <span className="font-mono tabular-nums">{value}</span>;

function GroupSection({ bucket, open, onToggle, selected, onSelect, ctl }: {
  bucket: ReviewBucket;
  open: boolean;
  onToggle: () => void;
  selected: Set<number>;
  onSelect: (ids: number[], on: boolean) => void;
  ctl: ReviewQueueController;
}) {
  const meta = REVIEW_GROUP_META[bucket.group];
  const [shown, setShown] = useState(PAGE);
  const checkRef = useRef<HTMLInputElement>(null);
  const leadIds = useMemo(() => bucket.clusters.map(c => c.lead.id), [bucket]);
  const picked = leadIds.filter(id => selected.has(id)).length;
  const bodyId = `review-group-${bucket.group}`;

  useEffect(() => {
    if (checkRef.current) checkRef.current.indeterminate = picked > 0 && picked < leadIds.length;
  }, [picked, leadIds.length]);

  const visible = bucket.clusters.slice(0, shown);

  return (
    <section aria-label={meta.title} className={`rounded-xl border border-surface-border border-l-4 border-l-tone overflow-hidden bg-surface-card ${GROUP_TONE[meta.tone]}`}>
      <div className="flex items-start gap-2.5 p-3 bg-tone-soft">
        <input ref={checkRef} type="checkbox" checked={picked > 0 && picked === leadIds.length}
               onChange={e => onSelect(leadIds, e.target.checked)}
               aria-label={`Select all in ${meta.title}`} className="mt-1 h-4 w-4 shrink-0 cursor-pointer accent-brand" />
        <button onClick={onToggle} aria-expanded={open} aria-controls={bodyId}
                className="flex-1 min-w-0 text-left rounded-lg focus-visible:outline focus-visible:outline-2 focus-visible:outline-brand">
          <span className="flex items-center gap-2 flex-wrap">
            {open ? <ChevronDown size={16} className="text-gray-500" /> : <ChevronRight size={16} className="text-gray-500" />}
            <span className="text-sm font-semibold text-ink">{meta.title}</span>
            <span className="badge-tone">{n(bucket.itemCount)} {bucket.itemCount === 1 ? 'item' : 'items'}</span>
            {bucket.clusters.length < bucket.itemCount && (
              <span className="text-2xs text-gray-500">{n(bucket.clusters.length)} {bucket.clusters.length === 1 ? 'kind' : 'kinds'}</span>
            )}
          </span>
          <span className="block text-2xs text-gray-500 mt-1 pl-[22px]">{meta.description}</span>
        </button>
      </div>
      {open && (
        <div id={bodyId} className="px-3 pb-3 pt-2 space-y-2">
          {visible.map(c => (
            <ReviewItemCard key={c.key} item={c.lead} similar={c.items.length - 1}
                            selected={selected.has(c.lead.id)}
                            onToggleSelect={() => onSelect([c.lead.id], !selected.has(c.lead.id))}
                            onResolved={ctl.resolved} onUndoLearned={ctl.forgetLearned} />
          ))}
          {bucket.clusters.length > shown && (
            <button onClick={() => setShown(s => s + PAGE)} className="btn-ghost text-2xs w-full justify-center">
              Show {Math.min(PAGE, bucket.clusters.length - shown)} more of {bucket.clusters.length - shown} remaining
            </button>
          )}
        </div>
      )}
    </section>
  );
}

function BulkBar({ ctl, ids, covered, onClear }: {
  ctl: ReviewQueueController; ids: number[]; covered: number; onClear: () => void;
}) {
  const count = ids.length;
  const [remember, setRemember] = useState(true);
  const [confirming, setConfirming] = useState(false);
  const { bulk } = ctl;
  const pct = bulk.total > 0 ? Math.round((bulk.done / bulk.total) * 100) : 0;

  if (bulk.running || (bulk.total > 0 && bulk.failures.length > 0)) {
    return (
      <div role="status" className="rounded-xl border border-surface-border bg-surface-card p-3 sticky top-2 z-sticky shadow-card">
        {bulk.running ? (
          <>
            <div className="flex items-center gap-2 text-xs text-ink">
              <Loader size={16} className="animate-spin text-brand-light" />
              Marking {n(bulk.done)} of {n(bulk.total)} as not a transaction…
            </div>
            <div className="meter mt-2" aria-hidden><div className="meter-fill-brand" style={{ width: `${pct}%` }} /></div>
          </>
        ) : (
          <>
            <p className="text-xs text-bear font-medium">
              {n(bulk.failures.length)} of {n(bulk.total)} could not be saved. The rest were done.
            </p>
            <ul className="mt-1 text-2xs text-gray-500 list-disc pl-4">
              {bulk.failures.slice(0, 5).map(f => <li key={f.id}>Item {f.id}: {f.message}</li>)}
            </ul>
            <button onClick={ctl.clearBulk} className="btn-ghost text-2xs mt-1.5 px-2 py-1">Dismiss</button>
          </>
        )}
      </div>
    );
  }

  if (count === 0) return null;

  return (
    <div className="rounded-xl border border-brand/40 bg-surface-card p-3 sticky top-2 z-sticky shadow-card space-y-2">
      <div className="flex items-center gap-2 flex-wrap">
        <span className="text-xs text-ink font-medium">
          {n(count)} selected{covered > count && <span className="text-gray-500 font-normal"> (covers {n(covered)} emails)</span>}
        </span>
        <span className="flex-1" />
        {confirming ? (
          <>
            <span className="text-2xs text-gray-400">Mark {count} as not a transaction?</span>
            <button className="btn-primary text-2xs px-3 py-1.5"
                    onClick={() => { setConfirming(false); onClear(); void ctl.rejectMany(ids, remember); }}>
              Yes, mark them
            </button>
            <button className="btn-ghost text-2xs px-2 py-1" onClick={() => setConfirming(false)}>Cancel</button>
          </>
        ) : (
          <>
            <button className="btn-secondary text-2xs px-3 py-1.5 text-bear" onClick={() => setConfirming(true)}>
              Not a transaction ({count})
            </button>
            <button className="btn-ghost text-2xs px-2 py-1" onClick={onClear}>Clear</button>
          </>
        )}
      </div>
      <label className="flex items-start gap-1.5 text-2xs text-gray-500 cursor-pointer select-none">
        <input type="checkbox" checked={remember} onChange={e => setRemember(e.target.checked)} className="mt-0.5 accent-brand" />
        Also apply to the other emails like these, and future ones from the same senders
      </label>
    </div>
  );
}

/**
 * The grouped review list. `variant="waiting"` shows the items parked for automatic retry;
 * `variant="review"` shows everything that needs a person.
 */
export function ReviewListPanel({ ctl, variant }: { ctl: ReviewQueueController; variant: 'review' | 'waiting' }) {
  const { view, filters, setFilters, loading, failed } = ctl;
  const buckets = variant === 'review' ? view.toReview : view.waiting;
  const total = variant === 'review' ? view.totals.toReviewItems : view.totals.waitingItems;
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [openState, setOpenState] = useState<Partial<Record<ReviewGroup, boolean>>>({});
  const [retry, setRetry] = useState<{ busy: boolean; message: string }>({ busy: false, message: '' });

  const filtering = filters.search.trim() !== '' || filters.kind !== '' || filters.sender !== '';
  const clusterTotal = buckets.reduce((s, b) => s + b.clusters.length, 0);

  const live = useMemo(() => {
    const ids = new Set<number>();
    const covered = new Map<number, number>();
    for (const b of buckets) for (const c of b.clusters) { ids.add(c.lead.id); covered.set(c.lead.id, c.items.length); }
    return { ids, covered };
  }, [buckets]);

  // A decided item disappears from the list; drop it from the selection too.
  const effective = useMemo(() => new Set([...selected].filter(id => live.ids.has(id))), [selected, live]);
  const coveredCount = [...effective].reduce((s, id) => s + (live.covered.get(id) ?? 1), 0);

  const select = (ids: number[], on: boolean) => setSelected(prev => {
    const next = new Set(prev);
    for (const id of ids) { if (on) next.add(id); else next.delete(id); }
    return next;
  });

  const isOpen = (b: ReviewBucket, idx: number) =>
    openState[b.group] ?? (filtering || variant === 'waiting' || clusterTotal <= AUTO_OPEN_CLUSTERS || idx === 0);

  const retryNow = async () => {
    setRetry({ busy: true, message: '' });
    try {
      const { data } = await gmailApi.retryFailed();
      setRetry({ busy: false, message: data.error ?? `Retry finished — ${data.imported} imported, ${data.failed} still failing.` });
      await ctl.reload();
    } catch (e) {
      setRetry({ busy: false, message: errorText(e, 'Could not start the retry.') });
    }
  };

  if (loading) {
    return (
      <div className="space-y-2" aria-busy="true" aria-label="Loading review queue">
        {[0, 1, 2].map(i => <div key={i} className="card animate-pulse h-20 bg-surface-hover" />)}
      </div>
    );
  }
  if (failed) return <LoadFailure what="the review queue" onRetry={() => void ctl.reload()} />;

  if (total === 0) {
    return variant === 'review' ? (
      <div className="text-center py-10">
        <Inbox size={24} className="mx-auto text-bull mb-2" />
        <p className="text-sm text-ink font-medium">You're all caught up</p>
        <p className="text-xs text-gray-500 mt-1 max-w-md mx-auto">
          Emails whose financial content can't be read confidently land here instead of being dropped silently.
        </p>
      </div>
    ) : (
      <div className="text-center py-10">
        <RotateCw size={24} className="mx-auto text-gray-600 mb-2" />
        <p className="text-sm text-ink font-medium">Nothing is waiting to retry</p>
        <p className="text-xs text-gray-500 mt-1">Items that fail for a temporary reason will appear here and are retried on every sync.</p>
      </div>
    );
  }

  return (
    <div className="space-y-3">
      {variant === 'review' ? (
        <p className="text-2xs text-gray-500">
          Nothing here has been saved yet. Accepting an item imports it; the duplicate check still applies, so it can't
          double-book something already captured elsewhere. Your answer is applied to the others like it, so each kind of
          question is asked once.
        </p>
      ) : (
        <div className="flex items-start justify-between gap-3 flex-wrap rounded-xl border border-surface-border bg-surface-hover/40 p-3">
          <p className="text-2xs text-gray-400 flex-1 min-w-[16rem]">
            These could not be read or saved for a temporary reason, such as the reader being unavailable. They are retried
            automatically on the next sync, so there is nothing you need to do. You can still decide one yourself below.
          </p>
          <button onClick={retryNow} disabled={retry.busy} className="btn-secondary text-xs">
            {retry.busy ? <Loader size={16} className="animate-spin" /> : <RotateCw size={16} />} Retry now
          </button>
          {retry.message && <p role="status" className="basis-full text-2xs text-gray-400">{retry.message}</p>}
        </div>
      )}

      {ctl.notice && <p role="status" className="text-2xs text-bull">{ctl.notice}</p>}

      {variant === 'review' && (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-2">
          <label className="relative sm:col-span-2 lg:col-span-1">
            <span className="sr-only">Search the review queue</span>
            <Search size={16} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-gray-500" />
            <input type="search" value={filters.search} onChange={e => setFilters({ ...filters, search: e.target.value })}
                   placeholder="Search subject, sender, reason…" className="input-field text-xs pl-8" />
          </label>
          <label>
            <span className="sr-only">Filter by kind</span>
            <select value={filters.kind} onChange={e => setFilters({ ...filters, kind: e.target.value })} className="input-field text-xs">
              <option value="">All kinds</option>
              {view.kindOptions.map(o => <option key={o.value} value={o.value}>{o.label} ({o.count})</option>)}
            </select>
          </label>
          <label>
            <span className="sr-only">Filter by sender</span>
            <select value={filters.sender} onChange={e => setFilters({ ...filters, sender: e.target.value })} className="input-field text-xs">
              <option value="">All senders</option>
              {view.senderOptions.map(o => <option key={o.value} value={o.value}>{o.label} ({o.count})</option>)}
            </select>
          </label>
          <label>
            <span className="sr-only">Sort</span>
            <select value={filters.sort} onChange={e => setFilters({ ...filters, sort: e.target.value as ReviewSort })} className="input-field text-xs">
              {SORTS.map(s => <option key={s.value} value={s.value}>{s.label}</option>)}
            </select>
          </label>
        </div>
      )}

      <BulkBar ctl={ctl} ids={[...effective]} covered={coveredCount} onClear={() => setSelected(new Set())} />

      {buckets.length === 0 ? (
        <div className="text-center py-8">
          <p className="text-sm text-ink">No items match your filters</p>
          <button onClick={() => setFilters(DEFAULT_FILTERS)} className="btn-ghost text-xs mt-2">
            <X size={16} /> Clear filters
          </button>
        </div>
      ) : (
        <div className="space-y-3">
          {buckets.map((b, idx) => (
            <GroupSection key={b.group} bucket={b} open={isOpen(b, idx)}
                          onToggle={() => setOpenState(s => ({ ...s, [b.group]: !isOpen(b, idx) }))}
                          selected={effective} onSelect={select} ctl={ctl} />
          ))}
        </div>
      )}
    </div>
  );
}
