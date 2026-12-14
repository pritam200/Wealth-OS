import { useId } from 'react';
import type { ReactNode } from 'react';

export type SceneName =
  | 'dashboard' | 'wealth' | 'risk' | 'actions' | 'stocks' | 'funds' | 'dividends'
  | 'cashflow' | 'transactions' | 'cards' | 'benefits' | 'subscriptions' | 'forecast' | 'charges'
  | 'household' | 'goals' | 'markets' | 'news' | 'ai' | 'review' | 'reconcile' | 'platform'
  | 'statements' | 'sync' | 'setup' | 'settings';

/*
 * 170x110 banner artwork for page headers. Inline SVG in the page's own section hue (`--sec*`) and neutrals;
 * other colours appear only where they carry meaning (green = gain / income, red = loss / cost, amber = needs
 * attention, muted gold = money). Dark mode re-themes it and no image files ship.
 */

const SEC = 'rgb(var(--sec))';
const SEC_INK = 'rgb(var(--sec-ink))';
const CARD = 'rgb(var(--surface-card))';
const LINE = 'rgb(var(--gray-700))';
/** Decorative tints of the section hue. */
const TINT = 'rgb(var(--sec) / .45)';
const TINT_FAINT = 'rgb(var(--sec) / .3)';
const TINT_STRONG = 'rgb(var(--sec) / .6)';
const TINT_SOFT = 'rgb(var(--sec) / .4)';
const BULL = 'rgb(var(--bull-fill) / .85)';
const BEAR = 'rgb(var(--bear-fill) / .8)';
const WARN = 'rgb(var(--warn-fill) / .9)';
const GOLD = 'rgb(var(--amber) / .7)';
const GOLD_LIGHT = 'rgb(var(--amber) / .4)';

function Backdrop({ children }: { children: ReactNode }) {
  const g = useId();
  const glow = useId();
  return (
    <svg viewBox="70 0 170 110" width={170} height={110} fill="none" aria-hidden focusable="false" className="shrink-0 overflow-visible">
      <defs>
        <linearGradient id={g} x1="0" y1="0" x2="1" y2="1">
          <stop style={{ stopColor: 'rgb(var(--sec-from))' }} />
          <stop offset="1" style={{ stopColor: 'rgb(var(--sec-to))' }} />
        </linearGradient>
        <radialGradient id={glow} cx="50%" cy="50%" r="50%">
          <stop style={{ stopColor: 'rgb(var(--sec))', stopOpacity: 0.28 }} />
          <stop offset="1" style={{ stopColor: 'rgb(var(--sec))', stopOpacity: 0 }} />
        </radialGradient>
      </defs>
      <circle cx="150" cy="56" r="60" fill={`url(#${glow})`} />
      <path d="M96 92c18-30 52-46 88-40s52 30 52 46H96z" fill={`url(#${g})`} opacity=".14" />
      <circle cx="208" cy="22" r="16" fill={`url(#${g})`} opacity=".22" />
      <circle cx="92" cy="26" r="3" style={{ fill: TINT }} />
      <circle cx="226" cy="76" r="2.5" style={{ fill: TINT_FAINT }} />
      <circle cx="112" cy="100" r="2" style={{ fill: TINT_STRONG }} />
      <path d="M78 66l4 4m0-4l-4 4" style={{ stroke: TINT_SOFT }} strokeWidth="1.6" strokeLinecap="round" />
      <path d="M232 44l3 3m0-3l-3 3" style={{ stroke: TINT }} strokeWidth="1.4" strokeLinecap="round" />
      {children}
    </svg>
  );
}

function Grad({ id }: { id: string }) {
  return (
    <linearGradient id={id} x1="0" y1="0" x2="1" y2="1">
      <stop style={{ stopColor: 'rgb(var(--sec-from))' }} />
      <stop offset="1" style={{ stopColor: 'rgb(var(--sec-to))' }} />
    </linearGradient>
  );
}

const sw = { strokeWidth: 2.4, strokeLinecap: 'round', strokeLinejoin: 'round' } as const;

