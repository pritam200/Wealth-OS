import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { CheckCircle2, CreditCard, ExternalLink, HelpCircle, History as HistoryIcon, RefreshCw } from 'lucide-react';
import { cardBenefitsApi } from '../../api/cardBenefits';
import type {
  Benefit, BenefitVersion, CardBenefits, ProductBenefits, RefreshRun, RefreshStatusInfo, VerificationStatus,
} from '../../api/cardBenefits';
import { errorText } from '../../utils/dates';
import { Alert, Badge, Button, Card, EmptyState, LoadFailure, PageHeader, SectionHeader, SkeletonCard } from '../../components/shared';
import type { Tone } from '../../components/shared';
import { Select } from '../../components/shared/Field';
import { cx } from '../../components/shared/cx';

const VERIFICATION: Record<VerificationStatus, { tone: Tone; label: string; hint: string }> = {
  VERIFIED: { tone: 'bull', label: 'Verified', hint: 'Backed by a quote from an official bank document.' },
  PARTIAL: { tone: 'gold', label: 'Partly verified', hint: 'Some details are missing, or official sources disagree.' },
  UNVERIFIED: { tone: 'muted', label: 'Not verified', hint: 'Read from the bank page but not matched to an exact quote. Check with the bank.' },
  DISCONTINUED: { tone: 'bear', label: 'Discontinued', hint: 'The bank says this benefit has ended.' },
};

const CHANGE_LABEL: Record<string, { tone: Tone; label: string }> = {
  ADDED: { tone: 'bull', label: 'Added' },
  CHANGED: { tone: 'gold', label: 'Changed' },
  REMOVED: { tone: 'bear', label: 'No longer listed' },
  DISCONTINUED: { tone: 'bear', label: 'Discontinued' },
};

const titleCase = (s: string) => s.toLowerCase().replace(/_/g, ' ').replace(/^\w|\s\w/g, c => c.toUpperCase());

const when = (iso: string | null | undefined) =>
  iso ? new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit' }) : 'Never';

const changedFields = (json: string | null): string[] => {
  if (!json) return [];
  try {
    const parsed = JSON.parse(json);
    if (Array.isArray(parsed)) return parsed.map(String);
    if (parsed && typeof parsed === 'object') return Object.keys(parsed);
  } catch { /* shown as nothing rather than raw JSON */ }
  return [];
};

function groupByCategory(benefits: Benefit[]): [string, Benefit[]][] {
  const map = new Map<string, Benefit[]>();
  for (const b of benefits) {
    if (!map.has(b.benefitCategory)) map.set(b.benefitCategory, []);
    map.get(b.benefitCategory)!.push(b);
  }
  return [...map.entries()];
}

function Detail({ label, value }: { label: string; value: string | null }) {
  if (!value) return null;
  return (
    <div className="min-w-0">
      <dt className="text-xs text-gray-500">{label}</dt>
      <dd className="text-sm text-ink break-words">{value}</dd>
    </div>
  );
}

