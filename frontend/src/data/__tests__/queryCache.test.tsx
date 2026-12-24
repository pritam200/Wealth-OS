import { describe, it, expect, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import { clearQueryCache, fetchQuery, invalidate, invalidateAll, peekQuery, queryKey } from '../queryCache';
import { useCachedQuery } from '../useCachedQuery';
import { TabVisibleContext } from '../../hooks/useTabVisible';

function Probe({ k, fetcher, staleTime, keepPrevious }: { k: string; fetcher: () => Promise<string>; staleTime?: number; keepPrevious?: boolean }) {
  const q = useCachedQuery(k, fetcher, { staleTime, keepPrevious });
  return (
    <div>
      <span data-testid="data">{q.data ?? 'none'}</span>
      <span data-testid="loading">{String(q.isLoading)}</span>
      <span data-testid="fetching">{String(q.isFetching)}</span>
      <span data-testid="error">{String(q.error)}</span>
    </div>
  );
}

describe('query cache', () => {
  it('builds stable keys from path and params', () => {
    expect(queryKey('/a', { b: 2, a: 1, c: undefined })).toBe('/a?a=1&b=2');
    expect(queryKey('/a')).toBe('/a');
  });

  it('shares one request between identical callers', async () => {
    const fetcher = vi.fn(() => new Promise<string>(r => setTimeout(() => r('x'), 5)));
    const [a, b] = await Promise.all([fetchQuery('k1', fetcher), fetchQuery('k1', fetcher)]);
    expect([a, b]).toEqual(['x', 'x']);
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('serves fresh data without a request and refetches once stale', async () => {
    const fetcher = vi.fn().mockResolvedValue('v');
    await fetchQuery('k2', fetcher, { staleTime: 60_000 });
    await fetchQuery('k2', fetcher, { staleTime: 60_000 });
    expect(fetcher).toHaveBeenCalledTimes(1);
    invalidate('k');
    await fetchQuery('k2', fetcher, { staleTime: 60_000 });
    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it('marks a response stale when an invalidation happened while it was in flight', async () => {
    let resolve!: (v: string) => void;
    const p = fetchQuery('k3', () => new Promise<string>(r => { resolve = r; }));
    invalidateAll();
    resolve('old');
    await p;
    expect(peekQuery('k3')).toBe('old');
    const fetcher = vi.fn().mockResolvedValue('new');
    await fetchQuery('k3', fetcher);
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('is emptied by clearQueryCache', async () => {
    await fetchQuery('k4', () => Promise.resolve(1));
    clearQueryCache();
    expect(peekQuery('k4')).toBeUndefined();
  });
});

describe('useCachedQuery', () => {
  it('is loading only when cold: a second mount shows data at once and does not refetch inside staleTime', async () => {
    const fetcher = vi.fn().mockResolvedValue('hello');
    const first = render(<Probe k="h1" fetcher={fetcher} staleTime={60_000} />);
    expect(screen.getByTestId('loading')).toHaveTextContent('true');
    await waitFor(() => expect(screen.getByTestId('data')).toHaveTextContent('hello'));
    first.unmount();

    render(<Probe k="h1" fetcher={fetcher} staleTime={60_000} />);
    expect(screen.getByTestId('data')).toHaveTextContent('hello');
    expect(screen.getByTestId('loading')).toHaveTextContent('false');
    await act(async () => { await Promise.resolve(); });
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('refreshes in the background after an invalidation while keeping the old data on screen', async () => {
    let n = 0;
    const fetcher = vi.fn(() => Promise.resolve(`v${++n}`));
    render(<Probe k="h2" fetcher={fetcher} staleTime={60_000} />);
    await waitFor(() => expect(screen.getByTestId('data')).toHaveTextContent('v1'));
    act(() => invalidate('h2'));
    expect(screen.getByTestId('data')).not.toHaveTextContent('none');
    await waitFor(() => expect(screen.getByTestId('data')).toHaveTextContent('v2'));
    expect(screen.getByTestId('loading')).toHaveTextContent('false');
  });

  it('does not request anything while its tab is hidden, and loads when shown', async () => {
    const fetcher = vi.fn().mockResolvedValue('late');
    const ui = (visible: boolean) => (
      <TabVisibleContext.Provider value={visible}><Probe k="h3" fetcher={fetcher} /></TabVisibleContext.Provider>
    );
    const { rerender } = render(ui(false));
    await act(async () => { await Promise.resolve(); });
    expect(fetcher).not.toHaveBeenCalled();
    rerender(ui(true));
    await waitFor(() => expect(screen.getByTestId('data')).toHaveTextContent('late'));
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('reports a failure only when there is nothing cached to show', async () => {
    const fetcher = vi.fn().mockRejectedValue({ response: { status: 500 } });
    render(<Probe k="h4" fetcher={fetcher} />);
    await waitFor(() => expect(screen.getByTestId('error')).toHaveTextContent('500'));
    expect(screen.getByTestId('loading')).toHaveTextContent('false');
  });

  it('keeps the previous key\'s data while the next one loads when asked to', async () => {
    let release!: (v: string) => void;
    const fetchers: Record<string, () => Promise<string>> = {
      p1: () => Promise.resolve('page one'),
      p2: () => new Promise<string>(r => { release = r; }),
    };
    const { rerender } = render(<Probe k="p1" fetcher={fetchers.p1} keepPrevious />);
    await waitFor(() => expect(screen.getByTestId('data')).toHaveTextContent('page one'));
    rerender(<Probe k="p2" fetcher={fetchers.p2} keepPrevious />);
    expect(screen.getByTestId('data')).toHaveTextContent('page one');
    expect(screen.getByTestId('loading')).toHaveTextContent('false');
    expect(screen.getByTestId('fetching')).toHaveTextContent('true');
    await act(async () => { release('page two'); });
    await waitFor(() => expect(screen.getByTestId('data')).toHaveTextContent('page two'));
  });
});