function Dashboard() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <rect x="112" y="22" width="96" height="70" rx="10" fill={CARD} stroke={SEC} strokeOpacity=".35" strokeWidth="1.5" />
      <path d="M126 64a22 22 0 0144 0" stroke={SEC} strokeOpacity=".2" strokeWidth="7" strokeLinecap="round" />
      <path d="M126 64a22 22 0 0134-18" stroke={`url(#${g})`} strokeWidth="7" strokeLinecap="round" />
      <path d="M148 64l10-12" stroke={SEC_INK} {...sw} />
      <circle cx="148" cy="64" r="3.5" fill={SEC_INK} />
      <rect x="180" y="58" width="7" height="22" rx="2" fill={TINT_STRONG} />
      <rect x="190" y="48" width="7" height="32" rx="2" fill={SEC} />
      <rect x="180" y="36" width="17" height="4" rx="2" fill={TINT} />
      <path d="M124 82h40" stroke={LINE} strokeOpacity=".5" {...sw} />
    </Backdrop>
  );
}

function Wealth() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <rect x="118" y="38" width="72" height="50" rx="10" fill={`url(#${g})`} />
      <path d="M118 50h72" stroke="#fff" strokeOpacity=".35" strokeWidth="2" />
      <rect x="168" y="56" width="28" height="18" rx="6" fill={CARD} />
      <circle cx="178" cy="65" r="3.5" fill={SEC} />
      {[0, 1, 2].map(i => (
        <ellipse key={i} cx="210" cy={84 - i * 7} rx="14" ry="5" fill={GOLD} stroke={CARD} strokeWidth="1.5" />
      ))}
      <ellipse cx="210" cy="63" rx="14" ry="5" fill={GOLD_LIGHT} stroke={CARD} strokeWidth="1.5" />
      <path d="M138 30l8-10 8 10" stroke={BULL} {...sw} />
      <path d="M146 20v16" stroke={BULL} {...sw} />
    </Backdrop>
  );
}

function Risk() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <path d="M156 18l34 12v22c0 22-15 36-34 42-19-6-34-20-34-42V30z" fill={`url(#${g})`} />
      <path d="M156 30l22 8v14c0 14-9 23-22 28z" fill="#fff" fillOpacity=".25" />
      <path d="M143 56l9 9 17-18" stroke="#fff" strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="210" cy="72" r="14" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" />
      <path d="M210 72V58a14 14 0 0112 7z" fill={TINT} />
      <path d="M210 72l12-7a14 14 0 01-5 18z" fill={TINT_STRONG} />
    </Backdrop>
  );
}

function Actions() {
  return (
    <Backdrop>
      <rect x="118" y="16" width="76" height="82" rx="10" fill={CARD} stroke={SEC} strokeOpacity=".35" strokeWidth="1.5" />
      <rect x="140" y="10" width="32" height="12" rx="5" fill={SEC} />
      {[34, 54, 74].map((y, i) => (
        <g key={y}>
          <rect x="130" y={y} width="12" height="12" rx="3.5" fill={i < 2 ? BULL : 'none'} stroke={i < 2 ? BULL : LINE} strokeWidth="1.8" />
          {i < 2 && <path d={`M133 ${y + 6}l2.5 2.5 4.5-5`} stroke="#fff" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />}
          <path d={`M150 ${y + 6}h${i === 1 ? 22 : 32}`} stroke={LINE} strokeOpacity=".6" {...sw} />
        </g>
      ))}
      <circle cx="206" cy="30" r="11" fill={TINT} />
      <path d="M206 24v7l4 3" stroke="#fff" {...sw} />
    </Backdrop>
  );
}

function Stocks() {
  const candles: Array<[number, number, number, boolean]> = [
    [126, 62, 18, false], [140, 54, 20, true], [154, 58, 14, false], [168, 42, 22, true], [182, 34, 20, true], [196, 26, 22, true],
  ];
  return (
    <Backdrop>
      <rect x="114" y="14" width="104" height="82" rx="10" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" />
      {candles.map(([x, y, h, up]) => (
        <g key={x}>
          <path d={`M${x + 4} ${y - 6}v${h + 12}`} stroke={up ? BULL : BEAR} strokeWidth="1.6" />
          <rect x={x} y={y} width="8" height={h} rx="2" fill={up ? BULL : BEAR} />
        </g>
      ))}
      <path d="M122 80l26-12 18 6 40-34" stroke={SEC} strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M196 38h11v11" stroke={SEC} strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
    </Backdrop>
  );
}

