import { describe, it, expect, vi } from 'vitest';
import { useRef, useState } from 'react';
import type React from 'react';
import { render, screen, fireEvent } from '@testing-library/react';

const mounts = vi.hoisted(() => ({ count: 0 }));

vi.mock('../../../navigation/registry', async () => {
  const React = await import('react');
  function Page({ id }: { id: number }) {
    const [text, setText] = React.useState('');
    React.useEffect(() => { mounts.count++; }, []);
    return <div><input aria-label={`field ${id}`} value={text} onChange={e => setText(e.target.value)} /></div>;
  }
  const tabs: Record<number, { component: () => React.JSX.Element }> = {
    8: { component: () => <Page id={8} /> },
    10: { component: () => <Page id={10} /> },
    1: { component: () => <Page id={1} /> },
  };
  return {
    DEFAULT_TAB_ID: 1,
    findTab: (id: number) => tabs[id],
    headerFor: (id: number) => ({ title: `Tab ${id}` }),
  };
});

import { TabHost } from '../TabHost';

function Harness() {
  const [active, setActive] = useState(8);
  const ref = useRef<HTMLElement | null>(null);
  return (
    <main ref={ref}>
      <button onClick={() => setActive(10)}>to 10</button>
      <button onClick={() => setActive(8)}>to 8</button>
      <button onClick={() => setActive(1)}>to 1</button>
      <TabHost activeTab={active} onNavigate={setActive} scrollRef={ref} />
    </main>
  );
}

const panel = (id: number) => document.querySelector(`[data-tab-panel="${id}"]`) as HTMLElement | null;

describe('TabHost', () => {
  it('keeps a pinned tab mounted but hidden and inert when you leave it', () => {
    render(<Harness />);
    fireEvent.change(screen.getByLabelText('field 8'), { target: { value: 'draft' } });
    fireEvent.click(screen.getByText('to 10'));

    const hidden = panel(8)!;
    expect(hidden).toBeInTheDocument();
    expect(hidden).toHaveAttribute('hidden');
    expect(hidden).toHaveAttribute('inert');
    expect(hidden).toHaveAttribute('aria-hidden', 'true');
    expect(panel(10)).not.toHaveAttribute('hidden');
    expect(panel(10)).not.toHaveAttribute('inert');
  });

  it('brings a revisited tab back with its state and without remounting it', () => {
    mounts.count = 0;
    render(<Harness />);
    fireEvent.change(screen.getByLabelText('field 8'), { target: { value: 'draft' } });
    fireEvent.click(screen.getByText('to 10'));
    fireEvent.click(screen.getByText('to 8'));
    expect((screen.getByLabelText('field 8') as HTMLInputElement).value).toBe('draft');
    expect(mounts.count).toBe(2);
    expect(panel(8)).not.toHaveAttribute('hidden');
  });

  it('unmounts a tab that is not worth keeping when you leave it', () => {
    render(<Harness />);
    fireEvent.click(screen.getByText('to 1'));
    expect(panel(1)).toBeInTheDocument();
    fireEvent.click(screen.getByText('to 8'));
    expect(panel(1)).toBeNull();
  });
});
