import { useSyncExternalStore } from 'react';
import type { ValuationMode } from '../../api/rewards';

export interface RewardsPrefs {
  mode: ValuationMode;
  goal: string;
  /** The user's own rupee value per mile/point, by partner key. Empty means "use the default estimate". */
  partnerValues: Record<string, number>;
}

const KEY = 'cards.rewardsPrefs.v1';
const DEFAULTS: RewardsPrefs = { mode: 'BEST_AVAILABLE', goal: 'CASHBACK', partnerValues: {} };

function read(): RewardsPrefs {
  try {
    const raw = localStorage.getItem(KEY);
    return raw ? { ...DEFAULTS, ...JSON.parse(raw) } : DEFAULTS;
  } catch {
    return DEFAULTS;
  }
}

let current = read();
const listeners = new Set<() => void>();

export function setRewardsPrefs(patch: Partial<RewardsPrefs>) {
  current = { ...current, ...patch };
  try { localStorage.setItem(KEY, JSON.stringify(current)); } catch { /* storage unavailable: keep in memory */ }
  listeners.forEach(l => l());
}

/** Shared by the best-card search and the points wallet so both value points the same way. */
export function useRewardsPrefs(): RewardsPrefs {
  return useSyncExternalStore(
    cb => { listeners.add(cb); return () => { listeners.delete(cb); }; },
    () => current,
  );
}
