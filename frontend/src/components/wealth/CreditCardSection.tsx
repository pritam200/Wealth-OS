import { useState, useEffect, useCallback } from 'react';
import { createPortal } from 'react-dom';
import {
  CreditCard as CardIcon, Plus, Trash2, Sparkles, Gift,
  TrendingUp, Wand2, ChevronDown, ChevronUp, Search, AlertTriangle, Ban, Pencil, X, Star, Dot,
} from 'lucide-react';
import { CardFace } from './CardFace';
import { cardApi } from '../../api/card';
import type { CardResponse, CatalogEntry, RecommendResult, PointsTip, CardStatement } from '../../api/card';
import { useMaskedText } from '../../hooks/useMasked';
import { BestCardToGet } from './BestCardToGet';
import { CardChargesPanel } from './CardChargesPanel';
import { DetectedCardsPrompt } from './DetectedCardsPrompt';
import { CardStatementsSection } from './CardStatementsSection';
import { ModalShell } from '../shared/Dialog';
import { useConfirm } from '../../components/shared/useConfirm';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);

const ISSUER_GRAD: Record<string, string> = {
  HDFC: 'from-blue-600 to-blue-900',
  SBI: 'from-emerald-600 to-green-900',
  ICICI: 'from-orange-500 to-red-800',
  Axis: 'from-pink-600 to-rose-900',
  Amex: 'from-teal-600 to-emerald-900',
  Kotak: 'from-red-500 to-red-900',
  'IDFC First': 'from-blue-500 to-green-800',
  'AU Bank': 'from-amber-500 to-orange-800',
  'Standard Chartered': 'from-emerald-600 to-green-900',
  'Yes Bank': 'from-blue-600 to-cyan-900',
  IndusInd: 'from-emerald-500 to-teal-900',
  RBL: 'from-orange-600 to-amber-900',
  'Federal Bank': 'from-blue-700 to-slate-900',
  HSBC: 'from-red-600 to-red-900',
  Scapia: 'from-teal-500 to-emerald-900',
  OneCard: 'from-gray-600 to-gray-900',
  Uni: 'from-green-500 to-teal-800',
  Kiwi: 'from-lime-500 to-green-800',
  Slice: 'from-yellow-500 to-orange-700',
  CRED: 'from-neutral-600 to-neutral-900',
  PNB: 'from-blue-500 to-blue-900',
  'Bank of Baroda': 'from-orange-600 to-red-900',
};

const ISSUERS = [
  'HDFC', 'SBI', 'ICICI', 'Axis', 'Amex', 'Kotak', 'IDFC First',
  'AU Bank', 'Standard Chartered', 'Yes Bank', 'IndusInd', 'RBL',
  'Federal Bank', 'HSBC', 'Scapia', 'OneCard', 'Uni', 'Kiwi',
  'Slice', 'CRED', 'PNB', 'Bank of Baroda', 'Citi', 'Other',
];

export function CreditCardSection({ showAdvisor = true }: { showAdvisor?: boolean } = {}) {
  const [cards, setCards]     = useState<CardResponse[]>([]);
  const [detectedKey, setDetectedKey] = useState(0);
  const [catalog, setCatalog] = useState<CatalogEntry[]>([]);
  const [categories, setCategories] = useState<string[]>([]);
  const [tips, setTips]       = useState<PointsTip[]>([]);
  const [showAdd, setShowAdd] = useState(false);
  const [catalogFailed, setCatalogFailed] = useState(false);

  const load = useCallback(async () => {
    const [c, cat, cats, t] = await Promise.all([
      cardApi.list().catch(e => { console.error('Cards list failed:', e); return { data: [] as CardResponse[] }; }),
      cardApi.catalog().then(r => { setCatalogFailed(false); return r; }).catch(e => { console.error('Card catalog failed:', e); setCatalogFailed(true); return { data: [] as CatalogEntry[] }; }),
      cardApi.categories().catch(e => { console.error('Card categories failed:', e); return { data: [] as string[] }; }),
      cardApi.pointsTips().catch(e => { console.error('Points tips failed:', e); return { data: [] as PointsTip[] }; }),
    ]);
    setCards(c.data); setCatalog(cat.data); setCategories(cats.data); setTips(t.data);
  }, []);
  useEffect(() => { load(); }, [load]);

  return (
    <div className="space-y-4">
      {showAdvisor && <SpendAdvisor categories={categories} hasCards={cards.length > 0} />}

      {/* ── Cards seen in email but not saved yet ── */}
      <DetectedCardsPrompt key={detectedKey} cards={cards} onChanged={load} />

      {/* ── My Cards ── */}
      <div className="card">
        <div className="row-split mb-4">
          <div className="flex items-center gap-2">
            <CardIcon size={16} className="text-brand" />
            <h3 className="font-semibold text-ink text-sm">My Cards</h3>
            {cards.length > 0 && <span className="text-2xs bg-brand/20 text-brand px-1.5 py-0.5 rounded-full">{cards.length}</span>}
          </div>
          <button onClick={() => setShowAdd(s => !s)} className="btn-ghost text-xs flex items-center gap-1">
            <Plus size={16} /> Add Card
          </button>
        </div>

        {showAdd && (
          <AddCardForm catalog={catalog} categories={categories}
            onDone={() => { setShowAdd(false); load(); }} onCancel={() => setShowAdd(false)} />
        )}

        {!cards.length
          ? <p className="text-gray-600 text-xs text-center py-6">No cards yet. Add one to track reward points and card bills — or browse benefits of popular cards below.</p>
          : (
            <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
              {cards.map(c => <CardTile key={c.id} card={c} categories={categories} onDelete={async () => { await cardApi.delete(c.id); load(); }} onPoints={load} />)}
            </div>
          )}
      </div>

      {/* ── Bank charges and unusual activity from every statement read ── */}
      <CardChargesPanel refreshKey={cards.length} />

      {/* ── Every statement's transactions, tallied against expenses ── */}
      <CardStatementsSection cards={cards} refreshKey={cards.length} onFetched={() => { setDetectedKey(k => k + 1); load(); }} />

      {/* ── Rewards & Points (always visible) ── */}
      <RewardsPanel tips={tips} cards={cards} />

      {/* ── Which card to get next, from the user's own spend ── */}
      <BestCardToGet catalog={catalog} onAdd={async (name) => { await cardApi.add({ catalogName: name }); load(); }} />

      {/* ── Card Benefits Explorer (always visible) ── */}
      {catalogFailed && (
        <div className="card row-split">
          <p className="text-xs text-gray-500">The card list could not be loaded.</p>
          <button onClick={load} className="btn-ghost text-xs">Retry</button>
        </div>
      )}
      <CardBenefitsExplorer catalog={catalog}
        ownedNames={cards.map(c => c.name)}
        onAdd={async (name) => { await cardApi.add({ catalogName: name }); load(); }} />
    </div>
  );
}

