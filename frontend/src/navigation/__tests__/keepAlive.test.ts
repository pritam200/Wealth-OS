import { describe, it, expect } from 'vitest';
import { PINNED_TABS, SOFT_LIMIT, SOFT_TABS, fillClass, keepPolicy, nextMounted } from '../keepAlive';

describe('keep-alive policy', () => {
  it('classifies tabs by id', () => {
    for (const id of PINNED_TABS) expect(keepPolicy(id)).toBe('pinned');
    for (const id of SOFT_TABS) expect(keepPolicy(id)).toBe('soft');
    expect(keepPolicy(999)).toBe('other');
  });

  it('always keeps the active tab last and pinned tabs forever', () => {
    let m: number[] = [];
    for (const id of [8, 10, 16, 8]) m = nextMounted(m, id);
    expect(m[m.length - 1]).toBe(8);
    expect(m.sort()).toEqual([10, 16, 8].sort());
  });

  it('drops a tab that is not kept as soon as you leave it', () => {
    let m = nextMounted([], 5);
    expect(m).toEqual([5]);
    m = nextMounted(m, 8);
    expect(m).toEqual([8]);
  });

  it('keeps only the most recent soft tabs', () => {
    expect(SOFT_LIMIT).toBe(3);
    let m: number[] = [];
    for (const id of [6, 7, 12, 17]) m = nextMounted(m, id);
    expect(m).not.toContain(6);
    expect(m).toEqual(expect.arrayContaining([7, 12, 17]));
    expect(m[m.length - 1]).toBe(17);
  });

  it('gives fill workspaces a definite height', () => {
    expect(fillClass(30)).toBe('h-full');
    expect(fillClass(16)).toBe('xl:h-full');
    expect(fillClass(25)).toBe('lg:h-full');
    expect(fillClass(1)).toBe('');
  });
});