function Funds() {
  return (
    <Backdrop>
      <circle cx="150" cy="56" r="34" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" />
      <path d="M150 56V24a32 32 0 0130 21z" fill={SEC} />
      <path d="M150 56l30-11a32 32 0 01-12 37z" fill={TINT_STRONG} />
      <path d="M150 56l18 26a32 32 0 01-38-2z" fill={TINT} />
      <path d="M150 56l-20 24a32 32 0 01-12-24z" fill={TINT_FAINT} opacity=".85" />
      <circle cx="150" cy="56" r="11" fill={CARD} />
      <path d="M206 94V66" stroke={BULL} {...sw} />
      <path d="M206 74c0-10 8-16 18-16 0 10-8 16-18 16z" fill={BULL} />
      <path d="M206 82c0-8-6-13-14-13 0 8 6 13 14 13z" fill={BULL} opacity=".7" />
      <path d="M194 94h24" stroke={LINE} strokeOpacity=".6" {...sw} />
    </Backdrop>
  );
}

function Dividends() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <path d="M128 50h56l-6 42a6 6 0 01-6 5h-32a6 6 0 01-6-5z" fill={`url(#${g})`} />
      <rect x="124" y="44" width="64" height="9" rx="4" fill={SEC_INK} />
      <text x="156" y="84" textAnchor="middle" fontSize="20" fontWeight="800" fill="#fff" fontFamily="Inter Variable, sans-serif">₹</text>
      {[[146, 22], [168, 30], [200, 18]].map(([x, y]) => (
        <g key={x}>
          <circle cx={x} cy={y} r="8" fill={GOLD} stroke={GOLD_LIGHT} strokeWidth="2" />
          <path d={`M${x} ${y - 3}v6`} stroke="#fff" strokeWidth="1.8" strokeLinecap="round" />
        </g>
      ))}
      <path d="M200 30v14m-4-4l4 4 4-4" stroke={BULL} {...sw} />
    </Backdrop>
  );
}

function Cashflow() {
  return (
    <Backdrop>
      <path d="M128 16h52a6 6 0 016 6v74l-8-5-8 5-8-5-8 5-8-5-8 5-8-5-8 5V22a6 6 0 016-6z" fill={CARD} stroke={SEC} strokeOpacity=".35" strokeWidth="1.5" strokeLinejoin="round" />
      <path d="M138 34h28M138 46h20M138 58h24" stroke={LINE} strokeOpacity=".6" {...sw} />
      <circle cx="146" cy="76" r="7" fill={SEC} opacity=".25" />
      <circle cx="204" cy="34" r="13" fill={BULL} />
      <path d="M204 40V28m-5 5l5-5 5 5" stroke="#fff" {...sw} />
      <circle cx="210" cy="72" r="13" fill={BEAR} />
      <path d="M210 66v12m-5-5l5 5 5-5" stroke="#fff" {...sw} />
    </Backdrop>
  );
}

function Transactions() {
  return (
    <Backdrop>
      {[20, 46, 72].map((y, i) => (
        <g key={y}>
          <rect x="114" y={y} width="104" height="20" rx="7" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" />
          <circle cx="126" cy={y + 10} r="5.5" fill={[SEC, TINT_STRONG, TINT][i]} />
          <path d={`M138 ${y + 10}h${[34, 26, 40][i]}`} stroke={LINE} strokeOpacity=".6" {...sw} />
          <path d={`M196 ${y + 10}h12`} stroke={i === 1 ? BULL : BEAR} {...sw} />
        </g>
      ))}
    </Backdrop>
  );
}

function Cards() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <rect x="112" y="34" width="84" height="52" rx="9" transform="rotate(-10 154 60)" fill={TINT} opacity=".85" />
      <rect x="128" y="30" width="84" height="52" rx="9" fill={`url(#${g})`} />
      <rect x="138" y="44" width="15" height="11" rx="2.5" fill={GOLD_LIGHT} />
      <path d="M138 70h34" stroke="#fff" strokeOpacity=".85" strokeWidth="3" strokeLinecap="round" />
      <circle cx="196" cy="68" r="6" fill="#fff" fillOpacity=".55" />
      <circle cx="203" cy="68" r="6" fill="#fff" fillOpacity=".35" />
      <path d="M216 22l2.5 5 5.5.8-4 3.9.9 5.5-4.9-2.6-4.9 2.6.9-5.5-4-3.9 5.5-.8z" fill={TINT} />
    </Backdrop>
  );
}

