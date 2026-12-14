import { useEffect, useMemo, useState, useCallback } from 'react';
import { FileText, Loader2, RefreshCw, Search, CheckCircle2, PlusCircle, AlertCircle, Undo2, ArrowDownLeft } from 'lucide-react';
import { cardApi } from '../../api/card';
import type { CardResponse, CardStatement, StatementDetail, StatementLine, LineStatus } from '../../api/card';
import { useMaskedText } from '../../hooks/useMasked';
import { gmailApi } from '../../api/gmail';
import type { PendingPdf } from '../../api/gmail';

const fmtINR = (n: number | null | undefined) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);
const fmtINR2 = (n: number | null | undefined) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(n || 0);

const STATUS: Record<LineStatus, { label: string; cls: string; hint: string }> = {
  MATCHED: { label: 'In expenses', cls: 'pill-bull', hint: 'Already recorded by an earlier sync (usually the card alert).' },
  ADDED:   { label: 'Added from statement', cls: 'pill-info', hint: 'No earlier sync had this charge, so it was added to your expenses.' },
  MISSING: { label: 'Not in expenses', cls: 'pill-neutral', hint: 'No matching expense, and no date to book it on. Add it yourself.' },
  IGNORED: { label: 'Removed', cls: 'pill-muted', hint: 'You took this charge out of your expenses.' },
  CREDIT:  { label: 'Payment / refund', cls: 'pill-muted', hint: 'Money back onto the card — not an expense.' },
};

type Filter = 'ALL' | 'DEBITS' | 'CREDITS' | 'ADDED' | 'MISSING';

/**
 * Every statement read for a card, with its transactions. Each charge is ticked off against the
 * expenses already on record; charges no earlier sync caught are added to expenses from the
 * statement (and can be taken back out). Payments and refunds are listed but never counted.
 */
// Flags a statement line that is a card-bill payment (money paid TO the card — not income, not
// spending) or a recurring subscription. Matched on the merchant text the statement gives us.
const BILL_RE = /(payment (received|thank)|thank you|bbps|bill ?pay|autopay|auto debit|\bneft\b|\bimps\b|\bupi\b.*payment|cc payment|repayment|card payment)/i;
const SUBSCRIPTION_RE = /(netflix|spotify|prime video|amazon prime|hotstar|jiocinema|sony ?liv|zee5|youtube (premium|music)|google (one|play|youtube)|apple\.com\/bill|itunes|icloud|openai|chatgpt|anthropic|claude\.ai|midjourney|notion|canva|adobe|microsoft 365|office 365|linkedin|github|dropbox|zoom|audible|kindle unlimited|cult\.?fit|gaana|wynk|medium\.com|duolingo|coursera|udemy|swiggy one|zomato gold|times prime|tinder|bumble)/i;
type LineTag = 'BILL' | 'SUBSCRIPTION' | null;
function lineTag(l: { merchant: string | null; debit: boolean; evidence: string | null }): LineTag {
  const text = `${l.merchant ?? ''} ${l.evidence ?? ''}`;
  if (!l.debit && BILL_RE.test(text)) return 'BILL';
  if (l.debit && SUBSCRIPTION_RE.test(text)) return 'SUBSCRIPTION';
  return null;
}