function BenefitRow({ b }: { b: Benefit }) {
  const v = VERIFICATION[b.verificationStatus] ?? VERIFICATION.UNVERIFIED;
  return (
    <li className={cx(
      'relative rounded-card border border-surface-border bg-surface-card pl-4 pr-3 py-3 space-y-2 transition-shadow hover:shadow-md',
      'before:absolute before:left-0 before:top-3 before:bottom-3 before:w-1 before:rounded-full before:bg-tone',
      b.removedAt ? 'tone-bear' : `tone-${v.tone}`,
    )}>
      <div className="flex items-start justify-between gap-3 flex-wrap">
        <div className="min-w-0">
          <p className="text-sm font-semibold text-ink">{b.benefitName}</p>
          {b.benefitValue && <p className="text-sm text-gray-300">{b.benefitValue}</p>}
        </div>
        <div className="flex items-center gap-1.5 flex-wrap" title={v.hint}>
          {b.removedAt && <Badge tone="bear">No longer listed</Badge>}
          <Badge tone={v.tone} Icon={b.verificationStatus === 'VERIFIED' ? CheckCircle2 : undefined}>{v.label}</Badge>
        </div>
      </div>
      {b.benefitDescription && <p className="text-xs text-gray-400 leading-relaxed">{b.benefitDescription}</p>}
      {b.conflictNote && <Alert tone="warning">{b.conflictNote}</Alert>}
      <dl className="grid grid-cols-1 sm:grid-cols-2 gap-x-4 gap-y-1.5">
        <Detail label="Who gets it" value={b.eligibilityRequirements} />
        <Detail label="Minimum spend" value={b.minimumSpendingRequirement} />
        <Detail label="Spend period" value={b.spendingPeriod} />
        <Detail label="How often" value={b.usageFrequency} />
        <Detail label="How to use it" value={b.redemptionProcess} />
        <Detail label="Expires" value={b.expiryDate} />
        <Detail label="Exclusions" value={b.applicableExclusions} />
      </dl>
      <p className="text-xs text-gray-500 flex items-center gap-2 flex-wrap">
        <span>Checked {when(b.lastVerifiedAt)}</span>
        {b.officialSourceUrl && (
          <a href={b.officialSourceUrl} target="_blank" rel="noopener noreferrer"
             className="inline-flex items-center gap-1 text-brand-light hover:underline">
            {b.sourceDocument || 'Official source'} <ExternalLink size={16} aria-hidden />
          </a>
        )}
      </p>
    </li>
  );
}

function ProductSection({ product }: { product: ProductBenefits }) {
  const groups = useMemo(() => groupByCategory(product.benefits), [product.benefits]);
  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2 flex-wrap">
        <h4 className="text-sm font-semibold text-ink">{product.cardName}{product.variant ? ` · ${product.variant}` : ''}</h4>
        {product.candidate && <Badge tone="gold" Icon={HelpCircle}>Possible match — not confirmed</Badge>}
        <span className="text-xs text-gray-500">Last refreshed {when(product.lastRefreshedAt)}</span>
      </div>
      {groups.length === 0 ? (
        <p className="text-sm text-gray-500">
          Nothing has been read from the bank's pages for this card yet. Use “Refresh now” to fetch it.
        </p>
      ) : groups.map(([category, items]) => (
        <section key={category} aria-label={titleCase(category)} className="space-y-2">
          <SectionHeader title={titleCase(category)} />
          <ul className="space-y-2">{items.map(b => <BenefitRow key={b.id} b={b} />)}</ul>
        </section>
      ))}
    </div>
  );
}