function Benefits() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <rect x="124" y="44" width="64" height="48" rx="6" fill={`url(#${g})`} />
      <rect x="118" y="34" width="76" height="14" rx="4" fill={SEC_INK} />
      <path d="M156 34v58" stroke={GOLD_LIGHT} strokeWidth="6" />
      <path d="M156 34c-8-14-26-10-18 0zM156 34c8-14 26-10 18 0z" fill={GOLD_LIGHT} />
      <path d="M210 30l3 6 6.5 1-4.7 4.6 1.1 6.4-5.9-3.1-5.9 3.1 1.1-6.4-4.7-4.6 6.5-1z" fill={TINT} />
      <circle cx="214" cy="76" r="4" fill={TINT_STRONG} />
    </Backdrop>
  );
}

function Subscriptions() {
  return (
    <Backdrop>
      <circle cx="152" cy="58" r="32" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" />
      <path d="M134 50a20 20 0 0134-8" stroke={SEC} strokeWidth="4" strokeLinecap="round" />
      <path d="M170 34v9h-9" stroke={SEC} strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M170 66a20 20 0 01-34 8" stroke={TINT_FAINT} strokeWidth="4" strokeLinecap="round" />
      <path d="M134 82v-9h9" stroke={TINT_FAINT} strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
      <rect x="196" y="40" width="28" height="18" rx="4" fill={TINT_FAINT} />
      <path d="M206 45v8l6-4z" fill="#fff" />
      <rect x="196" y="66" width="28" height="18" rx="4" fill={TINT_STRONG} />
      <path d="M202 75h16" stroke="#fff" {...sw} />
    </Backdrop>
  );
}

function Forecast() {
  return (
    <Backdrop>
      <rect x="118" y="20" width="76" height="72" rx="10" fill={CARD} stroke={SEC} strokeOpacity=".35" strokeWidth="1.5" />
      <rect x="118" y="20" width="76" height="16" rx="8" fill={SEC} />
      <path d="M134 14v12M178 14v12" stroke={SEC_INK} strokeWidth="3" strokeLinecap="round" />
      {[0, 1, 2, 3].map(c => [0, 1, 2].map(r => (
        <rect key={`${c}-${r}`} x={128 + c * 15} y={44 + r * 14} width="9" height="8" rx="2" fill={c === 2 && r === 1 ? TINT : LINE} fillOpacity={c === 2 && r === 1 ? 1 : 0.25} />
      )))}
      <path d="M200 84l8-14 8 6 10-22" stroke={BULL} strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
    </Backdrop>
  );
}

function Charges() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <path d="M118 42l38-22 38 22z" fill={`url(#${g})`} />
      {[126, 144, 162, 180].map(x => <rect key={x} x={x} y="46" width="8" height="34" rx="2" fill={CARD} stroke={SEC} strokeOpacity=".5" strokeWidth="1.5" />)}
      <rect x="116" y="82" width="80" height="9" rx="3" fill={SEC_INK} />
      <circle cx="212" cy="40" r="15" fill={BEAR} />
      <text x="212" y="46" textAnchor="middle" fontSize="16" fontWeight="800" fill="#fff" fontFamily="Inter Variable, sans-serif">%</text>
    </Backdrop>
  );
}

function Household() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <path d="M120 54l36-30 36 30" stroke={SEC_INK} strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M128 50v40h56V50l-28-22z" fill={`url(#${g})`} />
      <rect x="148" y="66" width="16" height="24" rx="3" fill={CARD} />
      <rect x="134" y="58" width="9" height="9" rx="2" fill={GOLD_LIGHT} />
      <rect x="169" y="58" width="9" height="9" rx="2" fill={GOLD_LIGHT} />
      <path d="M210 44c-6-8-18-2-10 8l10 9 10-9c8-10-4-16-10-8z" fill={TINT_FAINT} />
    </Backdrop>
  );
}

function Goals() {
  return (
    <Backdrop>
      {[34, 24, 14].map((r, i) => (
        <circle key={r} cx="152" cy="58" r={r} fill={i === 1 ? CARD : SEC} fillOpacity={i === 1 ? 1 : i === 0 ? 0.25 : 1} stroke={SEC} strokeOpacity=".4" strokeWidth="1.5" />
      ))}
      <circle cx="152" cy="58" r="5" fill={CARD} />
      <path d="M152 58l40-30" stroke={SEC_INK} strokeWidth="3" strokeLinecap="round" />
      <path d="M192 28l-2 10 10-2" fill={TINT} stroke={TINT} strokeWidth="2" strokeLinejoin="round" />
      <path d="M206 92V58" stroke={LINE} strokeWidth="2.4" strokeLinecap="round" />
      <path d="M206 58h18l-5 6 5 6h-18z" fill={BULL} />
    </Backdrop>
  );
}

