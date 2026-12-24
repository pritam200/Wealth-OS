import { ProgressBar } from '../shared/Progress';
import type { Tone } from '../shared/cx';
import type { Milestone } from '../../api/rewards';
import { useMaskedText, useMaskedSentence } from '../../hooks/useMasked';

const inr = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);

const HAS_PROGRESS = new Set(['IN_PROGRESS', 'ACHIEVED', 'MISSED']);

const hasProgress = (m: Milestone) => HAS_PROGRESS.has(m.status);

/** Milestones worth a line in a ranked row: the ones this purchase moves first, then the nearest to done. */
function pickMilestones(all: Milestone[], limit: number): Milestone[] {
  return all.filter(hasProgress).sort((a, b) =>
    Number(b.counted) - Number(a.counted) || Number(b.wouldUnlock) - Number(a.wouldUnlock)
    || (b.progressPct ?? 0) - (a.progressPct ?? 0)).slice(0, limit);
}

function tone(m: Milestone): Tone {
  if (m.verification !== 'VERIFIED' || m.applicability !== 'CONFIRMED') return 'muted';
  if (m.status === 'ACHIEVED') return 'bull';
  if (m.status === 'MISSED') return 'bear';
  return m.daysLeft != null && m.daysLeft <= 14 ? 'neutral' : 'brand';
}

function statusText(m: Milestone, maskText: (v: string | number) => string): string {
  switch (m.status) {
    case 'NO_DATA': return 'No transactions yet';
    case 'NEEDS_ISSUE_DATE': return 'Needs issue date';
    case 'NEEDS_BILLING_DAY': return 'Needs billing day';
    case 'NOT_IN_FORCE': return 'Not in force';
    case 'MISSED': return 'Window closed';
    default: break;
  }
  if (m.kind === 'ACCESS_GATE') {
    return m.status === 'ACHIEVED'
      ? 'Unlocks next period'
      : `${maskText(inr(m.spendRemaining))} to unlock next${m.daysLeft != null ? ` · ${m.daysLeft}d` : ''}`;
  }
  return m.status === 'ACHIEVED'
    ? 'Reached'
    : `${maskText(inr(m.spendRemaining))} to go${m.daysLeft != null ? ` · ${m.daysLeft}d` : ''}`;
}

/**
 * One milestone on one 40px line: name, a thin bar, and what is left. Anything unverified, dependent on
 * the card's variant or counted conditionally says so beside the bar instead of looking like a sure thing.
 */
export function MilestoneBar({ m }: { m: Milestone }) {
  const maskText = useMaskedText();
  const progress = hasProgress(m);
  return (
    <div className="flex items-center gap-2 h-10 min-w-0 overflow-hidden" data-testid="milestone-row">
      <span className="text-2xs text-gray-400 truncate min-w-0 flex-1 sm:flex-none sm:w-44" title={m.name}>{m.name}</span>
      {progress && m.progressPct != null && (
        <ProgressBar value={m.progressPct} tone={tone(m)} label={`${m.name} progress`} height="sm" className="w-16 sm:w-24 shrink-0" />
      )}
      <span className="text-2xs font-mono tabular-nums text-gray-500 shrink-0 whitespace-nowrap">{statusText(m, maskText)}</span>
      {m.verification !== 'VERIFIED' && <span className="pill-muted shrink-0">Unverified</span>}
      {m.applicability !== 'CONFIRMED' && <span className="pill-neutral shrink-0 hidden sm:inline-flex">Variant?</span>}
      {m.counted && <span className="pill-bull shrink-0">+{maskText(inr(m.countedValue))} conditional</span>}
      {m.kind === 'ACCESS_GATE' && m.unlockedNow && <span className="pill-bull shrink-0">Unlocked now</span>}
    </div>
  );
}

/** Compact lines for the milestones that matter, with the rest summarised. */
export function MilestoneStrip({ milestones, limit = 2 }: { milestones: Milestone[]; limit?: number }) {
  const shown = pickMilestones(milestones, limit);
  if (shown.length === 0) return null;
  const rest = milestones.length - shown.length;
  return (
    <div className="mt-1 border-t border-surface-border/60" aria-label="Milestone progress">
      {shown.map(m => <MilestoneBar key={m.key} m={m} />)}
      {rest > 0 && <p className="text-2xs text-gray-600 pb-1">{rest} more in the notes below</p>}
    </div>
  );
}

/** Every milestone with its window, source and exclusions, for the expanded notes. */
export function MilestoneDetails({ milestones }: { milestones: Milestone[] }) {
  const maskText = useMaskedText();
  const maskSentence = useMaskedSentence();
  if (milestones.length === 0) return null;
  return (
    <div className="mt-1.5 space-y-2" aria-label="Milestone details">
      <p className="stat-label">Milestones</p>
      {milestones.map(m => (
        <div key={m.key} className="text-2xs text-gray-400">
          <div className="flex items-center gap-1.5 flex-wrap">
            <span className="text-gray-300">{m.name}</span>
            <span className="font-mono tabular-nums text-gray-500">threshold {maskText(inr(m.thresholdInr))}</span>
            {m.rewardLabel && <span>· {m.rewardLabel}{m.rewardValueInr != null ? ` (${maskText(inr(m.rewardValueInr))})` : ''}</span>}
          </div>
          {m.windowStart && m.windowEnd && (
            <div className="text-gray-600">
              Window {m.windowStart} to {m.windowEnd}
              {m.eligibleSpend != null && <> · counted so far <span className="font-mono tabular-nums">{maskText(inr(m.eligibleSpend))}</span></>}
              {m.kind === 'ACCESS_GATE' && m.previousSpend != null && <> · last period <span className="font-mono tabular-nums">{maskText(inr(m.previousSpend))}</span></>}
              {m.dataThrough && <> · transactions up to {m.dataThrough}</>}
            </div>
          )}
          {m.conditionNote && <div className="text-gray-500">{maskSentence(m.conditionNote)}</div>}
          <div className="text-gray-600">
            Not counted: {m.exclusions.join('; ')}.
            {m.sourceUrl && (
              <> <a href={m.sourceUrl} target="_blank" rel="noreferrer" className="text-brand-light underline">Source</a>
                {m.lastVerifiedAt ? ` (read ${m.lastVerifiedAt}, ${m.verification.toLowerCase().replace(/_/g, ' ')})` : ''}</>
            )}
          </div>
        </div>
      ))}
    </div>
  );
}
