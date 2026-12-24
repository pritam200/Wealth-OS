import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, act } from '@testing-library/react';
import { SectionNav } from '../SectionNav';

type IOCallback = (entries: Array<Partial<IntersectionObserverEntry>>) => void;
let io: { cb: IOCallback; options?: IntersectionObserverInit; observed: Element[] } | null = null;

beforeEach(() => {
  io = null;
  class FakeIO {
    constructor(cb: IOCallback, options?: IntersectionObserverInit) { io = { cb, options, observed: [] }; }
    observe(el: Element) { io?.observed.push(el); }
    unobserve() {}
    disconnect() {}
    takeRecords() { return []; }
  }
  vi.stubGlobal('IntersectionObserver', FakeIO);
  Element.prototype.scrollIntoView = vi.fn();
});
afterEach(() => { vi.unstubAllGlobals(); });

function Page({ items }: { items: { id: string; label: string }[] }) {
  return (
    <div>
      <SectionNav items={items} />
      <section id="a"><h3>Alpha</h3></section>
      <section id="b"><h3>Beta</h3></section>
      <section id="c"><h3>Gamma</h3></section>
    </div>
  );
}
const ITEMS = [{ id: 'a', label: 'Alpha' }, { id: 'b', label: 'Beta' }, { id: 'c', label: 'Gamma' }];

describe('SectionNav', () => {
  it('renders a labelled landmark of anchor links, sticky and horizontally scrollable', () => {
    render(<Page items={ITEMS} />);
    const nav = screen.getByRole('navigation', { name: /jump to section/i });
    expect(nav.className).toMatch(/sticky top-0/);
    expect(nav.firstElementChild?.className).toMatch(/overflow-x-auto/);
    const links = screen.getAllByRole('link');
    expect(links.map(l => l.getAttribute('href'))).toEqual(['#a', '#b', '#c']);
  });

  it('omits pills whose section has not rendered', () => {
    render(<Page items={[...ITEMS, { id: 'missing', label: 'Not here' }]} />);
    expect(screen.queryByRole('link', { name: 'Not here' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('link')).toHaveLength(3);
  });

  it('smooth-scrolls to the section on click and highlights its pill', () => {
    render(<Page items={ITEMS} />);
    fireEvent.click(screen.getByRole('link', { name: 'Beta' }));
    expect(Element.prototype.scrollIntoView).toHaveBeenCalledWith({ behavior: 'smooth', block: 'start' });
    expect(screen.getByRole('link', { name: 'Beta' })).toHaveAttribute('aria-current', 'location');
    expect(screen.getByRole('link', { name: 'Alpha' })).not.toHaveAttribute('aria-current');
  });

  it('jumps instead of animating when the user prefers reduced motion', () => {
    vi.stubGlobal('matchMedia', (q: string) => ({ matches: /reduce/.test(q), media: q, addEventListener() {}, removeEventListener() {}, addListener() {}, removeListener() {}, onchange: null, dispatchEvent: () => false }));
    render(<Page items={ITEMS} />);
    fireEvent.click(screen.getByRole('link', { name: 'Gamma' }));
    expect(Element.prototype.scrollIntoView).toHaveBeenCalledWith({ behavior: 'auto', block: 'start' });
  });

  it('tracks the section in view with an IntersectionObserver and gives targets a scroll margin', () => {
    render(<Page items={ITEMS} />);
    expect(io).not.toBeNull();
    expect(io!.observed.map(e => e.id)).toEqual(['a', 'b', 'c']);
    expect(io!.options?.rootMargin).toMatch(/^-\d+px 0px -60% 0px$/);
    expect(document.getElementById('a')!.style.scrollMarginTop).toContain('--anchor-offset');

    act(() => io!.cb([{ target: document.getElementById('c')!, isIntersecting: true }]));
    expect(screen.getByRole('link', { name: 'Gamma' })).toHaveAttribute('aria-current', 'location');

    act(() => io!.cb([
      { target: document.getElementById('b')!, isIntersecting: true },
      { target: document.getElementById('c')!, isIntersecting: true },
    ]));
    // first in document order wins when several are inside the band
    expect(screen.getByRole('link', { name: 'Beta' })).toHaveAttribute('aria-current', 'location');
  });
});