interface RedemptionOption { label: string; multiple: number; note: string; how: string; avoid?: boolean }

/**
 * Redemption routes for a card, best first. Which routes exist comes from the card's own listed
 * benefits — a points-to-miles transfer is offered only where the card lists one, never assumed
 * from the issuer. Multiples are of the card's cash value per point and are typical, not quotes.
 */
function redemptionOptions(card: CardResponse): RedemptionOption[] {
  const benefits = (card.benefits || '').toLowerCase();
  const transfers = /transfer|miles/.test(benefits);
  const travelPortal = /smartbuy|travel edge|travel portal/.test(benefits);
  const cashback = card.pointValue >= 0.9 || /cashback auto|auto-credit|auto credit/.test(benefits);
  const portal = `${card.issuer} NetBanking or the ${card.issuer} card app → Credit card → Rewards / Redeem`;

  if (cashback) {
    return [
      { label: 'Let it credit to the bill', multiple: 1,
        note: 'This card pays cashback at face value — nothing to redeem by hand.',
        how: 'It is applied to your statement automatically each cycle; check the "cashback" or "reward credit" line on the statement.' },
      { label: 'Gift vouchers', multiple: 1,
        note: 'Only if the voucher is for something you buy anyway.',
        how: `${portal} → Vouchers.` },
    ];
  }
  const out: RedemptionOption[] = [];
  if (transfers) {
    out.push({ label: 'Transfer to airline / hotel partner', multiple: 2,
      note: 'Usually the highest value per point (up to about 2× cashback), when you have a trip in mind.',
      how: `${portal} → Transfer to partner. Link your frequent-flyer or hotel member ID (the name must match the card exactly), check the transfer ratio, then transfer. Transfers are usually irreversible and take 1–7 days to arrive — transfer only when you are ready to book.` });
  }
  if (travelPortal) {
    out.push({ label: 'Flights / hotels on the bank\'s travel portal', multiple: 1.5,
      note: 'Often better than statement credit on this card; pay part or all of a booking with points.',
      how: `Open the bank's travel portal (for HDFC, SmartBuy) from NetBanking, search the flight or hotel, and choose to pay with reward points at checkout. Compare the price against booking directly first.` });
  }
  out.push({ label: 'Statement credit', multiple: 1,
    note: out.length ? 'Safe fallback when you have no trip planned.' : 'Predictable, and usually the best use on this card.',
    how: `${portal} → Redeem against card balance (statement credit). It shows as a credit on the next statement.` });
  out.push({ label: 'Vouchers on the bank portal', multiple: 1,
    note: 'Compare with the statement-credit rate first; sometimes slightly better, sometimes worse.',
    how: `${portal} → Vouchers / Catalogue → e-vouchers. Check the points needed per ₹100 of voucher.` });
  out.push({ label: 'Merchandise catalogue', multiple: 0.5,
    note: 'Often values points at half or less — avoid.', how: 'Not recommended.', avoid: true });
  return out;
}

