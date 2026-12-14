import { useCallback, useEffect, useRef, useState } from 'react';
import { Inbox, Lock, RefreshCw, RotateCw, Settings2 } from 'lucide-react';
import { GmailConnect } from '../components/GmailConnect';
import { PageHeader } from '../components/shared/PageHeader';
import type { SyncTabId } from '../components/GmailConnect';
import { ReviewQueueBody, WaitingRetryBody } from '../components/ReviewQueue';
import { LockedStatementsPanel } from '../components/sync/LockedStatementsPanel';
import { SyncTabs } from '../components/sync/SyncTabs';
import type { TabDef } from '../components/sync/SyncTabs';
import { SyncSummary } from '../components/sync/SyncSummary';
import {
  ContractNoteDebugSection, ExcludedSendersSection, LearnedWordingsSection, ReconciliationReportSection,
  SavedPasswordsSection, SendersReadSection,
} from '../components/sync/SettingsPanels';
import { useReviewQueue } from '../components/sync/useReviewQueue';
import { usePendingPdfs } from '../components/sync/usePendingPdfs';

export function DataSyncPage() {
  const review = useReviewQueue();
  const pdfs = usePendingPdfs();
  const [tab, setTab] = useState<SyncTabId>('review');
  const [refreshKey, setRefreshKey] = useState(0);
  const picked = useRef(false);

  const { reload: reloadReview } = review;
  const { reload: reloadPdfs } = pdfs;
  const refreshAll = useCallback(() => {
    void reloadReview();
    void reloadPdfs();
    setRefreshKey(k => k + 1);
  }, [reloadReview, reloadPdfs]);

  const reviewCount = review.view.totals.toReviewItems;
  const waitingCount = review.view.totals.waitingItems;
  const lockedCount = pdfs.items.length;
  const ready = !review.loading && !pdfs.loading;

  // Land on the first tab that has something in it, once, unless the user already chose one.
  useEffect(() => {
    if (!ready || picked.current) return;
    picked.current = true;
    if (reviewCount > 0) return;
    if (lockedCount > 0) setTab('locked');
    else if (waitingCount > 0) setTab('waiting');
  }, [ready, reviewCount, lockedCount, waitingCount]);

  const choose = (id: SyncTabId) => { picked.current = true; setTab(id); };

  const tabs: TabDef<SyncTabId>[] = [
    { id: 'review', label: 'To review', Icon: Inbox, count: ready ? reviewCount : undefined, attention: true },
    { id: 'locked', label: 'Locked statements', Icon: Lock, count: ready ? lockedCount : undefined, attention: true },
    { id: 'waiting', label: 'Waiting / auto-retry', Icon: RotateCw, count: ready ? waitingCount : undefined },
    { id: 'settings', label: 'Settings & diagnostics', Icon: Settings2 },
  ];

  return (
    <div className="space-y-4">
      <PageHeader art="sync" Icon={RefreshCw} title="Data Sync" subtitle="Import trades, FDs, SIPs and statements from your bank and broker emails" />

      <GmailConnect onSynced={refreshAll} onOpenTab={choose}
                    attention={ready ? { review: reviewCount, locked: lockedCount, waiting: waitingCount } : undefined} />

      <div className="card">
        <SyncTabs tabs={tabs} active={tab} onChange={choose} label="Data sync sections">
          {tab === 'review' && <ReviewQueueBody ctl={review} />}
          {tab === 'locked' && <LockedStatementsPanel ctl={pdfs} onChanged={refreshAll} />}
          {tab === 'waiting' && <WaitingRetryBody ctl={review} />}
          {tab === 'settings' && (
            <div className="space-y-2.5">
              <SyncSummary pendingReview={reviewCount} refreshKey={refreshKey} />
              <SavedPasswordsSection />
              <SendersReadSection />
              <LearnedWordingsSection />
              <ExcludedSendersSection />
              <ReconciliationReportSection />
              <ContractNoteDebugSection />
            </div>
          )}
        </SyncTabs>
      </div>
    </div>
  );
}
