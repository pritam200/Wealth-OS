/**
 * PROPOSED frontend/tailwind.config.js  (drop-in replacement — Tailwind 3.4, ESM like the current file)
 *
 * Compatibility rule: EVERY existing colour / radius / shadow / animation key is kept, so the ~1,000
 * `text-gray-*`, `bg-surface-*`, `text-bull|bear`, `bg-brand/10`, `rounded-card`, `shadow-card` call sites keep
 * compiling. Only their VALUES (the CSS variables in tokens.css) change. New keys are additive.
 */
const v = name => `rgb(var(--${name}) / <alpha-value>)`;

/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{ts,tsx}'],
  darkMode: 'class',
  theme: {
    extend: {
      colors: {
        surface: {
          DEFAULT: v('surface'),            // L0 canvas
          muted:   v('surface-muted'),      // sunken wells, table heads, zebra
          card:    v('surface-card'),       // L1
          hover:   v('surface-hover'),      // hover / pressed / segmented track
          panel:   v('surface-panel'),      // L3 popovers, menus, modals
          border:  v('surface-border'),     // decorative hairline
          strong:  v('border-strong'),      // NEW: dividers that must read
        },
        field: v('field-border'),           // NEW: `border-field` for inputs / checkboxes (>=3:1)
        ink: v('ink'),

        brand: {
          DEFAULT: v('brand'),
          light:   v('brand-light'),        // TEXT / ICON tone (AA on card in both themes)
          dark:    v('brand-dark'),         // primary button fill (white text >= 5.4:1)
          hover:   v('brand-hover'),        // NEW
          pink:    v('ai'),                 // legacy alias (was --brand-alt)
          glow:    'rgb(79 70 229 / 0.22)',
        },
        ai: v('ai'), 'ai-fill': v('ai-fill'),

        // Gain / loss. Indian convention: green = up, red = down. ALWAYS paired with an arrow glyph and a sign.
        bull: v('bull'), 'bull-vivid': v('bull-fill'),
        bear: v('bear'), 'bear-vivid': v('bear-fill'),
        neutral: v('warn'), 'neutral-vivid': v('warn-fill'),
        gold: v('warn'), 'gold-vivid': v('warn-fill'),
        accent: v('info'), 'accent-vivid': v('info-fill'),
        // NEW aliases with intent-revealing names (codemod target; old names stay valid)
        gain: v('bull'), loss: v('bear'), warning: v('warn'), info: v('info'),
        // Section accent (the page's hue, from [data-accent]) and component tone (from .tone-*).
        sec: { DEFAULT: v('sec'), ink: v('sec-ink'), from: v('sec-from'), to: v('sec-to') },
        tone: { DEFAULT: v('tone'), ink: v('tone-ink'), from: v('tone-from'), to: v('tone-to') },

        // Text-emphasis scale — LOW number = MORE prominent. Unchanged contract.
        gray: {
          100: v('gray-100'), 200: v('gray-200'), 300: v('gray-300'), 400: v('gray-400'), 500: v('gray-500'),
          600: v('gray-600'), 700: v('gray-700'), 800: v('gray-800'), 900: v('gray-900'),
        },
        // Chart / category series (also exposed to recharts through CSS vars — see chartTheme.proposed.ts)
        series: Object.fromEntries(Array.from({ length: 12 }, (_, i) => [i + 1, v(`series-${i + 1}`)])),
      },

      fontFamily: {
        sans: ['Inter Variable', 'Inter', 'ui-sans-serif', 'system-ui', '-apple-system', 'Segoe UI', 'Roboto', 'sans-serif'],
        // 375 existing call sites use `font-mono` for NUMBERS (tables, KPIs). Keep the class working but render Inter
        // (tabular figures are switched on by the base rule `.font-mono` in components.css). Real monospace is the new
        // `font-code`, for IDs / ISIN / folio numbers / code only.
        mono: ['Inter Variable', 'Inter', 'ui-sans-serif', 'system-ui', '-apple-system', 'Segoe UI', 'Roboto', 'sans-serif'],
        code: ['JetBrains Mono Variable', 'JetBrains Mono', 'ui-monospace', 'SF Mono', 'Consolas', 'monospace'],
      },

      // Type scale. Floor is 12px. Money sizes carry tabular figures via the `num` utility in components.css.
      fontSize: {
        '2xs':        ['0.75rem',   { lineHeight: '1rem' }],                                  // 12 (was 11.5)
        caption:      ['0.75rem',   { lineHeight: '1rem',    letterSpacing: '0.005em' }],     // 12
        'body-sm':    ['0.8125rem', { lineHeight: '1.125rem' }],                              // 13
        body:         ['0.875rem',  { lineHeight: '1.25rem' }],                               // 14
        'title-sm':   ['0.875rem',  { lineHeight: '1.25rem', fontWeight: '600' }],            // 14/600
        title:        ['1rem',      { lineHeight: '1.5rem',  fontWeight: '600', letterSpacing: '-0.011em' }],
        'title-lg':   ['1.25rem',   { lineHeight: '1.75rem', fontWeight: '600', letterSpacing: '-0.017em' }],
        'money-sm':   ['0.875rem',  { lineHeight: '1.25rem', fontWeight: '500' }],
        'money-md':   ['1.25rem',   { lineHeight: '1.5rem',  fontWeight: '600', letterSpacing: '-0.014em' }],
        'money-lg':   ['1.75rem',   { lineHeight: '2rem',    fontWeight: '600', letterSpacing: '-0.02em' }],
        display:      ['2.5rem',    { lineHeight: '2.75rem', fontWeight: '600', letterSpacing: '-0.03em' }],
      },

      backgroundImage: {
        'brand-gradient':      'linear-gradient(135deg, #4F46E5 0%, #6D28D9 100%)',
        'brand-gradient-soft': 'linear-gradient(135deg, rgb(79 70 229 / 0.10) 0%, rgb(79 70 229 / 0.03) 100%)',
        hero:      'var(--hero-gradient)',
        'ai-gradient': 'var(--ai-gradient)',
        'mesh-glow': 'var(--page-wash)',
        'bull-gradient':   'linear-gradient(135deg, #10B981 0%, #047857 100%)',
        'bear-gradient':   'linear-gradient(135deg, #F87171 0%, #B91C1C 100%)',
        'gold-gradient':   'linear-gradient(135deg, #FBBF24 0%, #D97706 100%)',
        'accent-gradient': 'linear-gradient(135deg, #38BDF8 0%, #0369A1 100%)',
        'teal-gradient':   'linear-gradient(135deg, #2DD4BF 0%, #0D9488 100%)',
        'violet-gradient': 'linear-gradient(135deg, #A78BFA 0%, #7C3AED 100%)',
        'card-sheen': 'none',
        'sec-gradient':  'linear-gradient(135deg, rgb(var(--sec-from)) 0%, rgb(var(--sec-to)) 100%)',
        'tone-gradient': 'linear-gradient(135deg, rgb(var(--tone-from)) 0%, rgb(var(--tone-to)) 100%)',
        'sec-soft':      'linear-gradient(135deg, rgb(var(--sec) / 0.12) 0%, rgb(var(--sec) / 0.03) 100%)',
        'tone-soft':     'linear-gradient(135deg, rgb(var(--tone) / 0.14) 0%, rgb(var(--tone) / 0.04) 100%)',
      },

      zIndex: { sticky: '20', nav: '30', header: '40', drawer: '45', modal: '50', popover: '60', tooltip: '70', toast: '80' },
      scrollMargin: { anchor: 'var(--anchor-offset)' },

      borderRadius: {
        xs: 'var(--radius-xs)', sm: 'var(--radius-sm)', md: 'var(--radius-md)', lg: 'var(--radius-lg)', xl: 'var(--radius-xl)',
        '2xl': 'var(--radius-2xl)',
        xl2: 'var(--radius-xl)',     // legacy
        card: 'var(--radius-lg)',    // legacy (was 14px; now 12px)
      },

      boxShadow: {
        xs: 'var(--shadow-xs)', sm: 'var(--shadow-sm)', md: 'var(--shadow-md)', lg: 'var(--shadow-lg)',
        card: 'var(--shadow-sm)', panel: 'var(--shadow-lg)',        // legacy names
        brand: 'var(--shadow-brand)', focus: 'var(--ring-focus)',
        glow: 'var(--shadow-brand)',
        'glow-bull': '0 4px 14px -4px rgb(16 185 129 / 0.45)',
        'glow-bear': '0 4px 14px -4px rgb(239 68 68 / 0.45)',
        'glow-gold': '0 4px 14px -4px rgb(245 158 11 / 0.45)',
        lift: '0 8px 24px -8px rgb(11 16 32 / 0.18), 0 0 0 1px rgb(79 70 229 / 0.25)',
      },

      height:    { header: 'var(--header-h)', toolbar: 'var(--toolbar-h)', statusbar: 'var(--statusbar-h)', row: 'var(--row-h)' },
      minHeight: { control: 'var(--control-h)', hit: 'var(--hit-target)', kpi: '5rem' },
      maxHeight: { kpi: '6rem' },                           // KPI cards: 96px cap
      width:     { rail: 'var(--rail-w)', 'side-panel': 'var(--sidebar-panel-w)' },
      maxWidth:  { content: 'var(--content-max)' },

      transitionDuration: { instant: 'var(--dur-instant)', fast: 'var(--dur-fast)', base: 'var(--dur-base)', slow: 'var(--dur-slow)', chart: 'var(--dur-chart)' },
      transitionTimingFunction: {
        standard: 'var(--ease-standard)', emphasized: 'var(--ease-emphasized)', exit: 'var(--ease-exit)',
        snap: 'cubic-bezier(0.16, 1, 0.3, 1)',  // legacy
      },

      keyframes: {
        'fade-rise':   { '0%': { opacity: '0', transform: 'translateY(6px)' },  '100%': { opacity: '1', transform: 'translateY(0)' } },
        'fade-in':     { '0%': { opacity: '0' }, '100%': { opacity: '1' } },
        'pop':         { '0%': { opacity: '0', transform: 'scale(0.96)' }, '100%': { opacity: '1', transform: 'scale(1)' } },
        'slide-in-right': { '0%': { transform: 'translateX(24px)', opacity: '0' }, '100%': { transform: 'translateX(0)', opacity: '1' } },
        'sheet-up':    { '0%': { transform: 'translateY(24px)', opacity: '0' }, '100%': { transform: 'translateY(0)', opacity: '1' } },
        shimmer:       { '0%': { backgroundPosition: '-200% 0' }, '100%': { backgroundPosition: '200% 0' } },
        'pulse-ring':  { '0%': { boxShadow: '0 0 0 0 rgb(16 185 129 / 0.45)' }, '100%': { boxShadow: '0 0 0 8px rgb(16 185 129 / 0)' } },
        'tick-up':     { '0%': { backgroundColor: 'rgb(16 185 129 / 0.25)' }, '100%': { backgroundColor: 'transparent' } },
        'tick-down':   { '0%': { backgroundColor: 'rgb(239 68 68 / 0.25)' },  '100%': { backgroundColor: 'transparent' } },
      },
      animation: {
        'fade-rise': 'fade-rise 0.24s var(--ease-emphasized) both',
        'fade-in': 'fade-in 0.16s var(--ease-standard) both',
        pop: 'pop 0.16s var(--ease-emphasized) both',
        'slide-in-right': 'slide-in-right 0.24s var(--ease-emphasized) both',
        'sheet-up': 'sheet-up 0.28s var(--ease-emphasized) both',
        shimmer: 'shimmer 1.6s linear infinite',
        'pulse-ring': 'pulse-ring 1.6s ease-out infinite',
        'tick-up': 'tick-up 0.9s ease-out both',
        'tick-down': 'tick-down 0.9s ease-out both',
      },
    },
  },
  plugins: [],
};
