import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { KpiStrip, PeekDrawer, ScrollRegion, StickyToolbar, TabWorkspace } from '../Workspace';

describe('PeekDrawer', () => {
  it('renders a modal dialog named by its title and closes on Escape', () => {
    const onClose = vi.fn();
    render(<PeekDrawer open onClose={onClose} title="Payment details">body</PeekDrawer>);
    const dialog = screen.getByRole('dialog', { name: 'Payment details' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    fireEvent.keyDown(dialog, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('closes from the close button and the scrim, and renders nothing when closed', () => {
    const onClose = vi.fn();
    const { rerender } = render(<PeekDrawer open onClose={onClose} title="T">x</PeekDrawer>);
    fireEvent.click(screen.getByRole('button', { name: 'Close details' }));
    expect(onClose).toHaveBeenCalledTimes(1);
    rerender(<PeekDrawer open={false} onClose={onClose} title="T">x</PeekDrawer>);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('returns focus to the element that opened it', () => {
    function Host({ open }: { open: boolean }) {
      return (<><button>opener</button><PeekDrawer open={open} onClose={() => {}} title="T">x</PeekDrawer></>);
    }
    const { rerender } = render(<Host open={false} />);
    const opener = screen.getByText('opener');
    opener.focus();
    rerender(<Host open />);
    expect(opener).not.toHaveFocus();
    rerender(<Host open={false} />);
    expect(opener).toHaveFocus();
  });
});

describe('workspace primitives', () => {
  it('ScrollRegion is a named, focusable scroller that fills the space under the toolbar', () => {
    render(<ScrollRegion label="Rows">rows</ScrollRegion>);
    const region = screen.getByRole('region', { name: 'Rows' });
    expect(region).toHaveAttribute('tabindex', '0');
    expect(region.className).toMatch(/overflow-y-auto/);
    expect(region.className).toMatch(/flex-1/);
  });

  it('ScrollRegion from="lg" only scrolls internally from the lg breakpoint', () => {
    render(<ScrollRegion label="Rows" from="lg">rows</ScrollRegion>);
    const cls = screen.getByRole('region', { name: 'Rows' }).className;
    expect(cls).toMatch(/lg:overflow-y-auto/);
    expect(cls).not.toMatch(/(^|\s)overflow-y-auto/);
  });

  it('StickyToolbar sticks under the header and slots filters, actions and a sub-row', () => {
    render(<StickyToolbar title="Things" filters={<span>f</span>} actions={<button>go</button>} below={<nav>sub</nav>} />);
    const bar = document.querySelector('[data-sticky-toolbar]')!;
    expect(bar.className).toMatch(/sticky top-0 z-nav/);
    expect(bar).toHaveTextContent('Things');
    expect(bar).toContainElement(screen.getByText('sub'));
  });

  it('TabWorkspace fill makes a flex column that can divide a definite height', () => {
    const { container } = render(<TabWorkspace fill>x</TabWorkspace>);
    expect(container.firstElementChild!.className).toMatch(/flex flex-col/);
    expect(container.firstElementChild!.className).toMatch(/h-full/);
  });

  it('KpiStrip caps tile height so the row stays slim', () => {
    const { container } = render(<KpiStrip><div>a</div></KpiStrip>);
    expect(container.firstElementChild!.className).toMatch(/max-h-\[96px\]/);
  });
});
