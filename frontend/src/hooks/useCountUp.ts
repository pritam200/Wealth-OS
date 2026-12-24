import { useEffect, useRef, useState } from 'react';

// Without matchMedia (tests, very old browsers) the figure is shown straight away.
const reducedMotion = () =>
  typeof window === 'undefined' || typeof window.matchMedia !== 'function' || window.matchMedia('(prefers-reduced-motion: reduce)').matches;

/**
 * Eases a displayed number from its previous value to `target`. Only the display moves: the
 * value you pass is always the real figure, and it is returned as-is when motion is reduced or
 * `enabled` is false (e.g. while amounts are hidden).
 */
export function useCountUp(target: number, { duration = 800, enabled = true } = {}): number {
  const [shown, setShown] = useState(target);
  const from = useRef(0);

  useEffect(() => {
    if (!enabled || reducedMotion() || !Number.isFinite(target)) {
      from.current = target;
      setShown(target);
      return;
    }
    const start = from.current;
    const t0 = performance.now();
    let raf = 0;
    const step = (now: number) => {
      const p = Math.min(1, (now - t0) / duration);
      const eased = 1 - Math.pow(1 - p, 3);
      setShown(start + (target - start) * eased);
      if (p < 1) raf = requestAnimationFrame(step);
      else from.current = target;
    };
    raf = requestAnimationFrame(step);
    return () => { cancelAnimationFrame(raf); from.current = target; };
  }, [target, duration, enabled]);

  return enabled ? shown : target;
}
