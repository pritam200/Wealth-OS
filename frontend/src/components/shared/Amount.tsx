import { usePrivacyStore } from '../../store/privacyStore';
import { MASK_TEXT, useMaskedSentence } from '../../hooks/useMasked';

// The one place that decides how a masked money/percentage value renders — every screen
// that shows a rupee amount, a P&L, a return %, or a chart value should go through this
// instead of rendering `value` directly, so the global Hide/Show Wealth toggle has no gaps.
export function Amount({ value, className }: { value: string | number; className?: string }) {
  const masked = usePrivacyStore(s => s.masked);
  return <span className={className}>{masked ? MASK_TEXT : value}</span>;
}

export function MaskedSentence({ text }: { text: string | null | undefined }) {
  const mask = useMaskedSentence();
  return <>{mask(text)}</>;
}
