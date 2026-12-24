import { createContext, useContext, useEffect, useRef } from 'react';

/**
 * Tabs the user has visited stay mounted but hidden, so switching back is instant. The host
 * provides this flag so a hidden tab can stop doing work: no polling, no refetching, no charts
 * redrawing until it is shown again.
 */
export const TabVisibleContext = createContext(true);

export function useTabVisible(): boolean {
  return useContext(TabVisibleContext);
}

/** setInterval that only runs while the tab is on screen. Runs `fn` once when the tab becomes visible again. */
export function useVisibleInterval(fn: () => void, ms: number, { runOnShow = true }: { runOnShow?: boolean } = {}) {
  const visible = useTabVisible();
  const fnRef = useRef(fn);
  fnRef.current = fn;
  const wasHidden = useRef(false);
  useEffect(() => {
    if (!visible) { wasHidden.current = true; return; }
    if (wasHidden.current && runOnShow) { wasHidden.current = false; fnRef.current(); }
    const t = setInterval(() => fnRef.current(), ms);
    return () => clearInterval(t);
  }, [visible, ms, runOnShow]);
}

/** Becomes true the first time the tab is visible and stays true: defer expensive mounts (charts) until then. */
export function useHasBeenVisible(): boolean {
  const visible = useTabVisible();
  const seen = useRef(visible);
  if (visible) seen.current = true;
  return seen.current;
}
