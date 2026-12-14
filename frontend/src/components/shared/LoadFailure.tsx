import { AlertTriangle, RotateCw } from 'lucide-react';

/**
 * "This failed to load" — which is not the same statement as "you have none of these".
 *
 * Loaders across the app used to swallow errors and fall through to their empty state, so a failed
 * request to the reminders endpoint rendered "Nothing due soon" to a user with an overdue card
 * bill, and a failed wealth summary rendered a net worth of ₹0 as though it were a fact. Anything
 * that reports money or obligations must be able to say it doesn't know.
 */
export function LoadFailure({ what, onRetry }: { what: string; onRetry?: () => void }) {
  return (
    <div role="alert" className="flex items-start gap-3 rounded-card border border-bear/30 bg-bear/5 p-3.5">
      <span className="icon-badge-bear icon-badge-sm mt-0.5"><AlertTriangle size={16} aria-hidden /></span>
      <div className="min-w-0 flex-1">
        <p className="text-sm text-ink font-semibold">Could not load {what}</p>
        <p className="text-xs text-gray-500 mt-0.5">
          This is a loading problem, not an empty list — don't read it as "nothing to show".
        </p>
      </div>
      {onRetry && (
        <button onClick={onRetry} className="btn-secondary btn-sm shrink-0">
          <RotateCw size={16} aria-hidden /> Retry
        </button>
      )}
    </div>
  );
}
