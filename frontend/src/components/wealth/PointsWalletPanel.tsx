import { useCallback, useEffect, useState } from 'react';
import { Coins, ChevronDown, ChevronUp } from 'lucide-react';
import { rewardsApi } from '../../api/rewards';
import type { UnvaluedCard, WalletCard, WalletResponse } from '../../api/rewards';
import { useMaskedText, useMaskedSentence } from '../../hooks/useMasked';
import { useRewardsPrefs } from './rewardsPrefs';
import { MilestoneDetails, MilestoneStrip } from './MilestoneBar';
import { CardThumb } from './CardFace';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);
const num = (n: number) => new Intl.NumberFormat('en-IN').format(n);

/**
 * Points wallet: the balance on each card and the best way to cash it in, with spend-milestone progress.
 * Uses the same valuation mode and mile values as the best-card search, so the two never disagree.
 * Cards the valuation data does not cover stay visible in a labelled "Not valued yet" section, with
 * their saved point value, so there is one wallet and nothing falls out of it.
 */
export function PointsWalletPanel() {
  const maskText = useMaskedText();
  const maskSentence = useMaskedSentence();
  const prefs = useRewardsPrefs();
  const [wallet, setWallet] = useState<WalletResponse | null>(null);
  const [failed, setFailed] = useState(false);
  const [open, setOpen] = useState<number | null>(null);

  const prefsKey = JSON.stringify(prefs);
  const load = useCallback(() => {
    setFailed(false);
    return rewardsApi.wallet({
      mode: prefs.mode, goal: prefs.mode === 'USER_GOAL' ? prefs.goal : undefined,
      partnerValues: Object.keys(prefs.partnerValues).length ? prefs.partnerValues : undefined,
    }).then(r => r.data);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [prefsKey]);

  useEffect(() => {
    let live = true;
    load().then(d => { if (live) setWallet(d); }).catch(() => { if (live) setFailed(true); });
    return () => { live = false; };
  }, [load]);

  const refresh = () => { load().then(setWallet).catch(() => setFailed(true)); };

  const valued = wallet?.cards ?? [];
  const unvalued = (wallet?.unvaluedCards ?? []).filter(c => c.balance > 0);
  const cards = valued.filter(c => c.balance > 0 || c.milestones.length > 0);
  const savedTotal = unvalued.reduce((sum, c) => sum + (c.savedValue ?? 0), 0);

  return (
    <div className="card">
      <h3 className="section-title"><Coins size={16} className="text-neutral" /> Points Wallet</h3>

      {failed && <p className="text-2xs text-bear" role="alert">Could not load your points valuation.</p>}

      {wallet && (
        <>
          <div className="grid grid-cols-2 gap-2 mb-3">
            <div className="card-flat">
              <div className="stat-label mb-0.5">Guaranteed cash</div>
              <div className="text-lg font-mono tabular-nums font-bold text-bull">{maskText(fmt(wallet.totalCashFloorValue))}</div>
            </div>
            <div className="card-flat">
              <div className="stat-label mb-0.5">{prefs.mode === 'CASH_FLOOR' ? 'Best available' : 'In your mode'}</div>
              <div className="text-lg font-mono tabular-nums font-bold text-ink">
                {maskText(fmt(prefs.mode === 'CASH_FLOOR' ? wallet.totalBestValue : wallet.totalChosenValue))}
              </div>
            </div>
          </div>

          {valued.length === 0 && unvalued.length === 0 ? (
            <p className="text-2xs text-gray-600">No points recorded yet. Update a card's balance below to see what it is worth.</p>
          ) : (
            <>
              {valued.length === 0 && (
                <p className="text-2xs text-gray-600">
                  None of your cards are in the reward valuation data yet, so only the saved point values apply.
                </p>
              )}
              {cards.length > 0 && (
                <div className="space-y-1.5">
                  {cards.map(c => (
                    <WalletRow key={c.cardId} c={c} open={open === c.cardId}
                               onToggle={() => setOpen(open === c.cardId ? null : c.cardId)}
                               maskText={maskText} maskSentence={maskSentence} onIssueDateSaved={refresh} />
                  ))}
                </div>
              )}
            </>
          )}

          {unvalued.length > 0 && (
            <section aria-label="Not valued yet" className="mt-3">
              <h4 className="stat-label mb-1">Not valued yet</h4>
              <p className="text-2xs text-gray-600 mb-1.5">
                These cards are not in the reward valuation data. The figures are the point value saved on each card, not an issuer rate
                {savedTotal > 0 && <> (together <span className="font-mono tabular-nums">{maskText(fmt(savedTotal))}</span>)</>}.
              </p>
              <div className="space-y-1.5">
                {unvalued.map(c => <UnvaluedRow key={c.cardId} c={c} maskText={maskText} />)}
              </div>
            </section>
          )}
          <p className="text-2xs text-gray-600 mt-2">{wallet.notes.join(' ')}</p>
        </>
      )}
    </div>
  );
}

function UnvaluedRow({ c, maskText }: { c: UnvaluedCard; maskText: (v: string | number) => string }) {
  return (
    <div className="flex items-center justify-between gap-2 rounded-lg border border-surface-border bg-surface-hover/40 px-3 py-2">
      <div className="flex items-center gap-2.5 min-w-0">
        <CardThumb name={c.cardName} issuer={c.issuer} network={c.network} />
        <div className="min-w-0">
          <div className="text-xs text-gray-300 truncate">{c.cardName}{c.lastFour ? ` ·· ${c.lastFour}` : ''}</div>
          <div className="text-2xs text-gray-600">{c.reason}</div>
        </div>
      </div>
      <div className="text-right shrink-0">
        <div className="text-2xs font-mono tabular-nums text-gray-500">{num(c.balance)} pts</div>
        <div className="text-xs font-mono tabular-nums text-gray-300">
          {c.savedValue == null ? '—' : maskText(fmt(c.savedValue))}
          <span className="text-2xs text-gray-600 font-sans"> saved rate</span>
        </div>
      </div>
    </div>
  );
}

function IssueDateForm({ cardId, onSaved }: { cardId: number; onSaved: () => void }) {
  const [value, setValue] = useState('');
  const [error, setError] = useState('');
  const save = async () => {
    setError('');
    try {
      await rewardsApi.setIssueDate(cardId, value || null);
      onSaved();
    } catch {
      setError('Could not save the issue date.');
    }
  };
  return (
    <div className="flex items-center gap-2 flex-wrap mt-1.5">
      <label className="stat-label" htmlFor={`issue-${cardId}`}>Card issued on</label>
      <input id={`issue-${cardId}`} type="date" value={value} max={new Date().toISOString().slice(0, 10)}
             onChange={e => setValue(e.target.value)} className="input-field w-auto" />
      <button type="button" onClick={save} disabled={!value} className="btn-secondary text-2xs">Save date</button>
      {error && <span className="text-2xs text-bear" role="alert">{error}</span>}
    </div>
  );
}

function WalletRow({ c, open, onToggle, maskText, maskSentence, onIssueDateSaved }: {
  c: WalletCard; open: boolean; onToggle: () => void;
  maskText: (v: string | number) => string; maskSentence: (t: string | null | undefined) => string;
  onIssueDateSaved: () => void;
}) {
  const top = c.chosenRoute;
  const needsIssueDate = c.milestones.some(m => m.status === 'NEEDS_ISSUE_DATE');
  return (
    <div className="rounded-lg border border-surface-border bg-surface-hover/40 px-3 py-2">
      <div className="flex items-start justify-between gap-2">
        <CardThumb name={c.cardName} issuer={c.issuer} className="mt-0.5" />
        <div className="min-w-0 flex-1">
          <div className="text-xs text-gray-300 truncate">{c.cardName}{c.lastFour ? ` ·· ${c.lastFour}` : ''}</div>
          <div className="text-2xs text-gray-500 font-mono tabular-nums">
            {num(c.balance)} {c.currencyName.toLowerCase()}
            {c.variantAssumed && <span className="pill-neutral ml-1.5 font-sans">Variant assumed</span>}
          </div>
          {top && <div className="text-2xs text-gray-500 mt-0.5">Best way: {maskSentence(top.description)}</div>}
        </div>
        <div className="text-right shrink-0">
          <div className="text-xs font-mono tabular-nums text-bull">{maskText(fmt(c.chosenValue))}</div>
          <div className="text-2xs font-mono tabular-nums text-gray-600">cash {maskText(fmt(c.cashFloorValue))}</div>
        </div>
      </div>
      <MilestoneStrip milestones={c.milestones} limit={3} />
      <button type="button" onClick={onToggle} aria-expanded={open}
              className="mt-1 text-2xs text-brand-light inline-flex items-center gap-1">
        {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />} All redemption routes{c.milestones.length > 0 ? ' and milestones' : ''}
      </button>
      {open && (
        <div className="mt-1.5 space-y-1">
          {c.options.map(o => (
            <div key={o.label} className="flex items-start justify-between gap-2 text-2xs">
              <div className="min-w-0 text-gray-400">
                {o.label}
                {!o.redeemableNow && <span className="text-neutral ml-1">(below minimum)</span>}
                {o.estimate && <span className="text-gray-600 ml-1">(estimate)</span>}
                {o.status && o.status !== 'VERIFIED' && (
                  <span className="text-gray-600 ml-1">· {o.status.toLowerCase().replace(/_/g, ' ')}</span>
                )}
              </div>
              <div className="font-mono tabular-nums text-gray-300 shrink-0">{maskText(fmt(o.netValue))}</div>
            </div>
          ))}
          {c.caveats.length > 0 && (
            <ul className="list-disc pl-4 text-2xs text-gray-500 space-y-0.5 pt-1">
              {c.caveats.map(x => <li key={x}>{maskSentence(x)}</li>)}
            </ul>
          )}
          <MilestoneDetails milestones={c.milestones} />
          {needsIssueDate && (
            <>
              <p className="text-2xs text-gray-500 pt-1">Welcome and card-year milestones count from the date this card was issued, which is not recorded.</p>
              <IssueDateForm cardId={c.cardId} onSaved={onIssueDateSaved} />
            </>
          )}
        </div>
      )}
    </div>
  );
}
