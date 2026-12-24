import { useId, useState } from 'react';
import { Check, X, Pencil, Quote, ChevronDown, ChevronUp, StickyNote } from 'lucide-react';
import { reviewApi } from '../../api/review';
import type { EmailReviewItem } from '../../api/review';
import { EXPENSE_CATEGORIES, categoryLabel } from '../../api/expense';
import { useMaskedText } from '../../hooks/useMasked';
import { errorText } from '../../utils/dates';
import { formatDay, formatInr, parseSender } from './format';
import { confidenceInfo, isUnclassified, itemDate, kindLabel } from './reviewGrouping';

// Types the user can correct a misclassification to. Transfers are here deliberately —
// they're the most common thing a bank debit alert gets mistaken for.
const TYPES = [
  'UPI_EXPENSE', 'CARD_EXPENSE', 'NETBANKING_EXPENSE', 'ATM_WITHDRAWAL', 'AUTO_DEBIT_EXPENSE',
  'EMI_PAYMENT', 'BILL_PAYMENT', 'OTHER_EXPENSE', 'CARD_BILL_GENERATED', 'CARD_BILL_PAID',
  'STOCK_BUY', 'STOCK_SELL', 'DIVIDEND',
  'MF_SIP', 'MF_LUMPSUM', 'MF_REDEMPTION', 'MF_SWITCH',
  'FD_OPEN', 'RD_OPEN', 'SALARY', 'INTEREST_CREDIT', 'REFUND', 'RENTAL_INCOME', 'OTHER_INCOME',
  'INTERNAL_TRANSFER', 'SELF_TRANSFER', 'STATEMENT_ONLY', 'PROMOTIONAL', 'UNKNOWN',
];

const NON_BOOKING = new Set([
  'MF_SWITCH', 'REFUND', 'INTERNAL_TRANSFER', 'SELF_TRANSFER', 'STATEMENT_ONLY', 'PROMOTIONAL',
  'OTP_OR_ALERT', 'UNKNOWN',
]);

const BTN = 'inline-flex items-center gap-1 text-2xs font-semibold px-2.5 py-1.5 rounded-lg border transition-colors disabled:opacity-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-brand';

interface Props {
  item: EmailReviewItem;
  /** Other pending items of the same kind — same sender, same kind of email, same question. */
  similar: number;
  selected?: boolean;
  onToggleSelect?: () => void;
  onResolved: (alsoDecided: number) => void;
  /** Takes back something learned (a field correction, a document rule) that this item was handled by. */
  onUndoLearned?: (type: string, id: number) => Promise<unknown> | void;
}