function Markets() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <rect x="114" y="18" width="104" height="76" rx="10" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" />
      <path d="M122 76l18-16 14 8 20-22 14 10 22-24v60h-88z" fill={`url(#${g})`} opacity=".2" />
      <path d="M122 76l18-16 14 8 20-22 14 10 22-24" stroke={SEC} strokeWidth="2.6" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="210" cy="32" r="4" fill={BULL} />
      <rect x="122" y="24" width="30" height="7" rx="3.5" fill={TINT} opacity=".9" />
    </Backdrop>
  );
}

function News() {
  return (
    <Backdrop>
      <rect x="118" y="20" width="80" height="72" rx="8" fill={CARD} stroke={SEC} strokeOpacity=".35" strokeWidth="1.5" />
      <rect x="128" y="30" width="60" height="10" rx="3" fill={SEC} />
      <rect x="128" y="48" width="26" height="22" rx="3" fill={TINT} opacity=".8" />
      <path d="M162 50h26M162 58h20M162 66h24M128 80h58" stroke={LINE} strokeOpacity=".6" {...sw} />
      <path d="M208 40l14-8v28l-14-8z" fill={TINT_FAINT} />
      <rect x="202" y="40" width="7" height="12" rx="2" fill={TINT_FAINT} />
    </Backdrop>
  );
}

function Ai() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <path d="M120 28h64a8 8 0 018 8v30a8 8 0 01-8 8h-40l-14 12V74h-10a8 8 0 01-8-8V36a8 8 0 018-8z" fill={`url(#${g})`} />
      <path d="M132 44h40M132 56h26" stroke="#fff" strokeOpacity=".85" {...sw} />
      <path d="M208 24l4 10 10 4-10 4-4 10-4-10-10-4 10-4z" fill={TINT} />
      <path d="M220 62l2 5 5 2-5 2-2 5-2-5-5-2 5-2z" fill={TINT_STRONG} />
    </Backdrop>
  );
}

function Review() {
  return (
    <Backdrop>
      <rect x="118" y="38" width="80" height="54" rx="9" fill={CARD} stroke={SEC} strokeOpacity=".4" strokeWidth="1.5" />
      <path d="M120 42l38 26 38-26" stroke={SEC} {...sw} />
      <circle cx="198" cy="36" r="15" fill={WARN} />
      <path d="M198 29v9" stroke="#fff" strokeWidth="3" strokeLinecap="round" />
      <circle cx="198" cy="44" r="1.9" fill="#fff" />
    </Backdrop>
  );
}

function Reconcile() {
  return (
    <Backdrop>
      <rect x="114" y="26" width="46" height="60" rx="7" fill={CARD} stroke={SEC} strokeOpacity=".4" strokeWidth="1.5" />
      <rect x="176" y="26" width="46" height="60" rx="7" fill={CARD} stroke={SEC} strokeOpacity=".4" strokeWidth="1.5" />
      <path d="M122 40h30M122 52h22M122 64h26M184 40h30M184 52h22M184 64h26" stroke={LINE} strokeOpacity=".55" {...sw} />
      <circle cx="168" cy="56" r="13" fill={BULL} stroke={CARD} strokeWidth="3" />
      <path d="M162 56l4 4 8-8" stroke="#fff" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
    </Backdrop>
  );
}

function Platform() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      {[0, 1, 2].map(i => (
        <g key={i}>
          <ellipse cx="150" cy={36 + i * 20} rx="28" ry="9" fill={i === 0 ? `url(#${g})` : CARD} stroke={SEC} strokeOpacity=".5" strokeWidth="1.5" />
        </g>
      ))}
      <path d="M122 36v40c0 5 12 9 28 9s28-4 28-9V36" stroke={SEC} strokeOpacity=".5" strokeWidth="1.5" />
      <path d="M180 56h16M196 56l12-18M196 56l12 18" stroke={LINE} strokeOpacity=".7" {...sw} />
      <circle cx="212" cy="36" r="7" fill={TINT_STRONG} />
      <circle cx="212" cy="76" r="7" fill={TINT} />
    </Backdrop>
  );
}

