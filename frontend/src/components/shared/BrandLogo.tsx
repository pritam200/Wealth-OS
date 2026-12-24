import { useId } from 'react';
import { cx } from './cx';

/**
 * The product mark: a rising line breaking out of a rounded green tile, over three ascending bars.
 * Drawn inline so it stays crisp at every size and needs no image request. Same artwork as public/favicon.svg.
 */
export function BrandMark({ markSize = 36, className }: { markSize?: number; className?: string }) {
  const id = useId();
  return (
    <svg width={markSize} height={markSize} viewBox="0 0 48 48" className={cx('shrink-0', className)} aria-hidden focusable="false">
      <defs>
        <linearGradient id={`${id}-bg`} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor="#10B981" />
          <stop offset="0.55" stopColor="#059669" />
          <stop offset="1" stopColor="#065F46" />
        </linearGradient>
        <linearGradient id={`${id}-shine`} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stopColor="#fff" stopOpacity="0.28" />
          <stop offset="0.5" stopColor="#fff" stopOpacity="0" />
        </linearGradient>
      </defs>
      <rect x="1" y="1" width="46" height="46" rx="13" fill={`url(#${id}-bg)`} />
      <rect x="1" y="1" width="46" height="46" rx="13" fill={`url(#${id}-shine)`} />
      <rect x="11" y="29" width="5" height="9" rx="1.5" fill="#fff" fillOpacity="0.35" />
      <rect x="20" y="24" width="5" height="14" rx="1.5" fill="#fff" fillOpacity="0.35" />
      <rect x="29" y="19" width="5" height="19" rx="1.5" fill="#fff" fillOpacity="0.35" />
      <path d="M9 27.5 17.5 20l6 4.5L37 12" fill="none" stroke="#fff" strokeWidth="3.4" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M30.5 11.2H37.8V18.5" fill="none" stroke="#fff" strokeWidth="3.4" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="37" cy="12" r="2.2" fill="#D1FAE5" />
    </svg>
  );
}

/** Mark plus wordmark. `onDark` for use on the green gradient panels of the sign-in pages. */
export function BrandLogo({ markSize = 36, onDark = false, compact = false, className }: {
  markSize?: number; onDark?: boolean; compact?: boolean; className?: string;
}) {
  return (
    <span className={cx('inline-flex items-center gap-2.5 min-w-0', className)}>
      <BrandMark markSize={markSize} className={onDark ? 'drop-shadow-lg' : 'drop-shadow-[0_4px_10px_rgba(5,150,105,0.35)]'} />
      {!compact && (
        <span className="leading-tight min-w-0">
          <span className={cx('block font-extrabold tracking-tight text-[0.9375rem]', onDark ? 'text-white' : 'text-ink')}>
            Market<span className={onDark ? 'text-[#A7F3D0]' : 'text-brand'}>AI</span>
          </span>
          <span className={cx('block text-2xs font-semibold uppercase tracking-[0.14em] -mt-0.5', onDark ? 'text-white/80' : 'text-gradient-brand')}>
            Wealth OS
          </span>
        </span>
      )}
    </span>
  );
}
