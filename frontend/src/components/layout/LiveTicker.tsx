import { useEffect, useRef, useState } from 'react';
import { ArrowDownRight, ArrowUpRight, CloudOff } from 'lucide-react';
import { marketApi } from '../../api/market';
import type { MarketOverview } from '../../types';

// NSE/BSE cash market hours: Mon–Fri 09:15–15:30 IST
export function useMarketStatus() {
  const [open, setOpen] = useState(false);
  useEffect(() => {
    const check = () => {
      const ist = new Date(new Date().toLocaleString('en-US', { timeZone: 'Asia/Kolkata' }));
      const day = ist.getDay();
      const mins = ist.getHours() * 60 + ist.getMinutes();
      setOpen(day >= 1 && day <= 5 && mins >= 9 * 60 + 15 && mins <= 15 * 60 + 30);
    };
    check();
    const t = setInterval(check, 30_000);
    return () => clearInterval(t);
  }, []);
  return open;
}

function IndexPill({ label, value, change }: { label: string; value: string; change: string }) {
  const pos = change.startsWith('+');
  const Arrow = pos ? ArrowUpRight : ArrowDownRight;
  return (
    <div className="flex items-center gap-2 px-4 border-r border-surface-border/70 last:border-0 whitespace-nowrap">
      <span className="text-2xs text-gray-500 uppercase tracking-wider font-semibold">{label}</span>
      <span className="text-xs font-mono font-semibold text-ink tabular-nums">{value}</span>
      <span className={`inline-flex items-center text-2xs font-mono font-bold ${pos ? 'text-bull' : 'text-bear'}`}>
        <Arrow size={16} aria-hidden />{change}
      </span>
    </div>
  );
}

export function LiveTicker() {
  const [overview, setOverview] = useState<MarketOverview | null>(null);
  const [pulse, setPulse] = useState(false);
  // A swallowed error left overview null, so the topbar animated "Fetching market data…"
  // indefinitely while retrying every 60s with no visible change of state.
  const [failed, setFailed] = useState(false);
  const timerRef = useRef<number | null>(null);
  const pulseTimerRef = useRef<number | null>(null);

  useEffect(() => {
    const load = () => {
      marketApi.getOverview().then(r => {
        setOverview(r.data);
        setFailed(false);
        setPulse(true);
        if (pulseTimerRef.current !== null) window.clearTimeout(pulseTimerRef.current);
        pulseTimerRef.current = window.setTimeout(() => setPulse(false), 400);
      }).catch(() => setFailed(true));
    };
    load();
    timerRef.current = window.setInterval(load, 60_000);
    return () => {
      if (timerRef.current !== null) window.clearInterval(timerRef.current);
      if (pulseTimerRef.current !== null) window.clearTimeout(pulseTimerRef.current);
    };
  }, []);

  // Index quotes are a nicety, not an error state for the page: a quiet grey note, never red.
  if (!overview) return (
    <div className={`flex items-center gap-1.5 px-4 text-2xs text-gray-500 whitespace-nowrap ${failed ? '' : 'animate-pulse'}`}>
      {failed && <CloudOff size={16} aria-hidden />}
      {failed ? 'Live index prices are not available right now' : 'Fetching market data…'}
    </div>
  );

  const fmt = (n: number) => n?.toLocaleString('en-IN', { maximumFractionDigits: 2 }) ?? '—';
  const fmtChg = (n: number) => (n === null || n === undefined ? '—' : `${n >= 0 ? '+' : ''}${n.toFixed(2)}%`);

  return (
    <div className={`flex items-stretch transition-opacity ${pulse ? 'opacity-80' : 'opacity-100'}`}>
      {overview.nifty50    && <IndexPill label="NIFTY 50"   value={fmt(overview.nifty50.value)}    change={fmtChg(overview.nifty50.changePercent)} />}
      {overview.sensex     && <IndexPill label="SENSEX"     value={fmt(overview.sensex.value)}     change={fmtChg(overview.sensex.changePercent)} />}
      {overview.bankNifty  && <IndexPill label="BANK NIFTY" value={fmt(overview.bankNifty.value)}  change={fmtChg(overview.bankNifty.changePercent)} />}
      {overview.niftyMidcap && <IndexPill label="MIDCAP 50" value={fmt(overview.niftyMidcap.value)} change={fmtChg(overview.niftyMidcap.changePercent)} />}
    </div>
  );
}