function Statements() {
  return (
    <Backdrop>
      <rect x="132" y="14" width="62" height="78" rx="7" fill={CARD} stroke={SEC} strokeOpacity=".3" strokeWidth="1.5" transform="rotate(8 163 53)" />
      <path d="M120 22h40l14 14v56a6 6 0 01-6 6h-48a6 6 0 01-6-6V28a6 6 0 016-6z" fill={CARD} stroke={SEC} strokeOpacity=".5" strokeWidth="1.5" />
      <path d="M160 22v14h14" stroke={SEC} strokeOpacity=".5" strokeWidth="1.5" />
      <rect x="124" y="46" width="22" height="10" rx="3" fill={SEC_INK} />
      <text x="135" y="54" textAnchor="middle" fontSize="7" fontWeight="800" fill="#fff" fontFamily="Inter Variable, sans-serif">PDF</text>
      <path d="M124 66h36M124 76h28" stroke={LINE} strokeOpacity=".6" {...sw} />
      <circle cx="210" cy="78" r="12" fill={SEC} />
      <path d="M210 84v-12m-5 5l5-5 5 5" stroke="#fff" {...sw} />
    </Backdrop>
  );
}

function Sync() {
  return (
    <Backdrop>
      <path d="M130 80h56a18 18 0 001-36 24 24 0 00-46-4 20 20 0 00-11 40z" fill={CARD} stroke={SEC} strokeOpacity=".5" strokeWidth="1.5" strokeLinejoin="round" />
      <path d="M146 62a12 12 0 0120-6" stroke={SEC} strokeWidth="3" strokeLinecap="round" />
      <path d="M168 50v7h-7" stroke={SEC} strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
      <path d="M170 66a12 12 0 01-20 6" stroke={TINT_STRONG} strokeWidth="3" strokeLinecap="round" />
      <path d="M148 78v-7h7" stroke={TINT_STRONG} strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
      <rect x="196" y="22" width="30" height="22" rx="4" fill={TINT_FAINT} />
      <path d="M197 24l14 10 14-10" stroke="#fff" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
    </Backdrop>
  );
}

function Setup() {
  const g = useId();
  return (
    <Backdrop>
      <defs><Grad id={g} /></defs>
      <path d="M160 16c16 8 24 26 20 46l-10 10h-20l-10-10c-4-20 4-38 20-46z" fill={`url(#${g})`} />
      <circle cx="160" cy="42" r="7" fill={CARD} />
      <path d="M140 62l-10 12 14-2M180 62l10 12-14-2" fill={SEC_INK} />
      <path d="M152 76c0 8 4 14 8 18 4-4 8-10 8-18" fill={GOLD} />
      <path d="M200 40l3 6 6 1-4.5 4.4 1 6.1-5.5-2.9-5.5 2.9 1-6.1-4.5-4.4 6-1z" fill={TINT} />
      <circle cx="214" cy="78" r="4" fill={TINT_STRONG} />
    </Backdrop>
  );
}

function Settings() {
  return (
    <Backdrop>
      <g transform="translate(150 56)">
        {Array.from({ length: 8 }, (_, i) => (
          <rect key={i} x="-5" y="-34" width="10" height="14" rx="3" fill={SEC} transform={`rotate(${i * 45})`} />
        ))}
        <circle r="24" fill={SEC} />
        <circle r="10" fill={CARD} />
      </g>
      <g transform="translate(204 34)">
        {Array.from({ length: 6 }, (_, i) => (
          <rect key={i} x="-3.5" y="-18" width="7" height="9" rx="2" fill={TINT} transform={`rotate(${i * 60})`} />
        ))}
        <circle r="12" fill={TINT} />
        <circle r="5" fill={CARD} />
      </g>
    </Backdrop>
  );
}

const SCENES: Record<SceneName, () => ReactNode> = {
  dashboard: Dashboard, wealth: Wealth, risk: Risk, actions: Actions, stocks: Stocks, funds: Funds,
  dividends: Dividends, cashflow: Cashflow, transactions: Transactions, cards: Cards, benefits: Benefits,
  subscriptions: Subscriptions, forecast: Forecast, charges: Charges, household: Household, goals: Goals,
  markets: Markets, news: News, ai: Ai, review: Review, reconcile: Reconcile, platform: Platform,
  statements: Statements, sync: Sync, setup: Setup, settings: Settings,
};

/** Decorative banner art for a page header; picks up the page's section hue. */
export function Scene({ name }: { name: SceneName }) {
  const Art = SCENES[name];
  return <Art />;
}