export function CardStatementsSection({ cards, refreshKey, onFetched }: { cards: CardResponse[]; refreshKey?: number; onFetched?: () => void }) {
  const maskText = useMaskedText();
  const [cardId, setCardId] = useState<number | null>(cards[0]?.id ?? null);
  const [statements, setStatements] = useState<CardStatement[]>([]);
  const [statementId, setStatementId] = useState<number | null>(null);
  const [detail, setDetail] = useState<StatementDetail | null>(null);
  const [loading, setLoading] = useState(false);
  const [busy, setBusy] = useState<number | 'tally' | null>(null);
  const [filter, setFilter] = useState<Filter>('ALL');
  const [q, setQ] = useState('');
  const [msg, setMsg] = useState<string | null>(null);
  const [pending, setPending] = useState<PendingPdf[]>([]);
  const [lockedKey, setLockedKey] = useState(0);
  const [statementsKey, setStatementsKey] = useState(0);
  const [fetching, setFetching] = useState(false);

  const fetchFromGmail = async () => {
    setFetching(true); setMsg(null);
    try {
      const { data } = await gmailApi.backfillCardStatements();
      setMsg(data.error ?? `Card statement emails read: ${data.imported} imported, ${data.skipped} already read or skipped`
        + `${data.failed ? `, ${data.failed} failed` : ''}. New cards found in them are offered above.`);
      setStatementsKey(k => k + 1); setLockedKey(k => k + 1); onFetched?.();
    } catch {
      setMsg('Could not fetch statements from Gmail — try again in a minute.');
    } finally { setFetching(false); }
  };

  useEffect(() => {
    if (cardId == null || !cards.some(c => c.id === cardId)) setCardId(cards[0]?.id ?? null);
  }, [cards, cardId]);

  useEffect(() => {
    if (cardId == null) { setStatements([]); return; }
    cardApi.statements(cardId).then(r => {
      const sorted = [...r.data].sort((a, b) => (b.statementDate ?? b.dueDate ?? '').localeCompare(a.statementDate ?? a.dueDate ?? ''));
      setStatements(sorted);
      setStatementId(sorted[0]?.id ?? null);
    }).catch(() => setStatements([]));
  }, [cardId, refreshKey, statementsKey]);

  // This card's statement PDFs that no saved password opened, matched by the card's name in the subject.
  useEffect(() => {
    gmailApi.getPendingPdfs().then(r => setPending(r.data)).catch(() => setPending([]));
  }, [lockedKey]);
  const locked = useMemo(() => {
    const card = cards.find(c => c.id === cardId);
    if (!card) return [];
    const issuer = (card.issuer ?? '').toLowerCase();
    const own = (card.name ?? '').toLowerCase().replace(issuer, '').replace(/\bbank\b/g, '').trim();
    return pending.filter(p => (p.status === 'PASSWORD_FAILED' || p.status === 'NEEDS_PASSWORD')
      && /credit card/i.test(p.subject ?? '')
      && (own ? (p.subject ?? '').toLowerCase().includes(own) : (p.subject ?? '').toLowerCase().includes(issuer)));
  }, [pending, cards, cardId]);

  const loadDetail = useCallback(() => {
    if (cardId == null || statementId == null) { setDetail(null); return; }
    setLoading(true);
    cardApi.statement(cardId, statementId).then(r => setDetail(r.data)).catch(() => setDetail(null)).finally(() => setLoading(false));
  }, [cardId, statementId]);
  useEffect(() => { loadDetail(); }, [loadDetail]);

  // At least the last two months of statements are always listed; older ones on request.
  const [showOlder, setShowOlder] = useState(false);
  const { recent, older } = useMemo(() => {
    const cutoff = new Date();
    cutoff.setMonth(cutoff.getMonth() - 2);
    const since = cutoff.toISOString().slice(0, 10);
    const inWindow = statements.filter(s => (s.statementDate ?? s.dueDate ?? '') >= since);
    const recent = inWindow.length >= 2 ? inWindow : statements.slice(0, 2);
    return { recent, older: statements.filter(s => !recent.includes(s)) };
  }, [statements]);
  const dueText = (n: number) => n < 0 ? `${maskText(fmtINR(-n))} credit` : n === 0 ? 'nothing due' : maskText(fmtINR(n));

  const lines = useMemo(() => detail?.lines ?? [], [detail]);
  const shown = useMemo(() => lines.filter(l => {
    if (filter === 'DEBITS' && !l.debit) return false;
    if (filter === 'CREDITS' && l.debit) return false;
    if (filter === 'ADDED' && l.status !== 'ADDED') return false;
    if (filter === 'MISSING' && l.status !== 'MISSING' && l.status !== 'IGNORED') return false;
    if (q && !(l.merchant ?? '').toLowerCase().includes(q.toLowerCase())) return false;
    return true;
  }), [lines, filter, q]);

  const flagged = useMemo(() => {
    const bills = lines.filter(l => lineTag(l) === 'BILL');
    const subs = lines.filter(l => lineTag(l) === 'SUBSCRIPTION');
    return { bills, subs,
      billTotal: bills.reduce((t, l) => t + l.amount, 0), subTotal: subs.reduce((t, l) => t + l.amount, 0) };
  }, [lines]);

  const byCategory = useMemo(() => {
    const m = new Map<string, number>();
    lines.filter(l => l.debit).forEach(l => m.set(l.category || 'Other', (m.get(l.category || 'Other') ?? 0) + l.amount));
    return [...m.entries()].sort((a, b) => b[1] - a[1]).slice(0, 6);
  }, [lines]);
  const topMerchants = useMemo(() => {
    const m = new Map<string, { amt: number; n: number }>();
    lines.filter(l => l.debit).forEach(l => {
      const k = (l.merchant || 'Unknown').trim();
      const v = m.get(k) ?? { amt: 0, n: 0 };
      m.set(k, { amt: v.amt + l.amount, n: v.n + 1 });
    });
    return [...m.entries()].sort((a, b) => b[1].amt - a[1].amt).slice(0, 5);
  }, [lines]);

  const act = async (line: StatementLine, action: 'add' | 'remove') => {
    if (cardId == null) return;
    setBusy(line.id); setMsg(null);
    try { setDetail((await cardApi.lineAction(cardId, line.id, action)).data); }
    catch (e: any) { setMsg(e?.response?.data?.message ?? 'Could not update that line.'); }
    finally { setBusy(null); }
  };
  const retally = async () => {
    if (cardId == null || statementId == null) return;
    setBusy('tally'); setMsg(null);
    try {
      const before = detail?.statement.tally?.added ?? 0;
      const r = (await cardApi.tally(cardId, statementId)).data;
      setDetail(r);
      const added = (r.statement.tally?.added ?? 0) - before;
      setMsg(added > 0 ? `${added} more charge${added > 1 ? 's' : ''} added to expenses.` : 'Everything on this statement is accounted for.');
    } catch { setMsg('Could not re-check this statement.'); }
    finally { setBusy(null); }
  };

  const seed = async () => {
    if (cardId == null || statementId == null) return;
    setBusy('tally'); setMsg(null);
    try {
      const r = (await cardApi.seedStatement(cardId, statementId)).data;
      setDetail(r);
      setMsg(r.statement.tally
        ? `${r.statement.tally.lines} transaction${r.statement.tally.lines === 1 ? '' : 's'} read from the statement; ${r.statement.tally.added} missing from your expenses ${r.statement.tally.added === 1 ? 'was' : 'were'} added.`
        : 'The earlier read of this statement has no transaction lines to use. Use Full resync on the Data Sync panel to read it again.');
    } catch { setMsg('Could not read this statement\'s transactions.'); }
    finally { setBusy(null); }
  };

  if (cards.length === 0) return null;
  const t = detail?.statement.tally;
  const maxCat = byCategory[0]?.[1] ?? 1;

  return (
    <div className="card space-y-3">
      <div className="flex items-center justify-between gap-2 flex-wrap">
        <div className="flex items-center gap-2">
          <FileText size={16} className="text-brand" />
          <h3 className="font-semibold text-ink text-sm">Statements &amp; transactions</h3>
        </div>
        <div className="flex gap-2 flex-wrap">
          <button className="btn-secondary text-xs py-1 px-2 flex items-center gap-1" disabled={fetching} onClick={fetchFromGmail}
            title="The regular sync looks back 14 days; this reads every card statement email of the last 2½ months">
            {fetching ? <Loader2 size={16} className="animate-spin" /> : <RefreshCw size={16} />} Fetch last 2 months
          </button>
          <select className="input-field text-xs py-1" value={cardId ?? ''} onChange={e => setCardId(Number(e.target.value))}>
            {cards.map(c => <option key={c.id} value={c.id}>{c.name}{c.lastFour ? ` ••${c.lastFour}` : ''}</option>)}
          </select>
        </div>
      </div>

      {statements.length > 0 && (
        <div className="space-y-1">
          <div className="text-2xs text-gray-500">
            Statements — last 2 months{older.length > 0 ? ` · ${older.length} older` : ''}
          </div>
          {(showOlder ? statements : recent).map(s => (
            <button key={s.id} onClick={() => setStatementId(s.id)}
              className={`w-full text-left rounded-lg border px-2.5 py-1.5 text-2xs flex items-center gap-3 flex-wrap ${
                s.id === statementId ? 'border-brand/60 bg-brand/[0.06]' : 'border-surface-border hover:bg-surface-hover/60'}`}>
              <span className="text-ink font-medium w-28">{s.statementDate ? `Statement ${s.statementDate}` : `Statement #${s.id}`}</span>
              <span className="text-gray-400 w-24">{s.dueDate ? `due ${s.dueDate}` : 'no due date'}</span>
              <span className="font-mono text-ink">{dueText(s.totalDue)}</span>
              {s.minimumDue != null && s.totalDue > 0 && <span className="text-gray-500">min {maskText(fmtINR(s.minimumDue))}</span>}
              <span className="text-gray-500 ml-auto">{s.tally ? `${s.tally.lines} line${s.tally.lines === 1 ? '' : 's'}` : 'no lines kept'}</span>
            </button>
          ))}
          {older.length > 0 && (
            <button className="text-2xs text-brand hover:underline" onClick={() => setShowOlder(v => !v)}>
              {showOlder ? 'Show only the last 2 months' : `Show ${older.length} older statement${older.length === 1 ? '' : 's'}`}
            </button>
          )}
        </div>
      )}

      {msg && statements.length === 0 && <div className="text-2xs text-gray-400">{msg}</div>}
      {statements.length === 0 ? (
        <div className="space-y-2 py-2">
          {locked.length > 0 ? locked.map(pdf => (
            <LockedStatement key={pdf.id} pdf={pdf} onUnlocked={() => { setLockedKey(k => k + 1); setStatementsKey(k => k + 1); }} />
          )) : (
            <p className="text-xs text-gray-500 py-2 text-center">
              No statement read for this card yet. Statements are read from your email on each sync.
            </p>
          )}
        </div>
      ) : loading && !detail ? (
        <div className="flex items-center gap-2 text-xs text-gray-500 py-4"><Loader2 size={16} className="animate-spin" /> Loading statement…</div>
      ) : detail && (
        <>
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
            <Tile label={detail.statement.totalDue < 0 ? 'Credit balance' : 'Total due'} value={maskText(fmtINR(Math.abs(detail.statement.totalDue)))}
              sub={[detail.statement.dueDate && detail.statement.totalDue > 0 ? `by ${detail.statement.dueDate}` : null,
                detail.statement.minimumDue != null && detail.statement.totalDue > 0 ? `min ${maskText(fmtINR(detail.statement.minimumDue))}` : null]
                .filter(Boolean).join(' · ') || undefined} />
            <Tile label="Charges" value={maskText(fmtINR(t?.debitTotal))} sub={t ? `${t.lines - t.credits} line${t.lines - t.credits === 1 ? '' : 's'}` : undefined} />
            <Tile label="Payments & refunds" value={maskText(fmtINR(t?.creditTotal))} sub={t ? `${t.credits} line${t.credits === 1 ? '' : 's'}` : undefined} />
            <Tile label="Tally with expenses"
              value={t ? `${t.matched + t.added}/${t.lines - t.credits}` : '—'}
              sub={t ? `${t.added} added · ${t.missing} not in expenses` : 'lines not kept for this statement'}
              tone={t && t.missing > 0 ? 'warn' : 'ok'} />
          </div>

          {!t ? (
            <div className="space-y-1.5">
              <p className="text-2xs text-gray-500">
                No transactions are listed for this statement yet. Read them from the statement and any charge missing from your
                expenses is added.
              </p>
              <button onClick={seed} disabled={busy === 'tally'} className="btn-ghost text-2xs px-2 py-1 flex items-center gap-1">
                {busy === 'tally' ? <Loader2 size={16} className="animate-spin" /> : <RefreshCw size={16} />} Read transactions from this statement
              </button>
              {msg && <div className="text-2xs text-gray-400">{msg}</div>}
            </div>
          ) : (
            <>
              {(byCategory.length > 0 || topMerchants.length > 0) && (
                <div className="grid sm:grid-cols-2 gap-3">
                  <div className="space-y-1">
                    <div className="text-2xs text-gray-500">Where the money went</div>
                    {byCategory.map(([cat, amt]) => (
                      <div key={cat} className="flex items-center gap-2 text-2xs">
                        <span className="w-24 truncate text-gray-400">{cat}</span>
                        <div className="flex-1 h-1.5 bg-surface-hover rounded"><div className="h-1.5 bg-brand rounded" style={{ width: `${(amt / maxCat) * 100}%` }} /></div>
                        <span className="font-mono text-gray-300 w-20 text-right">{maskText(fmtINR(amt))}</span>
                      </div>
                    ))}
                  </div>
                  <div className="space-y-1">
                    <div className="text-2xs text-gray-500">Top merchants</div>
                    {topMerchants.map(([m, v]) => (
                      <div key={m} className="flex items-center justify-between text-2xs">
                        <span className="truncate text-gray-400">{m}{v.n > 1 && <span className="text-gray-600"> ×{v.n}</span>}</span>
                        <span className="font-mono text-gray-300">{maskText(fmtINR(v.amt))}</span>
                      </div>
                    ))}
                  </div>
                </div>
              )}

              <div className="flex items-center gap-2 flex-wrap">
                <div className="relative">
                  <Search size={16} className="absolute left-2 top-1/2 -translate-y-1/2 text-gray-600" />
                  <input className="input-field text-xs py-1 pl-6 w-44" placeholder="Search merchant" value={q} onChange={e => setQ(e.target.value)} />
                </div>
                {(['ALL', 'DEBITS', 'CREDITS', 'ADDED', 'MISSING'] as Filter[]).map(f => (
                  <button key={f} onClick={() => setFilter(f)}
                    className={`text-2xs px-2 py-1 rounded border ${filter === f ? 'border-brand text-brand' : 'border-surface-border text-gray-500'}`}>
                    {{ ALL: 'All', DEBITS: 'Charges', CREDITS: 'Payments', ADDED: 'Added from statement', MISSING: 'Not in expenses' }[f]}
                  </button>
                ))}
                <button onClick={retally} disabled={busy === 'tally'} className="btn-ghost text-2xs px-2 py-1 flex items-center gap-1 ml-auto">
                  {busy === 'tally' ? <Loader2 size={16} className="animate-spin" /> : <RefreshCw size={16} />} Re-check with expenses
                </button>
              </div>
              {msg && <div className="text-2xs text-gray-400">{msg}</div>}

              {(flagged.bills.length > 0 || flagged.subs.length > 0) && (
                <div className="rounded-lg border border-neutral/30 bg-neutral/5 p-2.5 text-2xs text-gray-400 space-y-1">
                  {flagged.bills.length > 0 && (
                    <div>
                      <span className="pill-info text-2xs mr-1.5">Card bill payment</span>
                      {flagged.bills.length} payment{flagged.bills.length > 1 ? 's' : ''} toward this card, {maskText(fmtINR2(flagged.billTotal))} in all — money you paid to settle the card, not income or new spending.
                    </div>
                  )}
                  {flagged.subs.length > 0 && (
                    <div>
                      <span className="pill-neutral text-2xs mr-1.5">Subscription</span>
                      {flagged.subs.length} charge{flagged.subs.length > 1 ? 's' : ''} that look like subscriptions, {maskText(fmtINR2(flagged.subTotal))}: {[...new Set(flagged.subs.map(l => l.merchant ?? 'Unknown'))].slice(0, 6).join(', ')}.
                    </div>
                  )}
                </div>
              )}

              <div className="overflow-x-auto">
                <table className="w-full text-xs">
                  <thead>
                    <tr className="text-2xs text-gray-500 border-b border-surface-border">
                      <th className="text-left py-1.5 font-medium">Date</th>
                      <th className="text-left font-medium">Merchant</th>
                      <th className="text-right font-medium">Amount</th>
                      <th className="text-left font-medium pl-3">In your expenses</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {shown.map(l => {
                      const s = STATUS[l.status];
                      return (
                        <tr key={l.id} className="border-b border-surface-border/40 last:border-0" title={l.evidence ?? undefined}>
                          <td className="py-1.5 text-gray-400 whitespace-nowrap">{l.txnDate ?? '—'}</td>
                          <td className="text-ink">
                            {l.merchant ?? 'Unknown'}
                            {l.category && <span className="text-2xs text-gray-600"> · {l.category}</span>}
                            {l.currency && l.currency !== 'INR' && <span className="text-2xs text-neutral"> · {l.currency}</span>}
                            {lineTag(l) === 'BILL' && <span className="pill-info text-2xs ml-1.5" title="A payment toward this card's bill — not income and not spending">Card bill payment</span>}
                            {lineTag(l) === 'SUBSCRIPTION' && <span className="pill-neutral text-2xs ml-1.5" title="Looks like a recurring subscription">Subscription</span>}
                          </td>
                          <td className={`text-right font-mono whitespace-nowrap ${l.debit ? 'text-gray-200' : 'text-bull'}`}>
                            {!l.debit && <ArrowDownLeft size={16} className="inline mr-0.5" />}{maskText(fmtINR2(l.amount))}
                          </td>
                          <td className="pl-3">
                            <span className={`${s.cls} text-2xs`} title={s.hint}>
                              {l.status === 'MATCHED' ? <CheckCircle2 size={16} className="inline mr-1" />
                                : l.status === 'ADDED' ? <PlusCircle size={16} className="inline mr-1" />
                                : l.status === 'MISSING' ? <AlertCircle size={16} className="inline mr-1" /> : null}
                              {s.label}
                            </span>
                            {l.status === 'MATCHED' && l.expenseDescription && (
                              <span className="text-2xs text-gray-600"> {l.expenseDescription}{l.expenseDate && l.expenseDate !== l.txnDate ? ` (${l.expenseDate})` : ''}</span>
                            )}
                          </td>
                          <td className="text-right whitespace-nowrap">
                            {l.status === 'ADDED' && (
                              <button className="text-2xs text-gray-500 hover:text-bear inline-flex items-center gap-1" disabled={busy === l.id}
                                onClick={() => act(l, 'remove')} title="Take this charge back out of your expenses">
                                <Undo2 size={16} /> Undo
                              </button>
                            )}
                            {(l.status === 'MISSING' || l.status === 'IGNORED') && (
                              <button className="text-2xs text-brand hover:underline" disabled={busy === l.id} onClick={() => act(l, 'add')}>
                                Add to expenses
                              </button>
                            )}
                          </td>
                        </tr>
                      );
                    })}
                    {shown.length === 0 && (
                      <tr><td colSpan={5} className="text-center text-2xs text-gray-600 py-3">No lines match.</td></tr>
                    )}
                  </tbody>
                </table>
              </div>
            </>
          )}
        </>
      )}
    </div>
  );
}

