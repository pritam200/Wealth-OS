import type { NavSection, PaletteEntry } from './types';
import { NAV_SECTIONS, groupLabel } from './registry';

const norm = (s: string) => s.toLowerCase().normalize('NFKD').replace(/[\u0300-\u036f]/g, '').replace(/[^a-z0-9&\s]/g, ' ');

/** True when every char of `needle` appears in `hay` in order ("mfd" matches "mutual funds"). */
function isSubsequence(needle: string, hay: string): boolean {
  let i = 0;
  for (let j = 0; j < hay.length && i < needle.length; j++) if (hay[j] === needle[i]) i++;
  return i === needle.length;
}

/** Score one query token against one field: word prefix > substring > in-order letters. */
function scoreToken(token: string, field: string): number {
  if (!field) return 0;
  if (field === token) return 100;
  const words = field.split(/\s+/);
  if (words.some(w => w.startsWith(token))) return field.startsWith(token) ? 90 : 75;
  if (field.includes(token)) return 55;
  if (token.length >= 3 && isSubsequence(token, field)) return 25;
  return 0;
}

/**
 * Fuzzy-ish match over label, keywords and context. Every whitespace-separated token must match
 * something; label hits outrank keyword hits, which outrank context hits. Returns 0 for no match.
 */
export function scoreEntry(query: string, entry: PaletteEntry): number {
  const tokens = norm(query).split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return 1;
  const label = norm(entry.label);
  const keywords = entry.keywords.map(norm);
  const context = norm(entry.context ?? '');
  let total = 0;
  for (const t of tokens) {
    const inLabel = scoreToken(t, label);
    const inKeywords = Math.max(0, ...keywords.map(k => scoreToken(t, k) * 0.7));
    const inContext = scoreToken(t, context) * 0.4;
    const best = Math.max(inLabel, inKeywords, inContext);
    if (best === 0) return 0;
    total += best;
  }
  const kindBias = entry.kind === 'page' ? 6 : entry.kind === 'action' ? 3 : 0;
  return total / tokens.length + kindBias;
}

/** Filter + rank. An empty query returns the entries unchanged, in registry order. */
export function searchEntries(query: string, entries: readonly PaletteEntry[]): PaletteEntry[] {
  if (!query.trim()) return entries.filter(e => e.kind !== 'section' && e.kind !== 'record');
  return entries
    .map((entry, index) => ({ entry, index, score: scoreEntry(query, entry) }))
    .filter(r => r.score > 0)
    .sort((a, b) => b.score - a.score || a.index - b.index)
    .map(r => r.entry);
}

/** Palette entries for every destination (tabs) and every in-page section, from the registry. */
export function buildNavEntries(sections: readonly NavSection[] = NAV_SECTIONS): PaletteEntry[] {
  const entries: PaletteEntry[] = [];
  const pages: PaletteEntry[] = [];
  const subSections: PaletteEntry[] = [];
  for (const section of sections) {
    const group = groupLabel(section);
    const multi = section.tabs.length > 1;
    for (const tab of section.tabs) {
      const label = multi ? tab.label : section.label;
      const context = [group, multi ? section.label : undefined].filter(Boolean).join(' › ');
      pages.push({
        id: `page-${tab.id}`, kind: 'page', label, context, Icon: section.Icon, tabId: tab.id,
        keywords: [...(section.keywords ?? []), ...(tab.keywords ?? []), ...(multi ? [section.label] : []), group ?? ''],
      });
      for (const a of tab.anchors ?? []) {
        subSections.push({
          id: `section-${tab.id}-${a.id}`, kind: 'section', label: a.label, context: `${label} › section`,
          Icon: section.Icon, tabId: tab.id, anchorId: a.id,
          keywords: [...(a.keywords ?? []), label, ...(tab.keywords ?? [])],
        });
      }
    }
  }
  entries.push(...pages, ...subSections);
  return entries;
}

