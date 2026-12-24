import { useCallback, useEffect, useMemo, useState } from 'react';
import { learningApi, reviewApi } from '../../api/review';
import type { EmailReviewItem, LearnedRule, ReviewRule } from '../../api/review';
import { errorText } from '../../utils/dates';
import { buildReviewView, DEFAULT_FILTERS } from './reviewGrouping';
import type { ReviewFilters } from './reviewGrouping';

export interface BulkState {
  running: boolean;
  done: number;
  total: number;
  failures: { id: number; message: string }[];
}

const IDLE_BULK: BulkState = { running: false, done: 0, total: 0, failures: [] };

/** Loads the review queue once and shares it between the “To review” and “Waiting” tabs. */
export function useReviewQueue() {
  const [items, setItems] = useState<EmailReviewItem[]>([]);
  const [kinds, setKinds] = useState<Record<string, string>>({});
  const [rules, setRules] = useState<ReviewRule[]>([]);
  const [learned, setLearned] = useState<LearnedRule[]>([]);
  const [notice, setNotice] = useState('');
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [filters, setFilters] = useState<ReviewFilters>(DEFAULT_FILTERS);
  const [bulk, setBulk] = useState<BulkState>(IDLE_BULK);

  // Only the first load blanks the screen; later refreshes keep the list (and the user's place) in view.
  const load = useCallback(() => {
    setFailed(false);
    return Promise.all([reviewApi.list(), reviewApi.kinds().catch(() => null), reviewApi.rules().catch(() => null),
      learningApi.rules().catch(() => null)])
      .then(([list, k, r, l]) => {
        setItems(list.data);
        setKinds(k?.data ?? {});
        setRules(r?.data ?? []);
        setLearned(l?.data ?? []);
      })
      .catch(() => setFailed(true))
      .finally(() => setLoading(false));
  }, []);

  useEffect(() => { load(); }, [load]);

  const view = useMemo(() => buildReviewView(items, kinds, filters), [items, kinds, filters]);

  const resolved = useCallback((also: number) => {
    setNotice(also > 0 ? `Also decided ${also} more like it.` : '');
    return load();
  }, [load]);

  const forget = useCallback((id: number) =>
    reviewApi.forgetRule(id).then(load).catch(() => setNotice('Could not forget that decision.')), [load]);

  const forgetLearned = useCallback((type: string, id: number) =>
    learningApi.forget(type, id).then(load).catch(() => setNotice('Could not forget that.')), [load]);

  /**
   * Marks each given item “Not a transaction”, one request at a time. The API has no bulk
   * endpoint, so this walks the list and reports progress and any item that failed.
   */
  const rejectMany = useCallback(async (ids: number[], rememberForSimilar: boolean) => {
    if (ids.length === 0) return;
    const failures: BulkState['failures'] = [];
    setNotice('');
    setBulk({ running: true, done: 0, total: ids.length, failures });
    let ok = 0;
    for (const [n, id] of ids.entries()) {
      try {
        await reviewApi.decide(id, { decision: 'REJECT', rememberForSimilar });
        ok += 1;
      } catch (e) {
        failures.push({ id, message: errorText(e, 'Could not save that decision.') });
      }
      setBulk({ running: true, done: n + 1, total: ids.length, failures: [...failures] });
    }
    setBulk({ running: false, done: ids.length, total: ids.length, failures });
    setNotice(ok > 0 ? `Marked ${ok} as not a transaction.` : '');
    await load();
  }, [load]);

  const clearBulk = useCallback(() => setBulk(IDLE_BULK), []);

  return {
    items, rules, learned, view, loading, failed, notice, setNotice,
    filters, setFilters, bulk, clearBulk,
    reload: load, resolved, forget, forgetLearned, rejectMany,
  };
}

export type ReviewQueueController = ReturnType<typeof useReviewQueue>;