function Tile({ label, value, sub, tone }: { label: string; value: string; sub?: string; tone?: 'ok' | 'warn' }) {
  return (
    <div className={`rounded-lg border p-2 ${tone === 'warn' ? 'border-neutral/40' : 'border-surface-border'}`}>
      <div className="text-2xs text-gray-500">{label}</div>
      <div className={`text-sm font-bold font-mono ${tone === 'warn' ? 'text-neutral' : 'text-ink'}`}>{value}</div>
      {sub && <div className="text-2xs text-gray-600">{sub}</div>}
    </div>
  );
}

/** A statement PDF the saved PAN / date of birth didn't open: its password, entered once, is saved for this bank. */
function LockedStatement({ pdf, onUnlocked }: { pdf: PendingPdf; onUnlocked: () => void }) {
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<{ ok: boolean; text: string } | null>(null);
  const unlock = async () => {
    if (!password) return;
    setBusy(true); setResult(null);
    try {
      const { data } = await gmailApi.unlockPdf(pdf.id, password);
      setResult({ ok: data.unlocked, text: data.message });
      if (data.unlocked) { setPassword(''); onUnlocked(); }
    } catch {
      setResult({ ok: false, text: 'Could not unlock it — check the password and try again.' });
    } finally { setBusy(false); }
  };
  return (
    <div className="rounded-lg border border-neutral/30 bg-neutral/5 p-2.5 space-y-1.5">
      <div className="text-xs text-ink flex items-center gap-1.5"><AlertCircle size={16} className="text-neutral" /> Statement is locked</div>
      <div className="text-2xs text-gray-500">
        {pdf.subject} — the saved PAN and date of birth did not open it.{pdf.passwordHint ? ` Hint: ${pdf.passwordHint}` : ''} Enter its
        password once; it is saved (encrypted) so later statements from this bank open on their own.
      </div>
      <div className="flex gap-2">
        <input type="password" autoComplete="off" className="input-field text-xs py-1 flex-1" placeholder="Statement PDF password"
          value={password} onChange={e => setPassword(e.target.value)} onKeyDown={e => { if (e.key === 'Enter') unlock(); }} />
        <button className="btn-primary text-xs px-3 py-1" disabled={busy || !password} onClick={unlock}>
          {busy ? <Loader2 size={16} className="animate-spin" /> : 'Unlock'}
        </button>
      </div>
      {result && <div className={`text-2xs ${result.ok ? 'text-bull' : 'text-bear'}`}>{result.text}</div>}
    </div>
  );
}