function VariantPrompt({ card, onChosen }: { card: CardBenefits; onChosen: (updated: CardBenefits) => void }) {
  const [choice, setChoice] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const save = async () => {
    if (!choice) return;
    setBusy(true);
    setError(null);
    try {
      const res = await cardBenefitsApi.chooseVariant(card.cardId, choice);
      onChosen(res.data);
    } catch (e) {
      setError(errorText(e, 'Your choice could not be saved.'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Alert tone="warning" title="Which variant of this card do you have?">
      <p>
        The name on your card doesn't say which variant it is, so the benefits below are possibilities for each one. Pick yours and only
        its benefits will be treated as yours.
      </p>
      <div className="flex items-end gap-2 mt-2 flex-wrap">
        <Select label="Card variant" value={choice} onChange={e => setChoice(e.target.value)} className="min-w-[14rem]">
          <option value="">Choose…</option>
          {card.candidates.map(c => <option key={c.productKey} value={c.productKey}>{c.cardName}{c.variant ? ` · ${c.variant}` : ''}</option>)}
        </Select>
        <Button size="sm" onClick={save} disabled={!choice || busy} loading={busy}>Confirm variant</Button>
      </div>
      {error && <p className="text-xs text-bear mt-1.5">{error}</p>}
    </Alert>
  );
}

function History({ cardId, refreshKey }: { cardId: number; refreshKey: number }) {
  const [rows, setRows] = useState<BenefitVersion[] | null>(null);
  const [failed, setFailed] = useState(false);

  const load = useCallback(() => {
    setFailed(false);
    cardBenefitsApi.history(cardId)
      .then(res => setRows(res.data))
      .catch(() => { setRows(null); setFailed(true); });
  }, [cardId]);
  useEffect(() => { load(); }, [load, refreshKey]);

  if (failed) return <LoadFailure what="change history" onRetry={load} />;
  if (!rows) return <SkeletonCard />;
  if (rows.length === 0) return <p className="text-sm text-gray-500">No changes recorded yet. Changes appear here after a refresh finds one.</p>;
  return (
    <ul className="space-y-1.5">
      {rows.map(v => {
        const meta = CHANGE_LABEL[v.changeType] ?? { tone: 'muted' as Tone, label: v.changeType };
        const fields = changedFields(v.changedFieldsJson);
        return (
          <li key={v.id} className="flex items-start gap-2 flex-wrap text-sm">
            <Badge tone={meta.tone}>{meta.label}</Badge>
            <span className="text-ink font-medium">{v.benefitName}</span>
            <span className="text-gray-500">{titleCase(v.benefitCategory)}</span>
            {fields.length > 0 && <span className="text-xs text-gray-500">({fields.map(titleCase).join(', ')})</span>}
            <span className="text-xs text-gray-500 ml-auto">{when(v.createdAt)}</span>
          </li>
        );
      })}
    </ul>
  );
}

const POLL_MS = 3000;
const POLL_LIMIT = 200;

/** What each of your credit cards offers, read automatically from the bank's own pages. */
export function CardBenefitsPage() {
  const [cards, setCards] = useState<CardBenefits[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [status, setStatus] = useState<RefreshStatusInfo | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [notice, setNotice] = useState<{ tone: 'success' | 'danger' | 'info'; text: string } | null>(null);
  const [historyKey, setHistoryKey] = useState(0);
  const [openHistory, setOpenHistory] = useState<number | null>(null);
  const pollTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const alive = useRef(true);

  const load = useCallback(() => {
    setFailed(false);
    Promise.all([cardBenefitsApi.all(), cardBenefitsApi.status().catch(() => null)])
      .then(([c, s]) => { setCards(c.data); setStatus(s ? s.data : null); })
      .catch(() => { setCards(null); setFailed(true); });
  }, []);

  useEffect(() => {
    alive.current = true;
    load();
    return () => { alive.current = false; if (pollTimer.current) clearTimeout(pollTimer.current); };
  }, [load]);

  const finish = (run: RefreshRun) => {
    setRefreshing(false);
    const changes = run.benefitsAdded + run.benefitsChanged + run.benefitsRemoved + run.benefitsDiscontinued;
    if (run.status === 'FAILED') {
      setNotice({ tone: 'danger', text: run.errors || 'The refresh failed. Nothing was changed.' });
    } else if (run.status === 'SKIPPED') {
      setNotice({ tone: 'info', text: 'Nothing to refresh: no source pages are available for your cards yet.' });
    } else {
      const partial = run.status === 'PARTIAL' ? ` ${run.sourcesFailed} source${run.sourcesFailed === 1 ? '' : 's'} could not be read.` : '';
      setNotice({
        tone: run.status === 'PARTIAL' ? 'info' : 'success',
        text: (changes === 0 ? 'Checked the bank pages: no changes found.' : `Found ${changes} change${changes === 1 ? '' : 's'}.`) + partial,
      });
    }
    setHistoryKey(k => k + 1);
    load();
  };

  const poll = (runId: number, attempt: number) => {
    pollTimer.current = setTimeout(async () => {
      if (!alive.current) return;
      try {
        const res = await cardBenefitsApi.run(runId);
        if (!alive.current) return;
        if (res.data.status !== 'RUNNING') { finish(res.data); return; }
      } catch { /* keep polling: the run is still in progress on the server */ }
      if (attempt >= POLL_LIMIT) {
        setRefreshing(false);
        setNotice({ tone: 'info', text: 'The refresh is still running. Reload this page in a few minutes to see the result.' });
        return;
      }
      poll(runId, attempt + 1);
    }, POLL_MS);
  };

  const refresh = async () => {
    setRefreshing(true);
    setNotice(null);
    try {
      const res = await cardBenefitsApi.refresh();
      if (res.data.runId != null) poll(res.data.runId, 0);
      else setRefreshing(false);
    } catch (e: any) {
      setRefreshing(false);
      const msg = e?.response?.data?.message;
      setNotice({ tone: e?.response?.status === 409 ? 'info' : 'danger', text: msg || errorText(e, 'Could not start the refresh.') });
    }
  };

  const replace = (updated: CardBenefits) => {
    setCards(prev => prev && prev.map(c => (c.cardId === updated.cardId ? updated : c)));
    setHistoryKey(k => k + 1);
  };

  const schedule = status?.scheduleEnabled
    ? `Refreshes automatically (${status.cron ?? 'scheduled'}${status.zone ? `, ${status.zone}` : ''}).`
    : 'Automatic refresh is switched off; use “Refresh now”.';

  return (
    <div className="space-y-4">
      <PageHeader art="benefits"
        Icon={CreditCard}
        title="Card Benefits"
        subtitle={<>What your credit cards offer, read from each bank's official pages and kept up to date. {schedule}</>}
        actions={
          <Button onClick={refresh} disabled={refreshing || status?.running} loading={refreshing} Icon={RefreshCw}>
            {refreshing ? 'Checking bank pages…' : 'Refresh now'}
          </Button>
        }
      />
      {status?.lastRun && (
        <p className="text-xs text-gray-500">Last check {when(status.lastRun.finishedAt ?? status.lastRun.startedAt)} · {titleCase(status.lastRun.status)}</p>
      )}
      {notice && <Alert tone={notice.tone}>{notice.text}</Alert>}

      {failed ? <LoadFailure what="card benefits" onRetry={load} />
        : !cards ? <SkeletonCard />
        : cards.length === 0 ? (
          <EmptyState illustration="cards" title="No credit cards yet" description="Add a card under Cards & Rewards and its benefits will appear here." />
        ) : cards.map(card => (
          <Card
            key={card.cardId}
            Icon={CreditCard}
            iconTone="amber"
            accent
            title={`${card.cardName}${card.lastFour ? ` ·· ${card.lastFour}` : ''}`}
            description={card.issuer ?? undefined}
            actions={
              <Button variant="secondary" size="sm" Icon={HistoryIcon}
                      onClick={() => setOpenHistory(openHistory === card.cardId ? null : card.cardId)}>
                {openHistory === card.cardId ? 'Hide changes' : 'Changes'}
              </Button>
            }
          >
            <div className="space-y-4">
              {!card.supported ? (
                <p className="text-sm text-gray-500">
                  This card isn't covered by automatic benefit tracking yet. The benefits listed under Cards &amp; Rewards come from a built-in list.
                </p>
              ) : (
                <>
                  {!card.variantConfirmed && <VariantPrompt card={card} onChosen={replace} />}
                  {card.products.map(p => <ProductSection key={p.productKey} product={p} />)}
                </>
              )}
              {openHistory === card.cardId && (
                <div className="space-y-2 border-t border-surface-border pt-3">
                  <SectionHeader title="Change history" />
                  <History cardId={card.cardId} refreshKey={historyKey} />
                </div>
              )}
            </div>
          </Card>
        ))}
    </div>
  );
}
