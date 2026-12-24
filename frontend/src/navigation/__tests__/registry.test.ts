import { describe, it, expect } from 'vitest';
import { NAV_GROUPS, NAV_SECTIONS, findTab, groupedSections, headerFor, isKnownTab, mobilePrimary } from '../registry';
import { PAGE_ANCHORS } from '../anchors';
import { buildNavEntries, scoreEntry, searchEntries } from '../search';

const allTabs = NAV_SECTIONS.flatMap(s => s.tabs);

describe('navigation registry', () => {
  it('has unique tab and section ids, and every tab renders a page', () => {
    const ids = allTabs.map(t => t.id);
    expect(new Set(ids).size).toBe(ids.length);
    expect(new Set(NAV_SECTIONS.map(s => s.id)).size).toBe(NAV_SECTIONS.length);
    expect(allTabs.every(t => !!t.component)).toBe(true);
  });

  it('keeps every legacy ?tab= id reachable', () => {
    for (const id of [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 30]) {
      expect(isKnownTab(id), `tab ${id}`).toBe(true);
    }
    expect(isKnownTab(99)).toBe(false);
    expect(isKnownTab(NaN)).toBe(false);
  });

  it('files every section under a declared group', () => {
    const groups = new Set(NAV_GROUPS.map(g => g.id));
    expect(NAV_SECTIONS.every(s => s.group && groups.has(s.group))).toBe(true);
    expect(groupedSections().map(g => g.label)).toEqual(['Home', 'Invest', 'Spend', 'Cards', 'Plan', 'Insights', 'Data & Settings']);
  });

  it('pins at most four sections to the mobile bar, in order', () => {
    const primary = mobilePrimary();
    expect(primary.length).toBeLessThanOrEqual(4);
    expect(primary.map(s => s.mobile!.label)).toEqual(['Home', 'Wealth', 'Spend', 'Cards']);
  });

  it('derives the header title and breadcrumb', () => {
    expect(headerFor(13)).toMatchObject({ title: 'Holdings & Signals', trail: ['Invest', 'Stocks'] });
    expect(headerFor(11)).toMatchObject({ title: 'Cards & Rewards', trail: ['Cards & Rewards'] });
    expect(headerFor(31)).toMatchObject({ title: 'Card Benefits', trail: ['Cards & Rewards'] });
  });

  it('attaches the shared anchor lists to their pages', () => {
    for (const key of Object.keys(PAGE_ANCHORS)) {
      expect(findTab(Number(key))?.anchors, `tab ${key}`).toBe(PAGE_ANCHORS[Number(key) as keyof typeof PAGE_ANCHORS]);
    }
    const anchorIds = Object.values(PAGE_ANCHORS).flatMap(a => a.map(x => x.id));
    expect(new Set(anchorIds).size).toBe(anchorIds.length);
  });
});

describe('command palette search', () => {
  const entries = buildNavEntries();

  it('builds an entry for every page and every anchor', () => {
    expect(entries.filter(e => e.kind === 'page')).toHaveLength(allTabs.length);
    const anchors = allTabs.reduce((n, t) => n + (t.anchors?.length ?? 0), 0);
    expect(entries.filter(e => e.kind === 'section')).toHaveLength(anchors);
  });

  it('ranks label matches first and matches keywords and synonyms', () => {
    expect(searchEntries('dash', entries)[0].label).toBe('Dashboard');
    expect(searchEntries('credit card', entries)[0].label).toBe('Cards & Rewards');
    expect(searchEntries('gmail', entries)[0].label).toBe('Email & Statement Sync');
    expect(searchEntries('sip', entries).some(e => e.label === 'Mutual Funds')).toBe(true);
  });

  it('requires every token to match and tolerates in-order typos', () => {
    expect(searchEntries('cards zzzz', entries)).toHaveLength(0);
    expect(searchEntries('mtl fnds', entries).some(e => e.label === 'Mutual Funds')).toBe(true);
    expect(scoreEntry('', entries[0])).toBeGreaterThan(0);
  });

  it('lists sections only once the user types, and lets a section be found by name', () => {
    expect(searchEntries('', entries).every(e => e.kind !== 'section')).toBe(true);
    const hit = searchEntries('concentration', entries)[0];
    expect(hit).toMatchObject({ kind: 'section', tabId: 8, anchorId: 'wealth-concentration' });
  });
});