/** What earlier answer of yours handled this item, read from the item itself: field rules the reader applied, or the rule that closed it. */
export function learnedFrom(item: EmailReviewItem): { type: string; id: number }[] {
  const found: { type: string; id: number }[] = [];
  try {
    const ids = item.extractedFields ? JSON.parse(item.extractedFields)?.learned_rules : null;
    if (Array.isArray(ids)) ids.forEach((id: unknown) => { if (typeof id === 'number') found.push({ type: 'FIELD', id }); });
  } catch { /* extracted fields are display text when they are not JSON */ }
  const doc = item.resolutionNote?.match(/Learned from your earlier answer \(document rule #(\d+)\)/);
  if (doc) found.push({ type: 'DOC_KIND', id: Number(doc[1]) });
  return found;
}

export function ReviewItemCard({ item, similar, selected = false, onToggleSelect, onResolved, onUndoLearned }: Props) {
  const maskText = useMaskedText();
  const titleId = useId();
  const [editing, setEditing] = useState(false);
  const [details, setDetails] = useState(false);
  const [noteOpen, setNoteOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const [type, setType] = useState(item.proposedType ?? 'UNKNOWN');
  const [amount, setAmount] = useState(item.amount != null ? String(item.amount) : '');
  const [date, setDate] = useState(item.transactionDate ?? '');
  const [counterparty, setCounterparty] = useState(item.counterparty ?? '');
  const [note, setNote] = useState('');
  const [category, setCategory] = useState('');
  const [remember, setRemember] = useState(true);
  const [rememberCorrection, setRememberCorrection] = useState(true);
  const [undone, setUndone] = useState(false);

  const willBook = !NON_BOOKING.has(type);
  const isExpense = type.endsWith('_EXPENSE') || type === 'EMI_PAYMENT' || type === 'BILL_PAYMENT' || type === 'ATM_WITHDRAWAL';

  const decide = async (decision: 'ACCEPT' | 'EDIT' | 'REJECT') => {
    setBusy(true); setError('');
    try {
      const res = await reviewApi.decide(item.id, {
        decision,
        correctedType: decision === 'EDIT' ? type : undefined,
        correctedAmount: decision === 'EDIT' && amount ? Number(amount) : undefined,
        correctedDate: decision === 'EDIT' && date ? date : undefined,
        correctedCounterparty: decision === 'EDIT' ? counterparty || undefined : undefined,
        // Without one, a spend approved here landed as Uncategorized.
        correctedCategory: isExpense && category ? category : undefined,
        note: note || undefined,
        rememberForSimilar: remember,
        rememberCorrection: decision === 'EDIT' ? rememberCorrection : undefined,
      });
      onResolved(Number(res.headers['x-also-decided'] ?? 0));
    } catch (e) {
      setError(errorText(e, 'Could not save that decision.'));
      setBusy(false);
    }
  };

  const conf = confidenceInfo(item);
  const sender = parseSender(item.sender);
  const day = itemDate(item);
  const unclassified = isUnclassified(item.proposedType);
  const subject = item.subject?.trim() || '(no subject)';
  const hasDetails = !!(item.reasoning || item.evidence || item.extractedFields);
  const learnedBy = learnedFrom(item);

  return (
    <article aria-labelledby={titleId}
             className={`rounded-xl border p-3 transition-[border-color,box-shadow,background-color] duration-200 ${selected ? 'border-brand/50 bg-brand/5 shadow-sm' : 'border-surface-border bg-surface-card shadow-xs hover:shadow-md hover:border-sec/30'}`}>
      <div className="flex items-start gap-2.5">
        {onToggleSelect && (
          <input type="checkbox" checked={selected} onChange={onToggleSelect}
                 aria-label={`Select: ${subject}`} className="mt-1 h-4 w-4 shrink-0 cursor-pointer accent-brand" />
        )}

        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-start justify-between gap-x-3 gap-y-1">
            <div className="flex items-center gap-1.5 flex-wrap min-w-0">
              <span className={unclassified ? 'pill-muted' : 'pill-info'}>{kindLabel(item.proposedType)}</span>
              {similar > 0 && (
                <span className="pill-muted">+<span className="font-mono tabular-nums">{similar}</span> more like this</span>
              )}
            </div>
            <div className="text-right shrink-0 ml-auto">
              {item.amount != null
                ? <div className="text-base font-semibold font-mono tabular-nums text-ink leading-tight">{maskText(formatInr(item.amount))}</div>
                : <div className="text-2xs text-gray-600">No amount read</div>}
            </div>
          </div>

          <h4 id={titleId} className="text-xs text-ink mt-1.5 truncate" title={subject}>{subject}</h4>
          <div className="text-2xs text-gray-500 flex items-center gap-x-1.5 flex-wrap mt-0.5">
            <span className="truncate max-w-[16rem]" title={sender.address || undefined}>{sender.name}</span>
            <span aria-hidden>·</span>
            <span>{day ? formatDay(day) : 'Date unknown'}</span>
            {conf.show && (
              <>
                <span aria-hidden>·</span>
                <span className={conf.low ? 'text-neutral' : 'text-gray-600'}
                      title="How sure the reader was about the type">
                  <span className="font-mono tabular-nums">{conf.percent}%</span> sure
                </span>
              </>
            )}
          </div>

          {learnedBy.length > 0 && !undone && (
            <p className="text-2xs text-brand mt-1.5">
              <span className="font-semibold">Learned from your earlier answer.</span>
              {onUndoLearned && (
                <button onClick={async () => {
                  for (const l of learnedBy) await onUndoLearned(l.type, l.id);
                  setUndone(true);
                }} className="underline ml-1.5">Undo</button>
              )}
            </p>
          )}

          {item.reviewReason && (
            <p className="text-2xs text-neutral mt-1.5"><span className="font-semibold">Why: </span>{item.reviewReason}</p>
          )}

          {details && (
            <div className="space-y-2 mt-2 border-t border-surface-border pt-2">
              {item.reasoning && <p className="text-2xs text-gray-400">{item.reasoning}</p>}
              {item.evidence && (
                <div className="flex items-start gap-1.5 text-2xs text-gray-300 bg-surface-card border border-surface-border rounded-lg px-2.5 py-2">
                  <Quote size={16} className="shrink-0 mt-0.5 text-gray-600" />
                  <span className="italic">{item.evidence}</span>
                </div>
              )}
              {item.extractedFields && (
                <pre className="text-2xs text-gray-500 font-mono bg-surface-card border border-surface-border rounded-lg p-2 overflow-x-auto">
                  {item.extractedFields}
                </pre>
              )}
            </div>
          )}

          {editing && (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2 mt-2.5 border-t border-surface-border pt-2.5">
              <select value={type} onChange={e => setType(e.target.value)} aria-label="Type"
                      className="input-field text-2xs py-1" style={{ minHeight: 30 }}>
                {TYPES.map(t => <option key={t} value={t}>{kindLabel(t)}</option>)}
              </select>
              <input value={amount} onChange={e => setAmount(e.target.value)} inputMode="decimal" placeholder="Amount" aria-label="Amount"
                     className="input-field text-2xs py-1 font-mono tabular-nums" style={{ minHeight: 30 }} />
              <input value={date} onChange={e => setDate(e.target.value)} placeholder="yyyy-mm-dd" aria-label="Date"
                     className="input-field text-2xs py-1 font-mono" style={{ minHeight: 30 }} />
              <input value={counterparty} onChange={e => setCounterparty(e.target.value)} placeholder="Merchant / payer" aria-label="Merchant or payer"
                     className="input-field text-2xs py-1" style={{ minHeight: 30 }} />
              {isExpense && (
                <select value={category} onChange={e => setCategory(e.target.value)} className="input-field text-2xs py-1 sm:col-span-2"
                        style={{ minHeight: 30 }} aria-label="Expense category">
                  <option value="">Category: decide from the merchant</option>
                  {EXPENSE_CATEGORIES.map(c => <option key={c} value={c}>{categoryLabel(c)}</option>)}
                </select>
              )}
              <label className="sm:col-span-2 flex items-start gap-1.5 text-2xs text-gray-500 cursor-pointer select-none">
                <input type="checkbox" checked={rememberCorrection} onChange={e => setRememberCorrection(e.target.checked)}
                       className="mt-0.5 accent-brand" />
                <span>Remember this correction for similar emails</span>
              </label>
              {!willBook && (
                <p className="sm:col-span-2 text-2xs text-gray-500">
                  {type.includes('TRANSFER')
                    ? 'Saved as a transfer — recorded as a judgement only, with no income or spending row created, so net worth is unaffected.'
                    : 'This type is recorded as a judgement only; no financial row is created.'}
                </p>
              )}
            </div>
          )}

          {noteOpen && (
            <input value={note} onChange={e => setNote(e.target.value)} placeholder="Note (optional)" aria-label="Note"
                   className="input-field text-2xs py-1 mt-2.5" style={{ minHeight: 30 }} />
          )}

          <div className="flex items-center gap-1.5 flex-wrap mt-2.5">
            <button onClick={() => decide(editing ? 'EDIT' : 'ACCEPT')} disabled={busy}
                    className={`${BTN} bg-bull/10 text-bull border-bull/25 hover:bg-bull/20`}>
              <Check size={16} /> {editing ? 'Save & import' : 'Accept'}
            </button>
            <button onClick={() => setEditing(e => !e)} disabled={busy} aria-pressed={editing}
                    className={`${BTN} bg-surface-hover text-gray-300 border-surface-border hover:text-ink`}>
              <Pencil size={16} /> {editing ? 'Cancel edit' : 'Edit'}
            </button>
            <button onClick={() => decide('REJECT')} disabled={busy}
                    className={`${BTN} bg-transparent text-bear border-bear/25 hover:bg-bear/10`}>
              <X size={16} /> Not a transaction
            </button>
            <span className="flex-1" />
            <button onClick={() => setNoteOpen(o => !o)} aria-expanded={noteOpen}
                    className="btn-ghost text-2xs py-1 px-2">
              <StickyNote size={16} /> Note{note && !noteOpen ? ' •' : ''}
            </button>
            {hasDetails && (
              <button onClick={() => setDetails(o => !o)} aria-expanded={details} className="btn-ghost text-2xs py-1 px-2">
                {details ? <>Less <ChevronUp size={16} /></> : <>Details <ChevronDown size={16} /></>}
              </button>
            )}
          </div>

          {!editing && (
            <label className="flex items-start gap-1.5 text-2xs text-gray-500 mt-2 cursor-pointer select-none">
              <input type="checkbox" checked={remember} onChange={e => setRemember(e.target.checked)} className="mt-0.5 accent-brand" />
              <span>
                {similar > 0
                  ? <>Do the same for the <span className="font-mono tabular-nums">{similar}</span> others like this, and future ones from this sender</>
                  : 'Do the same for future ones like this from this sender'}
              </span>
            </label>
          )}
          {error && <p role="alert" className="text-2xs text-bear mt-1.5">{error}</p>}
        </div>
      </div>
    </article>
  );
}
