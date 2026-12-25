import { useState, useRef, useEffect, useId } from 'react';
import { Search } from 'lucide-react';
import { marketApi } from '../../api/market';
import { useNavigate } from 'react-router-dom';

export function StockSearch({ autoFocus = false }: { autoFocus?: boolean }) {
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<any[]>([]);
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const listId = useId();
  const navigate = useNavigate();

  useEffect(() => {
    if (query.length < 2) { setResults([]); return; }
    const timer = setTimeout(() => {
      marketApi.search(query)
        .then(r => { setResults(r.data.slice(0, 8)); setOpen(true); })
        .catch(() => {});
    }, 300);
    return () => clearTimeout(timer);
  }, [query]);

  useEffect(() => {
    const handler = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener('mousedown', handler);
    return () => document.removeEventListener('mousedown', handler);
  }, []);

  // "/" focuses the search box from anywhere that is not already a text field (the hint badge promises it).
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (e.key === '/' && !e.metaKey && !e.ctrlKey && !/^(INPUT|TEXTAREA|SELECT)$/.test(t?.tagName ?? '') && !t?.isContentEditable) {
        e.preventDefault();
        inputRef.current?.focus();
      }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);

  const select = (symbol: string) => {
    setQuery('');
    setOpen(false);
    navigate(`/stock/${symbol}`);
  };

  return (
    <div ref={ref} className="relative w-full sm:w-52 xl:w-72" role="search">
      <div className="flex items-center bg-surface-muted border border-surface-border rounded-full px-3.5 gap-2 h-9 transition-all focus-within:border-brand/60 focus-within:ring-[3px] focus-within:ring-brand/15">
        <Search size={16} className="text-gray-500 shrink-0" aria-hidden />
        <input
          ref={inputRef}
          autoFocus={autoFocus}
          value={query}
          onKeyDown={e => { if (e.key === 'Escape') { setOpen(false); (e.target as HTMLInputElement).blur(); } }}
          role="combobox"
          aria-expanded={open && results.length > 0}
          aria-controls={listId}
          aria-autocomplete="list"
          onChange={e => setQuery(e.target.value)}
          placeholder="Search stocks, funds…"
          aria-label="Search stocks and funds"
          className="bg-transparent text-sm text-ink placeholder-gray-600 w-full h-full outline-none"
        />
        <kbd className="hidden xl:inline text-2xs text-gray-600 bg-surface-panel border border-surface-border rounded px-1.5 py-0.5 font-mono shrink-0">/</kbd>
      </div>

      {open && results.length > 0 && (
        <div id={listId} role="listbox" className="absolute top-full left-0 right-0 mt-2 bg-surface-panel border border-surface-border rounded-2xl shadow-panel z-popover overflow-hidden">
          {results.map((s: any) => (
            <button
              key={s.symbol}
              role="option"
              aria-selected={false}
              onClick={() => select(s.symbol)}
              className="w-full flex items-center justify-between px-4 py-2.5 hover:bg-surface-hover transition-colors text-left"
            >
              <div>
                <span className="text-sm font-semibold text-ink font-mono">{s.symbol}</span>
                <p className="text-xs text-gray-500">{s.name}</p>
              </div>
              <span className="text-xs text-gray-600 bg-surface-hover px-1.5 py-0.5 rounded-full">{s.exchange}</span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
