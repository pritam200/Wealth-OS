const reduced = () =>
  typeof window !== 'undefined' && typeof window.matchMedia === 'function'
  && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

/**
 * Scroll a section into view, waiting for it to render first: the command palette can navigate
 * to a page and ask for one of its sections in the same tick, before the lazy page has mounted.
 * Gives up after `timeoutMs`. Returns a cancel function.
 */
export function scrollToSection(id: string, timeoutMs = 4000): () => void {
  let cancelled = false;
  const start = performance.now();
  const attempt = () => {
    if (cancelled) return;
    const el = document.getElementById(id);
    if (el && (el.childElementCount > 0 || el.textContent?.trim())) {
      el.scrollIntoView({ behavior: reduced() ? 'auto' : 'smooth', block: 'start' });
      if (!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '-1');
      el.focus({ preventScroll: true });
      return;
    }
    if (performance.now() - start < timeoutMs) window.setTimeout(attempt, 80);
  };
  attempt();
  return () => { cancelled = true; };
}
