import { useEffect, useState } from 'react';
import { CreditCard, LineChart, PieChart } from 'lucide-react';
import { cardApi } from '../api/card';
import { Q } from '../data/queries';
import { fetchQuery } from '../data/queryCache';
import type { PaletteEntry } from './types';

/**
 * Records the Cmd/Ctrl+K palette can jump to ("Reliance", "Axis Bluechip", "HDFC Regalia"), beyond
 * the static pages and sections. A provider is a function returning entries; register one when a
 * screen has something worth finding by name. They load when the palette opens, share the query
 * cache with the screens, and a provider that fails or is slow simply contributes nothing.
 */
export interface RecordProvider {
  id: string;
  load: () => Promise<PaletteEntry[]>;
}

const providers = new Map<string, RecordProvider>();

export function registerRecordProvider(provider: RecordProvider): () => void {
  providers.set(provider.id, provider);
  return () => { if (providers.get(provider.id) === provider) providers.delete(provider.id); };
}

const isFund = (h: { symbol: string; amfiSchemeCode?: string | null; folio?: string | null }) =>
  /\.MF$/i.test(h.symbol) || !!h.amfiSchemeCode || !!h.folio;

registerRecordProvider({
  id: 'holdings',
  async load() {
    const summary = await fetchQuery(Q.combinedSummary.key, Q.combinedSummary.fetch, { staleTime: 120_000 });
    const seen = new Set<string>();
    const out: PaletteEntry[] = [];
    for (const h of summary?.holdings ?? []) {
      const fund = isFund(h);
      const id = `record-holding-${h.id}`;
      if (seen.has(id)) continue;
      seen.add(id);
      out.push({
        id, kind: 'record', label: h.name || h.symbol, Icon: fund ? PieChart : LineChart,
        context: `${fund ? 'Mutual fund' : 'Stock'} · ${fund ? h.symbol.replace(/\.MF$/i, '') : h.symbol.replace(/\.(NS|BO)$/i, '')}`,
        tabId: fund ? 6 : 13,
        keywords: [h.symbol, h.symbol.replace(/\.(NS|BO|MF)$/i, ''), h.isin ?? '', h.amfiSchemeCode ?? '', h.broker ?? ''].filter(Boolean),
      });
    }
    return out;
  },
});

registerRecordProvider({
  id: 'cards',
  async load() {
    const cards = await fetchQuery('/api/cards', () => cardApi.list().then(r => r.data), { staleTime: 120_000 });
    return (cards ?? []).map(c => ({
      id: `record-card-${c.id}`, kind: 'record' as const, label: c.name, Icon: CreditCard,
      context: `Credit card · ${c.issuer}${c.lastFour ? ` ••${c.lastFour}` : ''}`,
      tabId: 11,
      keywords: [c.issuer, c.network, c.lastFour ?? '', 'card'].filter(Boolean),
    }));
  },
});

/** Entries from every provider, loaded the first time `enabled` turns true (palette open). */
export function useRecordProviders(enabled: boolean): PaletteEntry[] {
  const [entries, setEntries] = useState<PaletteEntry[]>([]);
  useEffect(() => {
    if (!enabled) return;
    let live = true;
    Promise.allSettled([...providers.values()].map(p => p.load())).then(results => {
      if (!live) return;
      const next = results.flatMap(r => (r.status === 'fulfilled' ? r.value : []));
      setEntries(prev => (prev.length === next.length && prev.every((e, i) => e.id === next[i].id) ? prev : next));
    });
    return () => { live = false; };
  }, [enabled]);
  return entries;
}
