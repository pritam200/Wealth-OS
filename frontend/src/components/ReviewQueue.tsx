import { AlertCircle, Inbox } from 'lucide-react';
import { PageHeader } from './shared/PageHeader';
import { RememberedDecisions } from './sync/RememberedDecisions';
import { ReviewListPanel } from './sync/ReviewListPanel';
import { useReviewQueue } from './sync/useReviewQueue';
import type { ReviewQueueController } from './sync/useReviewQueue';

/** The “To review” tab body: items that need a person, grouped by why, plus remembered decisions. */
export function ReviewQueueBody({ ctl }: { ctl: ReviewQueueController }) {
  return (
    <>
      <ReviewListPanel ctl={ctl} variant="review" />
      <RememberedDecisions rules={ctl.rules} learned={ctl.learned} onForget={id => void ctl.forget(id)}
                           onForgetLearned={(type, id) => void ctl.forgetLearned(type, id)} />
    </>
  );
}

/** The “Waiting / auto-retry” tab body: items parked until the next sync retries them. */
export function WaitingRetryBody({ ctl }: { ctl: ReviewQueueController }) {
  return <ReviewListPanel ctl={ctl} variant="waiting" />;
}

/**
 * Human review for emails the classifier wasn't confident enough to import.
 *
 * These have not been written anywhere yet — accepting one imports it through the normal
 * fingerprint-gated path, so it can't double-book something already captured another way.
 * Used on its own (its own page) and, via the bodies above, inside the Data Sync tabs.
 */
export function ReviewQueue() {
  const ctl = useReviewQueue();
  const { totals } = ctl.view;
  const waiting = totals.waitingItems;

  return (
    <div className="space-y-4">
      <PageHeader art="review" Icon={AlertCircle} title="Needs Review"
        subtitle="Emails that were not clear enough to import on their own. Nothing here is saved until you approve it." />
      <div className="card card-accent">
        <div className="flex items-start justify-between mb-3 flex-wrap gap-2">
          <h3 className="section-title mb-0 tone-amber"><span className="icon-badge icon-badge-sm" aria-hidden><Inbox size={16} /></span> Waiting for you</h3>
          {totals.items > 0 && (
            <span className="pill-neutral">
              <span className="font-mono tabular-nums">{totals.toReviewItems}</span> to review
              {waiting > 0 && <> · <span className="font-mono tabular-nums">{waiting}</span> waiting to retry</>}
            </span>
          )}
        </div>
        <ReviewQueueBody ctl={ctl} />
      </div>
      {waiting > 0 && (
        <div className="card">
          <h3 className="section-title">Waiting to retry</h3>
          <WaitingRetryBody ctl={ctl} />
        </div>
      )}
    </div>
  );
}
