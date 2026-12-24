import { useId } from 'react';
import type { ReactNode } from 'react';

export type IllustrationName = 'inbox' | 'ledger' | 'cards' | 'growth' | 'search' | 'offline';

/*
 * 160x120 decorative illustrations for empty / error states. Inline SVG drawn from design tokens
 * (`rgb(var(--…))`), so they re-theme with the rest of the UI in dark mode and ship no image assets.
 */

function Frame({ children }: { children: ReactNode }) {
  const glow = useId();
  return (
    <svg viewBox="0 0 160 120" width={160} height={120} fill="none" aria-hidden focusable="false" className="shrink-0">
      <defs>
        <radialGradient id={glow} cx="50%" cy="45%" r="55%">
          <stop offset="0%" style={{ stopColor: 'rgb(var(--sec))', stopOpacity: 0.22 }} />
          <stop offset="100%" style={{ stopColor: 'rgb(var(--sec-to))', stopOpacity: 0 }} />
        </radialGradient>
      </defs>
      <ellipse cx="80" cy="108" rx="50" ry="6" style={{ fill: 'rgb(var(--sec) / .12)' }} />
      <circle cx="80" cy="58" r="52" fill={`url(#${glow})`} />
      <circle cx="80" cy="58" r="34" style={{ fill: 'rgb(var(--sec) / .08)' }} />
      <circle cx="28" cy="30" r="3" style={{ fill: 'rgb(var(--sec) / .45)' }} />
      <circle cx="136" cy="24" r="2.5" style={{ fill: 'rgb(var(--sec) / .3)' }} />
      <circle cx="138" cy="94" r="2" style={{ fill: 'rgb(var(--sec) / .55)' }} />
      <path d="M24 84l3 3m0-3l-3 3" style={{ stroke: 'rgb(var(--sec) / .4)' }} strokeWidth="1.6" strokeLinecap="round" />
      {children}
    </svg>
  );
}

const INK = 'rgb(var(--sec))';

function Inbox() {
  return (
    <Frame>
      <rect x="46" y="44" width="68" height="46" rx="9" fill="rgb(var(--surface-card))" style={{ stroke: INK }} strokeWidth="2.5" />
      <path d="M48 50l32 22 32-22" style={{ stroke: INK }} strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="114" cy="42" r="13" fill="rgb(var(--bull-fill))" />
      <path d="M108 42l4 4 8-8" stroke="#fff" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="40" cy="38" r="3" fill="rgb(var(--warn-fill))" />
      <circle cx="126" cy="76" r="2.5" fill="rgb(var(--ai-fill))" />
    </Frame>
  );
}

function Ledger() {
  return (
    <Frame>
      <path d="M54 30h46a6 6 0 016 6v58l-8-5-7 5-7-5-7 5-7-5-8 5V36a6 6 0 016-6z" fill="rgb(var(--surface-card))" style={{ stroke: INK }} strokeWidth="2.5" strokeLinejoin="round" />
      <path d="M64 46h28M64 58h20M64 70h14" stroke="rgb(var(--gray-700))" strokeWidth="2.5" strokeLinecap="round" />
      <circle cx="112" cy="76" r="15" fill="rgb(var(--warn-fill))" />
      <text x="112" y="82" textAnchor="middle" fontSize="17" fontWeight="700" fill="#fff" fontFamily="Inter Variable, sans-serif">₹</text>
    </Frame>
  );
}

function Cards() {
  const gradient = useId();
  return (
    <Frame>
      <rect x="36" y="46" width="76" height="48" rx="9" transform="rotate(-9 74 70)" fill="rgb(var(--surface-hover))" stroke="rgb(var(--gray-700))" strokeWidth="2" strokeDasharray="4 4" />
      <defs>
        <linearGradient id={gradient} x1="0" y1="0" x2="1" y2="1">
          <stop style={{ stopColor: 'rgb(var(--sec-from))' }} />
          <stop offset="1" style={{ stopColor: 'rgb(var(--sec-to))' }} />
        </linearGradient>
      </defs>
      <rect x="48" y="40" width="76" height="48" rx="9" fill={`url(#${gradient})`} />
      <rect x="57" y="54" width="14" height="10" rx="2.5" fill="#F6DD8F" />
      <path d="M57 76h30" stroke="#fff" strokeOpacity=".8" strokeWidth="3" strokeLinecap="round" />
      <circle cx="122" cy="40" r="13" style={{ fill: INK }} />
      <path d="M122 34v12M116 40h12" stroke="#fff" strokeWidth="3" strokeLinecap="round" />
    </Frame>
  );
}

function Growth() {
  return (
    <Frame>
      <rect x="44" y="70" width="14" height="22" rx="3" style={{ fill: 'rgb(var(--sec) / .35)' }} />
      <rect x="66" y="58" width="14" height="34" rx="3" style={{ fill: 'rgb(var(--sec) / .6)' }} />
      <rect x="88" y="46" width="14" height="46" rx="3" style={{ fill: INK }} />
      <path d="M42 56l24-14 18 8 30-22" stroke="rgb(var(--bull-fill))" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M104 28h10v10" stroke="rgb(var(--bull-fill))" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
    </Frame>
  );
}

function Search() {
  return (
    <Frame>
      <circle cx="74" cy="56" r="20" fill="rgb(var(--surface-card))" style={{ stroke: INK }} strokeWidth="3" />
      <path d="M89 71l16 16" style={{ stroke: INK }} strokeWidth="4" strokeLinecap="round" />
      <path d="M66 56h16" stroke="rgb(var(--gray-700))" strokeWidth="3" strokeLinecap="round" />
      <circle cx="116" cy="36" r="3" fill="rgb(var(--warn-fill))" />
      <circle cx="38" cy="78" r="2.5" fill="rgb(var(--ai-fill))" />
    </Frame>
  );
}

function Offline() {
  return (
    <Frame>
      <path d="M56 84h50a16 16 0 00.8-31.9A22 22 0 0064 48a18 18 0 00-8 36z" fill="rgb(var(--surface-card))" stroke="rgb(var(--gray-600))" strokeWidth="2.5" strokeLinejoin="round" />
      <circle cx="108" cy="82" r="14" fill="rgb(var(--bear-fill))" />
      <path d="M108 75v8" stroke="#fff" strokeWidth="3" strokeLinecap="round" />
      <circle cx="108" cy="89" r="1.8" fill="#fff" />
    </Frame>
  );
}

const ILLUSTRATIONS: Record<IllustrationName, () => ReactNode> = {
  inbox: Inbox, ledger: Ledger, cards: Cards, growth: Growth, search: Search, offline: Offline,
};

/** `inbox` caught up · `ledger` no transactions · `cards` add a first card · `growth` no holdings · `search` no matches · `offline` couldn't load. */
export function Illustration({ name, size = 'md' }: { name: IllustrationName; size?: 'sm' | 'md' }) {
  const Art = ILLUSTRATIONS[name];
  if (size === 'md') return <Art />;
  return <span className="inline-flex [&>svg]:w-[112px] [&>svg]:h-[84px]"><Art /></span>;
}