/* ── Rewards & points: personalized tips if points exist, else a how-to guide ── */
function RewardsPanel({ tips, cards }: { tips: PointsTip[]; cards: CardResponse[] }) {
  const maskText = useMaskedText();
  return (
    <div className="card card-accent tone-amber">
      <div className="flex items-center gap-2 mb-3">
        <span className="icon-badge icon-badge-sm" aria-hidden><Gift size={16} /></span>
        <h3 className="font-semibold text-ink text-sm">Rewards &amp; Points</h3>
      </div>

      {cards.length > 0 && (
        <div className="space-y-2 mb-3">
          <p className="text-2xs text-gray-500">How to use each card's points for the best outcome. Values are typical and the options follow each card's listed benefits — confirm the current rate on your bank's rewards portal:</p>
          {cards.map(c => {
            const opts = redemptionOptions(c);
            return (
              <div key={c.id} className="tint-surface p-3">
                <div className="flex items-center justify-between mb-1.5">
                  <span className="text-ink text-xs font-medium">{c.name}</span>
                  <span className="text-2xs text-gray-500">
                    {c.pointsBalance > 0 ? `${c.pointsBalance.toLocaleString('en-IN')} pts` : 'no balance recorded — tap the points on the card to add it'}
                  </span>
                </div>
                <ul className="space-y-1">
                  {opts.map((o, i) => (
                    <li key={o.label} className="text-2xs flex items-start gap-1.5">
                      <span className={i === 0 ? 'text-bull' : o.avoid ? 'text-bear' : 'text-gray-600'}>{i === 0 ? <Star size={16} aria-hidden /> : o.avoid ? <X size={16} aria-hidden /> : <Dot size={16} aria-hidden />}</span>
                      <span className="text-gray-400">
                        <span className={`font-medium ${i === 0 ? 'text-bull' : 'text-gray-300'}`}>{o.label}</span>
                        {c.pointsBalance > 0 && <span className="font-mono"> · ≈ {maskText(fmtINR(c.pointsCashValue * o.multiple))}</span>}
                        {' — '}{o.note}
                        {!o.avoid && (
                          <details className="mt-0.5">
                            <summary className="cursor-pointer text-brand/80 hover:text-brand">How to do it</summary>
                            <span className="block text-gray-500 mt-0.5">{o.how}</span>
                          </details>
                        )}
                      </span>
                    </li>
                  ))}
                </ul>
              </div>
            );
          })}
        </div>
      )}

      {tips.length > 0 ? (
        <div className="space-y-2">
          {tips.map(t => (
            <div key={t.cardId} className="tint-surface tone-bull p-3">
              <div className="flex items-center justify-between mb-1">
                <span className="text-ink text-xs font-medium">{t.cardName}</span>
                <span className="text-2xs text-gray-500">{t.pointsBalance.toLocaleString('en-IN')} pts</span>
              </div>
              <div className="flex items-center gap-4 mb-1.5">
                <div><span className="text-2xs text-gray-600">Cashback: </span><span className="text-xs font-mono text-gray-300">{maskText(fmtINR(t.cashValue))}</span></div>
                <div><span className="text-2xs text-gray-600">Best (transfer): </span><span className="text-xs font-mono text-bull">{maskText(fmtINR(t.bestValue))}</span></div>
              </div>
              <p className="text-2xs text-gray-400 flex gap-1.5"><Sparkles size={16} className="text-neutral shrink-0 mt-0.5" />{t.recommendation}</p>
            </div>
          ))}
        </div>
      ) : (
        <div className="space-y-2">
          <p className="text-xs text-gray-500 mb-2">Add a points balance on any card to get personalised redemption tips. General rules to get the most value:</p>
          {[
            ['Transfer to airline/hotel partners', 'Usually 2–4× the cashback value — the single best use of points on Amex/Axis/HDFC.'],
            ['Redeem for statement credit or vouchers', 'Safe, predictable ~1× value. Good when you have no travel plans.'],
            ['Avoid the merchandise catalogue', 'Products often value points at 0.2–0.3 ₹ — the worst redemption.'],
            ['Hit milestone bonuses', 'Many cards give bonus points at quarterly spend targets — plan big spends around them.'],
          ].map(([h, d]) => (
            <div key={h} className="flex gap-2 text-2xs">
              <Sparkles size={16} className="text-neutral shrink-0 mt-0.5" />
              <span><span className="text-ink font-medium">{h}.</span> <span className="text-gray-400">{d}</span></span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

/* ── Card Benefits Explorer: browse every popular card's benefits & where to use ── */
function CardBenefitsExplorer({ catalog, ownedNames, onAdd }:
  { catalog: CatalogEntry[]; ownedNames: string[]; onAdd: (name: string) => void }) {
  const [expanded, setExpanded] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  if (!catalog.length) return null;

  const filtered = catalog.filter(c => {
    if (!search) return true;
    const s = search.toLowerCase();
    return (c.name ?? '').toLowerCase().includes(s) || (c.issuer ?? '').toLowerCase().includes(s) || !!c.bestFor?.toLowerCase().includes(s);
  });

  const grouped = filtered.reduce((acc, c) => {
    const key = c.issuer;
    if (!acc[key]) acc[key] = [];
    acc[key].push(c);
    return acc;
  }, {} as Record<string, CatalogEntry[]>);

  const issuerKeys = Object.keys(grouped).sort();

  return (
    <div className="card">
      <div className="flex items-center gap-2 mb-3">
        <CardIcon size={16} className="text-brand" />
        <h3 className="font-semibold text-ink text-sm">Card Benefits Guide</h3>
        <span className="text-2xs text-gray-600">{catalog.length} popular cards</span>
      </div>

      {/* Search */}
      <div className="relative mb-3">
        <Search size={16} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-gray-600" />
        <input value={search} onChange={e => setSearch(e.target.value)}
          placeholder="Search cards by name, issuer, or category..."
          className="input-field text-xs w-full pl-8" />
      </div>

      {filtered.length === 0 ? (
        <p className="text-gray-600 text-xs text-center py-4">No cards match "{search}"</p>
      ) : (
        <div className="space-y-4">
          {issuerKeys.map(issuerName => (
            <div key={issuerName}>
              <div className="flex items-center gap-2 mb-2">
                <div className={`w-1 h-4 rounded-full bg-gradient-to-b ${ISSUER_GRAD[issuerName] ?? 'from-gray-600 to-gray-800'}`} />
                <h4 className="text-xs font-medium text-gray-400">{issuerName}</h4>
                <span className="text-2xs text-gray-600">{grouped[issuerName].length}</span>
              </div>
              <div className="space-y-2">
                {grouped[issuerName].map(c => {
                  const owned = ownedNames.includes(c.name);
                  const open = expanded === c.name;
                  const topCats = Object.entries(c.rewardRates || {}).sort((a, b) => b[1] - a[1]).slice(0, 4);
                  return (
                    <div key={c.name} className="bg-surface-hover rounded-lg overflow-hidden">
                      <button onClick={() => setExpanded(open ? null : c.name)}
                        className="w-full flex items-center justify-between p-2.5 text-left">
                        <div className="min-w-0">
                          <div className="flex items-center gap-1.5">
                            <span className="text-ink text-xs font-medium">{c.name}</span>
                            {owned && <span className="text-2xs bg-bull/20 text-bull px-1 rounded">owned</span>}
                          </div>
                          <p className="text-2xs text-gray-500 truncate max-w-[240px]">Best for: {c.bestFor}</p>
                        </div>
                        <div className="flex items-center gap-2 shrink-0">
                          <span className="text-2xs text-gray-600">₹{c.annualFee}/yr</span>
                          {open ? <ChevronUp size={16} className="text-gray-500" /> : <ChevronDown size={16} className="text-gray-500" />}
                        </div>
                      </button>
                      {open && (
                        <div className="px-3 pb-3 border-t border-surface-border/40 pt-2">
                          <div className="flex flex-wrap gap-1 mb-2">
                            {topCats.map(([cat, rate]) => (
                              <span key={cat} className="text-2xs bg-surface px-1.5 py-0.5 rounded text-gray-300">
                                {cat} <span className="text-bull font-mono">{rate}%</span>
                              </span>
                            ))}
                          </div>
                          <ul className="space-y-1 mb-2">
                            {c.benefits.map((b, i) => (
                              <li key={i} className="text-2xs text-gray-400 flex gap-1.5"><span className="text-brand">▸</span>{b}</li>
                            ))}
                          </ul>
                          {!owned && (
                            <button onClick={() => onAdd(c.name)} className="btn-ghost text-2xs flex items-center gap-1 text-brand">
                              <Plus size={16} /> Add to my cards
                            </button>
                          )}
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

/* ── Smart Spend Advisor ── */
function SpendAdvisor({ categories, hasCards }: { categories: string[]; hasCards: boolean }) {
  const maskText = useMaskedText();
  const [category, setCategory] = useState('Online Shopping');
  const [merchant, setMerchant] = useState('');
  const [amount, setAmount]     = useState('');
  const [results, setResults]   = useState<RecommendResult[]>([]);
  const [loading, setLoading]   = useState(false);

  useEffect(() => {
    setCategory(prev => (categories.length && !categories.includes(prev) ? categories[0] : prev));
  }, [categories]);

  const run = async () => {
    if (!amount) return;
    setLoading(true);
    try {
      const { data } = await cardApi.recommend(category, Number(amount), merchant || undefined);
      setResults(data);
    } catch {} finally { setLoading(false); }
  };

  const RANK_COLORS = ['text-neutral', 'text-gray-300', 'text-neutral'];
  const RANK_BG     = ['bg-neutral/15 border-neutral/30', 'bg-gray-400/10 border-gray-400/20', 'bg-neutral/10 border-neutral/20'];

  return (
    <div className="card bg-gradient-to-br from-brand/5 to-transparent border border-brand/20">
      <div className="flex items-center gap-2 mb-3">
        <Wand2 size={16} className="text-brand" />
        <h3 className="font-semibold text-ink text-sm">Which card should I use?</h3>
      </div>
      {!hasCards ? (
        <p className="text-gray-500 text-xs">Add your cards below, then type a purchase here to see which card earns the most.</p>
      ) : (
        <>
          <div className="flex flex-wrap items-end gap-2 mb-3">
            <div className="flex-1 min-w-[140px]">
              <label className="stat-label block mb-1 text-2xs">Spending on</label>
              <select value={category} onChange={e => setCategory(e.target.value)} className="input-field text-xs">
                {categories.map(c => <option key={c}>{c}</option>)}
              </select>
            </div>
            <div className="flex-1 min-w-[140px]">
              <label className="stat-label block mb-1 text-2xs">Merchant / Store</label>
              <input value={merchant} onChange={e => setMerchant(e.target.value)}
                placeholder="e.g. Swiggy, Amazon, Blinkit"
                className="input-field text-xs" />
            </div>
            <div className="flex-1 min-w-[120px]">
              <label className="stat-label block mb-1 text-2xs">Amount (₹)</label>
              <input type="number" value={amount} onChange={e => setAmount(e.target.value)}
                placeholder="5000" className="input-field text-xs" onKeyDown={e => e.key === 'Enter' && run()} />
            </div>
            <button onClick={run} disabled={loading || !amount} className="btn-primary text-xs py-2 px-4">
              {loading ? '…' : 'Find Best Card'}
            </button>
          </div>

          {results.length > 0 && (() => {
            const eligibleResults = results.filter(r => r.eligible !== false);
            const ineligibleResults = results.filter(r => r.eligible === false);
            const noneEligible = eligibleResults.length === 0 && ineligibleResults.length > 0;

            return (
              <div className="space-y-2">
                {/* No eligible cards warning */}
                {noneEligible && (
                  <div className="flex items-start gap-3 p-4 rounded-lg bg-bear/10 border border-bear/30">
                    <AlertTriangle size={20} className="text-bear shrink-0 mt-0.5" />
                    <div>
                      <p className="text-sm font-semibold text-bear mb-1">None of your saved cards are eligible for this transaction.</p>
                      <p className="text-2xs text-gray-400">
                        {category === 'UPI'
                          ? 'UPI credit card payments require a RuPay-enabled card. Consider adding a RuPay credit card (e.g. IDFC First WOW, Tata Neu HDFC, Kiwi, AU LIT) to use for UPI.'
                          : 'None of your cards support this payment method or merchant. See details below.'}
                      </p>
                    </div>
                  </div>
                )}

                {/* Eligible cards ranked */}
                {eligibleResults.map((r, i) => {
                  const rank = i + 1;
                  const isTop3 = rank <= 3;
                  const isFirst = rank === 1;
                  return (
                    <div key={r.cardId ?? r.cardName}
                      className={`rounded-lg overflow-hidden ${
                        isFirst
                          ? 'bg-gradient-to-r from-yellow-400/10 via-yellow-400/5 to-transparent border border-neutral/30 ring-1 ring-yellow-400/20'
                          : isTop3
                            ? `border ${RANK_BG[Math.min(i, 2)]}`
                            : 'bg-surface-hover'
                      }`}>
                      <div className="flex items-start gap-3 p-3">
                        {isTop3 ? (
                          <div className={`shrink-0 w-9 h-9 rounded-full flex items-center justify-center font-bold text-sm ${RANK_COLORS[Math.min(i, 2)]} bg-surface/60`}>
                            #{rank}
                          </div>
                        ) : (
                          <div className="shrink-0 w-9 h-9 rounded-full flex items-center justify-center text-xs text-gray-600 bg-surface/40">
                            #{rank}
                          </div>
                        )}
                        <div className="flex-1 min-w-0">
                          <div className="flex items-center gap-2 mb-0.5">
                            <span className={`text-xs font-semibold ${isFirst ? 'text-neutral' : 'text-ink'}`}>{r.cardName}</span>
                            <span className="text-2xs text-gray-600">{r.issuer}</span>
                            {r.network && <span className="text-2xs text-gray-700">{r.network}</span>}
                            {isFirst && (
                              <span className="text-2xs bg-neutral/20 text-neutral px-1.5 py-0.5 rounded font-medium flex items-center gap-1">
                                <Sparkles size={16} /> TOP PICK
                              </span>
                            )}
                          </div>
                          <p className="text-2xs text-gray-400 whitespace-pre-line">{r.reason}</p>
                        </div>
                        <div className="text-right shrink-0 ml-2">
                          <div className={`font-bold font-mono ${isFirst ? 'text-lg text-neutral' : isTop3 ? 'text-base text-ink' : 'text-sm text-gray-300'}`}>
                            {maskText(fmtINR(r.expectedReward))}
                          </div>
                          <div className="text-2xs text-gray-600">{r.rewardRate}% back</div>
                        </div>
                      </div>
                    </div>
                  );
                })}

                {/* Ineligible cards section */}
                {ineligibleResults.length > 0 && (
                  <>
                    {eligibleResults.length > 0 && (
                      <div className="flex items-center gap-2 pt-2">
                        <div className="flex-1 border-t border-surface-border/50" />
                        <span className="text-2xs text-gray-600 flex items-center gap-1"><Ban size={16} /> Not eligible</span>
                        <div className="flex-1 border-t border-surface-border/50" />
                      </div>
                    )}
                    {ineligibleResults.map(r => (
                      <div key={r.cardId ?? r.cardName}
                        className="rounded-lg bg-surface-hover/50 border border-surface-border/30 opacity-60">
                        <div className="flex items-start gap-3 p-3">
                          <div className="shrink-0 w-9 h-9 rounded-full flex items-center justify-center bg-bear/10">
                            <Ban size={16} className="text-bear/60" />
                          </div>
                          <div className="flex-1 min-w-0">
                            <div className="flex items-center gap-2 mb-0.5">
                              <span className="text-xs font-medium text-gray-500">{r.cardName}</span>
                              <span className="text-2xs text-gray-700">{r.issuer}</span>
                              {r.network && <span className="text-2xs text-gray-700">{r.network}</span>}
                            </div>
                            <p className="text-2xs text-bear/80">{r.ineligibilityNote || r.reason}</p>
                          </div>
                        </div>
                      </div>
                    ))}
                  </>
                )}
              </div>
            );
          })()}
        </>
      )}
    </div>
  );
}

/* ── Individual card tile ── */
const FLAG_STYLE: Record<string, string> = {
  ALERT: 'bg-bear/10 border-bear/30 text-bear',
  WARN:  'bg-neutral/10 border-neutral/30 text-neutral',
  INFO:  'bg-surface-hover border-surface-border text-gray-400',
};

/** The latest statement read from email: its figures, anything the bank charged or that looks unusual, and a button to copy it onto the card. */
function StatementPanel({ card, onApplied }: { card: CardResponse; onApplied: () => void }) {
  const maskText = useMaskedText();
  const [st, setSt] = useState<CardStatement | null>(null);
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    cardApi.statements(card.id).then(r => {
      if (!live) return;
      const latest = [...r.data].sort((a, b) =>
        (b.statementDate ?? b.dueDate ?? '').localeCompare(a.statementDate ?? a.dueDate ?? ''))[0];
      setSt(latest ?? null);
    }).catch(() => { if (live) setSt(null); });
    return () => { live = false; };
  }, [card.id, card.currentDue, card.creditLimit]);

  if (!st) return null;

  const differs = (st.creditLimit != null && st.creditLimit !== card.creditLimit)
    || st.totalDue !== card.currentDue
    || (st.dueDate != null && st.dueDate !== card.currentDueDate)
    || (!card.lastFour && !!st.cardLastFour);
  const used = st.creditLimit && st.creditLimit > 0 ? Math.round((st.totalDue / st.creditLimit) * 100) : null;

  const apply = async () => {
    setBusy(true); setMsg(null);
    try {
      const r = await cardApi.applyStatement(card.id, st.id);
      setMsg(r.data.changes.length ? `Updated: ${r.data.changes.join(' · ')}` : 'Card already matches this statement.');
      onApplied();
    } catch { setMsg('Could not update the card.'); }
    finally { setBusy(false); }
  };

  return (
    <div className="mb-2 border border-surface-border/60 rounded p-2 space-y-1.5">
      <div className="flex items-center justify-between text-2xs">
        <span className="text-gray-500">Statement{st.statementDate ? ` · ${st.statementDate}` : ''}</span>
        <span className="font-mono text-gray-300">{maskText(fmtINR(st.totalDue))}
          {st.minimumDue != null && <span className="text-gray-500"> (min {maskText(fmtINR(st.minimumDue))})</span>}</span>
      </div>
      {(st.creditLimit != null || st.dueDate) && (
        <div className="flex items-center justify-between text-2xs text-gray-500">
          <span>{st.dueDate ? `Due ${st.dueDate}` : ''}</span>
          {st.creditLimit != null && (
            <span>Limit {maskText(fmtINR(st.creditLimit))}{used != null && ` · ${used}% of limit`}</span>
          )}
        </div>
      )}
      {st.tally && st.tally.lines > 0 && (
        <div className="text-2xs text-gray-500">
          {st.tally.lines} line{st.tally.lines === 1 ? '' : 's'} · {st.tally.matched} already in expenses
          {st.tally.added > 0 && <> · <span className="text-brand-light">{st.tally.added} added from statement</span></>}
          {st.tally.missing > 0 && <> · <span className="text-neutral">{st.tally.missing} not in expenses</span></>}
        </div>
      )}
      {st.flags.length > 0 ? (
        <ul className="space-y-1">
          {st.flags.map((f, i) => (
            <li key={i} className={`text-2xs border rounded px-1.5 py-1 flex gap-1.5 ${FLAG_STYLE[f.severity] ?? FLAG_STYLE.INFO}`}>
              <AlertTriangle size={16} className="shrink-0 mt-0.5" />
              <span><span className="font-medium">{f.title}</span>{f.detail ? <span className="opacity-80"> — {f.detail}</span> : null}</span>
            </li>
          ))}
        </ul>
      ) : (
        <p className="text-2xs text-bull">No bank charges or unusual activity found on this statement.</p>
      )}
      <div className="flex items-center gap-2">
        <button onClick={apply} disabled={busy}
          className={`text-2xs px-2 py-0.5 rounded border ${differs ? 'border-brand text-brand hover:bg-brand/10' : 'border-surface-border text-gray-500'}`}>
          {busy ? 'Updating…' : 'Update card from statement'}
        </button>
        {msg && <span className="text-2xs text-gray-400">{msg}</span>}
      </div>
    </div>
  );
}

function CardTile({ card, categories, onDelete, onPoints }: { card: CardResponse; categories: string[]; onDelete: () => void; onPoints: () => void }) {
  const confirm = useConfirm();
  const maskText = useMaskedText();
  const [expanded, setExpanded] = useState(false);
  const [editing, setEditing]   = useState(false);
  const topCats = Object.entries(card.rewardRates || {}).sort((a, b) => b[1] - a[1]).slice(0, 3);

  return (
    <div className="rounded-xl overflow-hidden border border-surface-border bg-surface-card">
      <div className="p-3 pb-0">
        <CardFace name={card.name} issuer={card.issuer} network={card.network} lastFour={card.lastFour}>
          <div className="flex items-center gap-2 shrink-0">
            <button onClick={() => setEditing(true)} title="Edit card" aria-label="Edit card" className="hit-target p-1 rounded bg-black/20 hover:bg-black/40"><Pencil size={16} /></button>
            <button onClick={async () => { if (await confirm({ title: `Remove ${card.name}?`, confirmLabel: 'Remove' })) onDelete(); }} title="Remove card" aria-label="Remove card" className="hit-target p-1 rounded bg-black/20 hover:bg-black/40"><Trash2 size={16} /></button>
          </div>
        </CardFace>
      </div>
      <div className="p-3">
        <button onClick={() => setEditing(true)}
          className="w-full flex items-center justify-between rounded-lg border border-neutral/25 bg-neutral/5 px-3 py-2 mb-2 hover:bg-neutral/10 text-left">
          <span className="flex items-center gap-2">
            <Gift size={16} className="text-neutral" />
            <span>
              <span className="block text-sm font-mono text-ink">{maskText(card.pointsBalance.toLocaleString('en-IN'))} points</span>
              <span className="block text-2xs text-gray-500">worth about {maskText(fmtINR(card.pointsCashValue))}</span>
            </span>
          </span>
          <span className="text-2xs text-brand-light flex items-center gap-1"><Pencil size={16} /> Update points</span>
        </button>
        {card.currentDue != null && card.currentDue > 0 && (
          <div className="flex items-center justify-between mb-2 bg-bear/10 border border-bear/20 rounded px-2 py-1">
            <span className="text-2xs text-bear font-medium">Bill due{card.currentDueDate ? ` by ${card.currentDueDate}` : ''}</span>
            <span className="text-xs font-mono font-bold text-bear">{maskText(fmtINR(card.currentDue))}</span>
          </div>
        )}
        <StatementPanel card={card} onApplied={onPoints} />
        {card.bestFor && (
          <div className="flex gap-1.5 mb-2">
            <TrendingUp size={16} className="text-brand shrink-0 mt-0.5" />
            <p className="text-2xs text-gray-400"><span className="text-gray-500">Best for:</span> {card.bestFor}</p>
          </div>
        )}
        {topCats.length > 0 && (
          <div className="flex flex-wrap gap-1 mb-2">
            {topCats.map(([cat, rate]) => (
              <span key={cat} className="text-2xs bg-surface-hover px-1.5 py-0.5 rounded text-gray-300">
                {cat} <span className="text-bull font-mono">{rate}%</span>
              </span>
            ))}
          </div>
        )}
        {card.benefits && (
          <button onClick={() => setExpanded(e => !e)} className="text-2xs text-gray-500 flex items-center gap-0.5">
            Benefits {expanded ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
          </button>
        )}
        {expanded && card.benefits && (
          <ul className="mt-2 space-y-1 border-t border-surface-border/40 pt-2">
            {card.benefits.split('\n').map((b, i) => (
              <li key={i} className="text-2xs text-gray-400 flex gap-1.5"><span className="text-brand">▸</span>{b}</li>
            ))}
          </ul>
        )}
      </div>
      {editing && createPortal(<EditCardModal card={card} categories={categories} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); onPoints(); }} />, document.body)}
    </div>
  );
}

/** Every detail of a card in one place: the points balance, points just earned, fees, dates and reward rates. */
function EditCardModal({ card, categories, onClose, onSaved }: {
  card: CardResponse; categories: string[]; onClose: () => void; onSaved: () => void;
}) {
  const [f, setF] = useState({
    name: card.name, issuer: card.issuer, network: card.network, lastFour: card.lastFour ?? '',
    annualFee: String(card.annualFee ?? ''), pointValue: String(card.pointValue ?? ''),
    creditLimit: card.creditLimit != null ? String(card.creditLimit) : '',
    billingDay: card.billingDay != null ? String(card.billingDay) : '', dueDay: card.dueDay != null ? String(card.dueDay) : '',
    points: String(card.pointsBalance), earned: '', earnedNote: '',
  });
  const [rates, setRates] = useState<Record<string, string>>(
    Object.fromEntries(Object.entries(card.rewardRates || {}).map(([k, v]) => [k, String(v)])));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF(x => ({ ...x, [k]: e.target.value }));
  const num = (v: string) => (v.trim() === '' ? undefined : Number(v));
  const day = (v: string) => { const n = num(v); return n != null && n >= 1 && n <= 31 ? n : undefined; };

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  const save = async () => {
    setSaving(true); setError(null);
    try {
      const rr: Record<string, number> = {};
      Object.entries(rates).forEach(([k, v]) => { if (v.trim() !== '' && !isNaN(Number(v))) rr[k] = Number(v); });
      await cardApi.update(card.id, {
        name: f.name.trim() || undefined, issuer: f.issuer, network: f.network,
        lastFour: f.lastFour.replace(/\D/g, '').slice(0, 4) || undefined,
        annualFee: num(f.annualFee), pointValue: num(f.pointValue), creditLimit: num(f.creditLimit),
        billingDay: day(f.billingDay), dueDay: day(f.dueDay),
        rewardRates: Object.keys(rr).length ? rr : undefined,
      });
      // Points go through the rewards ledger, so every change is kept in the card's history.
      const balance = num(f.points);
      if (balance != null && balance !== card.pointsBalance) await cardApi.updatePoints(card.id, Math.max(0, Math.round(balance)));
      const earned = num(f.earned);
      if (earned != null && earned > 0) await cardApi.earnPoints(card.id, Math.round(earned), f.earnedNote.trim() || undefined);
      onSaved();
    } catch (e: unknown) {
      const msg = (e as { response?: { data?: { message?: string } } })?.response?.data?.message;
      setError(`Could not save${msg ? `: ${msg}` : '.'}`);
    } finally { setSaving(false); }
  };

  const field = (label: string, el: React.ReactNode, hint?: string) => (
    <label className="block text-2xs text-gray-500">{label}{el}{hint && <span className="block text-gray-600 mt-0.5">{hint}</span>}</label>
  );
  const cats = Array.from(new Set([...categories, ...Object.keys(card.rewardRates || {})]));

  return (
    <ModalShell onClose={onClose} ariaLabel="Edit card" size="lg">
      <div className="flex flex-col flex-1 min-h-0 overflow-y-auto">
        <div className="row-split p-4 border-b border-surface-border">
          <h3 className="text-ink font-bold text-sm">Edit card</h3>
          <button aria-label="Close" onClick={onClose} className="btn-icon text-gray-500 hover:text-ink"><X size={20} /></button>
        </div>
        <div className="p-4 space-y-4 overflow-y-auto">
          <div className="max-w-xs mx-auto">
            <CardFace name={f.name || card.name} issuer={f.issuer} network={f.network} lastFour={f.lastFour || null} />
          </div>

          <div className="rounded-lg border border-neutral/25 bg-neutral/5 p-3 space-y-2">
            <div className="text-xs text-ink font-semibold flex items-center gap-1.5"><Gift size={16} className="text-neutral" /> Reward points</div>
            <div className="grid grid-cols-2 gap-2">
              {field('Points balance now', <input type="number" min={0} value={f.points} onChange={set('points')} className="input-field text-xs mt-1 w-full" />, 'As shown in your bank app or statement')}
              {field('Value of 1 point (₹)', <input type="number" step="0.01" min={0} value={f.pointValue} onChange={set('pointValue')} className="input-field text-xs mt-1 w-full" />)}
            </div>
            <div className="grid grid-cols-2 gap-2">
              {field('Or add points just earned', <input type="number" min={0} value={f.earned} onChange={set('earned')} placeholder="e.g. 500" className="input-field text-xs mt-1 w-full" />)}
              {field('Note (optional)', <input value={f.earnedNote} onChange={set('earnedNote')} placeholder="Welcome bonus" maxLength={200} className="input-field text-xs mt-1 w-full" />)}
            </div>
          </div>

          <div className="grid grid-cols-2 gap-2">
            {field('Card name', <input value={f.name} onChange={set('name')} className="input-field text-xs mt-1 w-full" />)}
            {field('Last 4 digits', <input value={f.lastFour} inputMode="numeric" onChange={e => setF(x => ({ ...x, lastFour: e.target.value.replace(/\D/g, '').slice(0, 4) }))} className="input-field text-xs mt-1 w-full" />)}
            {field('Bank', <select value={f.issuer} onChange={set('issuer')} className="input-field text-xs mt-1 w-full">{Array.from(new Set([f.issuer, ...ISSUERS])).map(i => <option key={i}>{i}</option>)}</select>)}
            {field('Network', <select value={f.network} onChange={set('network')} className="input-field text-xs mt-1 w-full">{Array.from(new Set([f.network, 'Visa', 'Mastercard', 'RuPay', 'Amex', 'Diners', 'Other'])).map(n => <option key={n}>{n}</option>)}</select>)}
            {field('Annual fee (₹)', <input type="number" min={0} value={f.annualFee} onChange={set('annualFee')} className="input-field text-xs mt-1 w-full" />)}
            {field('Credit limit (₹)', <input type="number" min={0} value={f.creditLimit} onChange={set('creditLimit')} className="input-field text-xs mt-1 w-full" />)}
            {field('Statement day', <input type="number" min={1} max={31} value={f.billingDay} onChange={set('billingDay')} placeholder="1–31" className="input-field text-xs mt-1 w-full" />)}
            {field('Payment due day', <input type="number" min={1} max={31} value={f.dueDay} onChange={set('dueDay')} placeholder="1–31" className="input-field text-xs mt-1 w-full" />)}
          </div>

          {cats.length > 0 && (
            <div>
              <div className="text-2xs text-gray-500 mb-1.5">Reward rate by spend type (% back)</div>
              <div className="grid grid-cols-2 gap-1.5">
                {cats.map(cat => (
                  <div key={cat} className="flex items-center gap-1">
                    <span className="text-2xs text-gray-400 flex-1 truncate">{cat}</span>
                    <input type="number" step="0.1" min={0} value={rates[cat] ?? ''} onChange={e => setRates(r => ({ ...r, [cat]: e.target.value }))}
                      placeholder="%" className="input-field text-2xs w-16 py-0.5" />
                  </div>
                ))}
              </div>
            </div>
          )}
          {error && <p className="text-xs text-bear">{error}</p>}
        </div>
        <div className="flex gap-2 p-4 border-t border-surface-border">
          <button onClick={save} disabled={saving} className="btn-primary text-xs py-2 flex-1">{saving ? 'Saving…' : 'Save changes'}</button>
          <button onClick={onClose} className="btn-ghost text-xs py-2 flex-1">Cancel</button>
        </div>
      </div>
    </ModalShell>
  );
}

/* ── Add card form ── */
function AddCardForm({ catalog, categories, onDone, onCancel }:
  { catalog: CatalogEntry[]; categories: string[]; onDone: () => void; onCancel: () => void }) {
  const [mode, setMode] = useState<'catalog' | 'custom'>('catalog');
  const [selected, setSelected] = useState('');
  const [lastFour, setLastFour] = useState('');
  const [points, setPoints]     = useState('');
  const [saving, setSaving]     = useState(false);

  // custom
  const [name, setName]       = useState('');
  const [issuer, setIssuer]   = useState('HDFC');
  const [network, setNetwork] = useState('Visa');
  const [rates, setRates]     = useState<Record<string, string>>({});

  const chosen = catalog.find(c => c.name === selected);
  const preview = mode === 'catalog'
    ? (chosen ? { name: chosen.name, issuer: chosen.issuer, network: chosen.network } : null)
    : (name ? { name, issuer, network } : null);

  const submit = async () => {
    setSaving(true);
    try {
      if (mode === 'catalog') {
        if (!selected) return;
        await cardApi.add({ catalogName: selected, lastFour, pointsBalance: points ? Number(points) : 0 });
      } else {
        if (!name) return;
        const rr: Record<string, number> = {};
        Object.entries(rates).forEach(([k, v]) => { if (v) rr[k] = Number(v); });
        await cardApi.add({ name, issuer, network, lastFour, pointsBalance: points ? Number(points) : 0, rewardRates: rr });
      }
      onDone();
    } catch {} finally { setSaving(false); }
  };

  return (
    <div className="bg-surface-hover rounded-lg p-3 mb-4 border border-surface-border">
      <div className="max-w-xs mx-auto mb-3">
        <CardFace name={preview?.name ?? 'Your new card'} issuer={preview?.issuer ?? 'Choose a card'} network={preview?.network ?? 'Visa'} lastFour={lastFour || null} />
      </div>
      <div className="flex gap-2 mb-3">
        <button onClick={() => setMode('catalog')} className={`text-xs px-3 py-1 rounded ${mode === 'catalog' ? 'bg-brand-dark text-white' : 'text-gray-400'}`}>From Catalog</button>
        <button onClick={() => setMode('custom')} className={`text-xs px-3 py-1 rounded ${mode === 'custom' ? 'bg-brand-dark text-white' : 'text-gray-400'}`}>Custom</button>
      </div>

      {mode === 'catalog' ? (
        <div className="space-y-2">
          <select value={selected} onChange={e => setSelected(e.target.value)} className="input-field text-xs w-full">
            <option value="">Choose a card…</option>
            {catalog.map(c => <option key={c.name} value={c.name}>{c.name} ({c.issuer})</option>)}
          </select>
          {chosen && (
            <div className="bg-surface rounded p-2 text-2xs text-gray-400">
              <p className="text-gray-300 mb-1">Best for: {chosen.bestFor}</p>
              <ul className="space-y-0.5">{chosen.benefits.slice(0, 3).map((b, i) => <li key={i}>▸ {b}</li>)}</ul>
            </div>
          )}
        </div>
      ) : (
        <div className="space-y-2">
          <div className="grid grid-cols-3 gap-2">
            <input value={name} onChange={e => setName(e.target.value)} placeholder="Card name" className="input-field text-xs" />
            <select value={issuer} onChange={e => setIssuer(e.target.value)} className="input-field text-xs">
              {ISSUERS.map(i => <option key={i}>{i}</option>)}
            </select>
            <select value={network} onChange={e => setNetwork(e.target.value)} className="input-field text-xs">
              {['Visa', 'Mastercard', 'RuPay', 'Amex', 'Diners', 'Other'].map(n => <option key={n}>{n}</option>)}
            </select>
          </div>
          <div className="grid grid-cols-2 gap-1.5">
            {categories.map(cat => (
              <div key={cat} className="flex items-center gap-1">
                <span className="text-2xs text-gray-500 flex-1 truncate">{cat}</span>
                <input type="number" value={rates[cat] ?? ''} onChange={e => setRates(r => ({ ...r, [cat]: e.target.value }))}
                  placeholder="%" className="input-field text-2xs w-14 py-0.5" />
              </div>
            ))}
          </div>
        </div>
      )}

      <div className="grid grid-cols-2 gap-2 mt-2">
        <input value={lastFour} onChange={e => setLastFour(e.target.value.slice(0, 4))} placeholder="Last 4 digits" className="input-field text-xs" />
        <input type="number" value={points} onChange={e => setPoints(e.target.value)} placeholder="Reward points balance" className="input-field text-xs" />
      </div>

      <div className="flex gap-2 mt-3">
        <button onClick={submit} disabled={saving} className="btn-primary text-xs py-1.5 flex-1">{saving ? 'Saving…' : 'Add Card'}</button>
        <button onClick={onCancel} className="btn-ghost text-xs py-1.5 flex-1">Cancel</button>
      </div>
    </div>
  );
}
