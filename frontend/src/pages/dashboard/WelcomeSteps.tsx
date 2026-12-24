import { ArrowRight, Check, CreditCard, FileUp, Mail, Target } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { useCachedQuery } from '../../data/useCachedQuery';
import { onboardingApi } from '../../api/onboarding';
import { cx } from '../../components/shared/cx';
import type { Tone } from '../../components/shared/cx';

interface Step { n: number; title: string; body: string; Icon: LucideIcon; tone: Tone; tab: number; done: boolean | null; before?: () => void }

/**
 * First-run guide for an account with nothing in it yet: the few steps that fill the Dashboard,
 * each opening the page where it happens. A step is ticked only from real state; `null` means
 * the app cannot tell, so it is never shown as done.
 */
export function WelcomeSteps({ hasCards, onNavigate }: { hasCards: boolean; onNavigate: (tabId: number) => void }) {
  const q = useCachedQuery('/api/onboarding/checklist', () => onboardingApi.checklist().then(r => r.data));
  const gmail = q.data ? q.data.gmail.connected : null;
  const imported = q.data ? q.data.current > 0 : null;

  const steps: Step[] = [
    { n: 1, title: 'Connect Gmail', body: 'Bank alerts, card statements and CAS emails are read automatically. Optional, read-only.', Icon: Mail, tone: 'teal', tab: 15, done: gmail },
    { n: 2, title: 'Upload a statement', body: 'A bank, credit card or mutual fund (CAS) PDF fills your accounts and holdings.', Icon: FileUp, tone: 'sky', tab: 25, done: imported },
    {
      n: 3, title: 'Add your credit cards', body: 'See which card earns the most on every purchase, and when each bill is due.', Icon: CreditCard, tone: 'amber', tab: 11, done: hasCards,
      before: () => { try { sessionStorage.setItem('cards.view', 'mine'); } catch { /* storage unavailable */ } },
    },
    { n: 4, title: 'Set a goal', body: 'A house, a trip, retirement: track how far along you are each month.', Icon: Target, tone: 'orange', tab: 12, done: null },
  ];
  const completed = steps.filter(s => s.done === true).length;

  return (
    <section aria-labelledby="welcome-title" className="card card-accent p-5">
      <div className="flex items-start justify-between gap-3 flex-wrap mb-4">
        <div>
          <h2 id="welcome-title" className="text-lg font-bold text-ink">Let's set up your money picture</h2>
          <p className="text-sm text-gray-500 mt-0.5">A few minutes now, and every screen fills itself from then on.</p>
        </div>
        <span className="badge-solid-bull">{completed} of {steps.length} done</span>
      </div>
      <ol className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        {steps.map(s => (
          <li key={s.n}>
            <button type="button" onClick={() => { s.before?.(); onNavigate(s.tab); }}
              className={cx('card card-interactive w-full h-full text-left flex flex-col gap-3', `tone-${s.tone}`, s.done && 'opacity-80')}>
              <span className="flex items-center justify-between">
                <span className="qa-icon !w-11 !h-11 !rounded-xl" aria-hidden><s.Icon size={20} /></span>
                {s.done
                  ? <span className="inline-flex items-center gap-1 text-xs font-semibold text-bull"><Check size={16} aria-hidden /> Done</span>
                  : <span className="text-xs font-semibold text-gray-500">Step {s.n}</span>}
              </span>
              <span className="block">
                <span className="block text-sm font-semibold text-ink">{s.title}</span>
                <span className="block text-xs text-gray-500 mt-1 leading-relaxed">{s.body}</span>
              </span>
              <span className="mt-auto inline-flex items-center gap-1 text-xs font-semibold text-tone-ink">
                {s.done ? 'Open' : 'Start'} <ArrowRight size={16} aria-hidden />
              </span>
            </button>
          </li>
        ))}
      </ol>
    </section>
  );
}
