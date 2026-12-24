import { lazy } from 'react';
import {
  LayoutDashboard, TrendingUp, Activity, Receipt, Target, AlertCircle, Settings as SettingsIcon,
  Shield, ListChecks, Wallet, PieChart, Coins, CreditCard, Repeat, CalendarClock, Home, Brain,
  CheckCheck, Database, Mail, ClipboardCheck, FileText, Landmark, ReceiptText,
  Gauge, Banknote, Compass, Sparkles, Settings2,
} from 'lucide-react';
import { PAGE_ANCHORS } from './anchors';
import type { Accent, NavGroup, NavSection, NavTab, TabComponentProps } from './types';

/*
 * THE navigation registry. Everything that navigates — the desktop sidebar, the mobile bottom bar
 * and "More" sheet, the Cmd/Ctrl+K palette, the header breadcrumb and the page router — reads it.
 *
 * To add a route (e.g. a credit-card benefits page):
 *   1. add a `NavTab` (unique numeric id, label, keywords, `component: lazy(...)`) to an existing
 *      section's `tabs`, or add a new `NavSection` under one of the groups below;
 *   2. optionally list `anchors` for its sections (see anchors.ts) and render <SectionNav> on it.
 * Nothing else needs editing: sidebar, palette, breadcrumb and routing pick it up. URLs stay
 * `/?tab=<id>`, so existing bookmarks keep working.
 *
 * Tabs are code-split: each page is its own chunk, so startup pays for one page and charting
 * libraries load only when a page that draws charts is opened.
 */
const page = <K extends string>(load: () => Promise<Record<K, React.ComponentType<never>>>, name: K) => {
  const loader = () => load().then(m => ({ default: m[name] as React.ComponentType<TabComponentProps> }));
  // `preload` fetches the chunk ahead of a click (hover / focus / idle) without rendering the page.
  return Object.assign(lazy(loader), { preload: loader });
};

const Tab1MarketTrends      = page(() => import('../pages/tabs/Tab1MarketTrends'), 'Tab1MarketTrends');
const Tab2StockAnalysis     = page(() => import('../pages/tabs/Tab2StockAnalysis'), 'Tab2StockAnalysis');
const Tab3MarketForecast    = page(() => import('../pages/tabs/Tab3MarketForecast'), 'Tab3MarketForecast');
const Tab4StockProjections  = page(() => import('../pages/tabs/Tab4StockProjections'), 'Tab4StockProjections');
const Tab5NewsAndCatalysts  = page(() => import('../pages/tabs/Tab5NewsAndCatalysts'), 'Tab5NewsAndCatalysts');
const Tab6MutualFunds       = page(() => import('../pages/tabs/Tab6MutualFunds'), 'Tab6MutualFunds');
const Tab7RiskMatrix        = page(() => import('../pages/tabs/Tab7RiskMatrix'), 'Tab7RiskMatrix');
const StocksHoldingsSignals = page(() => import('../pages/tabs/Tab7RiskMatrix'), 'StocksHoldingsSignals');
const Tab8MyWealth          = page(() => import('../pages/tabs/Tab8MyWealth'), 'Tab8MyWealth');
const Tab9AiAdvisor         = page(() => import('../pages/tabs/Tab9AiAdvisor'), 'Tab9AiAdvisor');
const Tab10Expenses         = page(() => import('../pages/tabs/Tab10Expenses'), 'Tab10Expenses');
const Tab11Cards            = page(() => import('../pages/tabs/Tab11Cards'), 'Tab11Cards');
const Tab12Planning         = page(() => import('../pages/tabs/Tab12Planning'), 'Tab12Planning');
const Tab14Dividends        = page(() => import('../pages/tabs/Tab14Dividends'), 'Tab14Dividends');
const Tab16TodaysActions    = page(() => import('../pages/tabs/Tab16TodaysActions'), 'Tab16TodaysActions');
const Tab17FinancialPlanner = page(() => import('../pages/tabs/Tab17FinancialPlanner'), 'Tab17FinancialPlanner');
const DashboardPage         = page(() => import('../pages/DashboardPage'), 'DashboardPage');
const DataSyncPage          = page(() => import('../pages/DataSyncPage'), 'DataSyncPage');
const DataPlatformPage      = page(() => import('../pages/DataPlatformPage'), 'DataPlatformPage');
const ReconciliationCenterPage = page(() => import('../pages/ReconciliationCenterPage'), 'ReconciliationCenterPage');
const SettingsPage          = page(() => import('../pages/SettingsPage'), 'SettingsPage');
const SetupChecklistPage    = page(() => import('../pages/SetupChecklistPage'), 'SetupChecklistPage');
const ReviewQueue           = page(() => import('../components/ReviewQueue'), 'ReviewQueue');
const CashFlowForecastPage  = page(() => import('../pages/CashFlowForecastPage'), 'CashFlowForecastPage');
const TransactionsPage      = page(() => import('../pages/transactions/TransactionsPage'), 'TransactionsPage');
const SubscriptionsPage     = page(() => import('../pages/SubscriptionsPage'), 'SubscriptionsPage');
const StatementsPage        = page(() => import('../pages/statements/StatementsPage'), 'StatementsPage');
const ChargesPage           = page(() => import('../pages/charges/ChargesPage'), 'ChargesPage');
const CardBenefitsPage       = page(() => import('../pages/cards/CardBenefitsPage'), 'CardBenefitsPage');
const DiscoverPage          = page(() => import('../pages/discover/DiscoverPage'), 'DiscoverPage');

/** Sidebar headings, in order. The desktop rail shows one icon per group. */
export const NAV_GROUPS: readonly NavGroup[] = [
  { id: 'overview',    label: 'Home',            Icon: Gauge,      accent: 'green', tint: 'indigo' },
  { id: 'investments', label: 'Invest',          Icon: TrendingUp, accent: 'green', tint: 'violet' },
  { id: 'money',       label: 'Spend',           Icon: Banknote,   accent: 'green', tint: 'teal' },
  { id: 'cards',       label: 'Cards',           Icon: CreditCard, accent: 'green', tint: 'amber' },
  { id: 'planning',    label: 'Plan',            Icon: Compass,    accent: 'green', tint: 'orange' },
  { id: 'insights',    label: 'Insights',        Icon: Sparkles,   accent: 'green', tint: 'fuchsia' },
  { id: 'data',        label: 'Data & Settings', Icon: Settings2,  accent: 'green', tint: 'sky', utility: true },
];

const tab = (id: number, label: string, component: NavTab['component'], extra: Partial<NavTab> = {}): NavTab =>
  ({ id, label, component, anchors: PAGE_ANCHORS[id as keyof typeof PAGE_ANCHORS], ...extra });

export const NAV_SECTIONS: readonly NavSection[] = [
  // ── Overview ──
  { id: 'dashboard', group: 'overview', label: 'Dashboard', Icon: LayoutDashboard, accent: 'green', tint: 'indigo', mobile: { label: 'Home', order: 1 },
    tabs: [tab(0, 'Dashboard', DashboardPage, { keywords: ['home', 'overview', 'summary'] })] },
  { id: 'networth', group: 'overview', label: 'Net Worth & Risk', Icon: Shield, accent: 'green', tint: 'indigo',
    tabs: [tab(7, 'Net Worth & Risk', Tab7RiskMatrix, { keywords: ['risk score', 'assets', 'diversification', 'allocation'] })] },
  { id: 'actions', group: 'overview', label: 'Action Checklist', Icon: ListChecks, accent: 'green', tint: 'orange',
    tabs: [tab(16, 'Action Checklist', Tab16TodaysActions, { keywords: ['todo', 'today', 'buy', 'sell', 'signals', 'tasks'] })] },

  // ── Investments ──
  { id: 'portfolio', group: 'investments', label: 'My Wealth', Icon: Wallet, accent: 'green', tint: 'teal', mobile: { label: 'Wealth', order: 2 },
    tabs: [tab(8, 'My Wealth', Tab8MyWealth, { keywords: ['portfolio', 'net worth', 'assets', 'fd', 'epf', 'loans', 'insurance'] })] },
  { id: 'discover', group: 'investments', label: 'Discover Investments', Icon: Compass, accent: 'green', tint: 'violet',
    tabs: [tab(32, 'Discover Investments', DiscoverPage, { keywords: ['best stocks', 'best mutual funds', 'ideas', 'screener', 'what to buy', 'recommendations', 'lenses', 'red flags'] })] },
  { id: 'stocks', group: 'investments', label: 'Stocks', Icon: TrendingUp, accent: 'green', tint: 'blue', tabs: [
    tab(13, 'Holdings & Signals', StocksHoldingsSignals, { keywords: ['stocks', 'shares', 'buy', 'sell', 'hold', 'book profit'] }),
    tab(2, 'Stock Insights', Tab2StockAnalysis, { keywords: ['analysis', 'technical', 'watchlist'] }),
    tab(4, 'Price Projections', Tab4StockProjections, { keywords: ['forecast', 'target price'] }),
  ] },
  { id: 'funds', group: 'investments', label: 'Mutual Funds', Icon: PieChart, accent: 'green', tint: 'violet',
    tabs: [tab(6, 'Mutual Funds', Tab6MutualFunds, { keywords: ['mf', 'sip', 'nav', 'amc', 'scheme'] })] },
  { id: 'dividends', group: 'investments', label: 'Dividends', Icon: Coins, accent: 'green', tint: 'green',
    tabs: [tab(14, 'Dividends', Tab14Dividends, { keywords: ['income', 'payout', 'yield'] })] },

  // ── Money ──
  { id: 'cashflow', group: 'money', label: 'Income & Expenses', Icon: Receipt, accent: 'green', tint: 'teal', mobile: { label: 'Spend', order: 3 },
    tabs: [tab(10, 'Income & Expenses', Tab10Expenses, { keywords: ['spending', 'salary', 'budget', 'savings', 'rent'] })] },
  { id: 'transactions', group: 'money', label: 'Transactions', Icon: ReceiptText, accent: 'green', tint: 'sky',
    tabs: [tab(30, 'Transactions', TransactionsPage, { keywords: ['ledger', 'history', 'transfers', 'debits', 'credits'] })] },
  { id: 'cards', group: 'cards', label: 'Cards & Rewards', Icon: CreditCard, accent: 'green', tint: 'amber', mobile: { label: 'Cards', order: 4 },
    tabs: [
      tab(11, 'Cards & Rewards', Tab11Cards, { keywords: ['credit card', 'points', 'benefits', 'cashback', 'statement', 'annual fee'] }),
      tab(31, 'Card Benefits', CardBenefitsPage, { keywords: ['lounge', 'perks', 'milestone', 'fee waiver', 'bank updates', 'variant', 'what changed'] }),
    ] },
  { id: 'subs', group: 'money', label: 'Subscriptions', Icon: Repeat, accent: 'green', tint: 'rose',
    tabs: [tab(21, 'Subscriptions', SubscriptionsPage, { keywords: ['recurring', 'netflix', 'auto debit', 'mandates'] })] },
  { id: 'forecast', group: 'money', label: 'Cash Flow Forecast', Icon: CalendarClock, accent: 'green', tint: 'sky',
    tabs: [tab(20, 'Cash Flow Forecast', CashFlowForecastPage, { keywords: ['projection', 'balance', 'calendar', 'runway'] })] },
  { id: 'charges', group: 'money', label: 'Banking Charges', Icon: Landmark, accent: 'green', tint: 'rose',
    tabs: [tab(26, 'Banking Charges', ChargesPage, { keywords: ['fees', 'penalty', 'gst', 'interest', 'bank charges'] })] },

  // ── Planning ──
  { id: 'household', group: 'planning', label: 'Household Plan', Icon: Home, accent: 'green', tint: 'orange',
    tabs: [tab(17, 'Household Plan', Tab17FinancialPlanner, { keywords: ['planner', 'budget', 'family', 'travel fund', 'sinking fund'] })] },
  { id: 'planning', group: 'planning', label: 'Financial Planning', Icon: Target, accent: 'green', tint: 'orange',
    tabs: [tab(12, 'Financial Planning', Tab12Planning, { keywords: ['goals', 'reminders', 'tax', 'sip', 'ppf', 'nps'] })] },

  // ── Insights & AI ──
  { id: 'markets', group: 'insights', label: 'Markets', Icon: Activity, accent: 'green', tint: 'blue', tabs: [
    tab(1, 'Market Trends', Tab1MarketTrends, { keywords: ['nifty', 'sensex', 'sectors', 'indices'] }),
    tab(3, 'Market Forecast', Tab3MarketForecast, { keywords: ['outlook', 'prediction'] }),
    tab(5, 'News & Catalysts', Tab5NewsAndCatalysts, { keywords: ['headlines', 'events', 'earnings'] }),
  ] },
  { id: 'advisor', group: 'insights', label: 'AI Advisor', Icon: Brain, accent: 'green', tint: 'fuchsia',
    tabs: [tab(9, 'AI Advisor', Tab9AiAdvisor, { keywords: ['chat', 'ask', 'assistant', 'review', 'copilot'] })] },

  // ── Data & Settings ──
  { id: 'review', group: 'data', label: 'Needs Review', Icon: AlertCircle, accent: 'green', tint: 'amber',
    tabs: [tab(19, 'Needs Review', ReviewQueue, { keywords: ['inbox', 'unmatched', 'approve', 'emails'] })] },
  { id: 'recon', group: 'data', label: 'Reconciliation Center', Icon: CheckCheck, accent: 'green', tint: 'teal',
    tabs: [tab(22, 'Reconciliation Center', ReconciliationCenterPage, { keywords: ['issues', 'mismatch', 'integrity', 'checks'] })] },
  { id: 'platform', group: 'data', label: 'Data Platform', Icon: Database, accent: 'green', tint: 'sky',
    tabs: [tab(23, 'Data Platform', DataPlatformPage, { keywords: ['connections', 'accounts', 'aggregator', 'providers'] })] },
  { id: 'statements', group: 'data', label: 'Statements', Icon: FileText, accent: 'green', tint: 'indigo',
    tabs: [tab(25, 'Statements', StatementsPage, { keywords: ['pdf', 'upload', 'documents', 'cas', 'bank statement'] })] },
  { id: 'sync', group: 'data', label: 'Email & Statement Sync', Icon: Mail, accent: 'green', tint: 'sky',
    tabs: [tab(15, 'Email & Statement Sync', DataSyncPage, { keywords: ['gmail', 'import', 'sync now', 'inbox'] })] },
  { id: 'setup', group: 'data', label: 'Setup Checklist', Icon: ClipboardCheck, accent: 'green', tint: 'green',
    tabs: [tab(24, 'Setup Checklist', SetupChecklistPage, { keywords: ['onboarding', 'get started', 'sources'] })] },
  { id: 'settings', group: 'data', label: 'Settings', Icon: SettingsIcon, accent: 'green', tint: 'slate',
    tabs: [tab(18, 'Settings', SettingsPage, { keywords: ['account', 'profile', 'identity', 'llm', 'delete account', 'preferences'] })] },
];

/** Canonical URL of a destination. */
export const tabHref = (tabId: number) => `/?tab=${tabId}`;

/** Tab shown when `?tab=` is missing or unknown. */
export const DEFAULT_TAB_ID = 1;

/** Hue of a page: its section's accent, else its group's, else green. */
export function accentOf(tabId: number, sections: readonly NavSection[] = NAV_SECTIONS): Accent {
  const section = sectionOfTab(tabId, sections);
  return section?.accent ?? (section && groupOf(section)?.accent) ?? 'green';
}

export function groupOf(section: NavSection): NavGroup | undefined {
  return NAV_GROUPS.find(g => g.id === section.group);
}

export function groupLabel(section: NavSection): string | undefined {
  return groupOf(section)?.label ?? section.group;
}

export function sectionOfTab(tabId: number, sections: readonly NavSection[] = NAV_SECTIONS): NavSection | undefined {
  return sections.find(s => s.tabs.some(t => t.id === tabId));
}

export function findTab(tabId: number, sections: readonly NavSection[] = NAV_SECTIONS): NavTab | undefined {
  return sectionOfTab(tabId, sections)?.tabs.find(t => t.id === tabId);
}

export function isKnownTab(tabId: number, sections: readonly NavSection[] = NAV_SECTIONS): boolean {
  return Number.isInteger(tabId) && sectionOfTab(tabId, sections) !== undefined;
}

/** Page title + breadcrumb trail for the header. */
export function headerFor(tabId: number, sections: readonly NavSection[] = NAV_SECTIONS) {
  const section = sectionOfTab(tabId, sections) ?? sections[0];
  const t = section.tabs.find(x => x.id === tabId) ?? section.tabs[0];
  const multi = section.tabs.length > 1;
  // A group holding just this section (Cards) would only repeat the section's name.
  const soleSection = section.group !== undefined && sections.filter(s => s.group === section.group).length === 1;
  const trail = [soleSection ? undefined : groupLabel(section), multi ? section.label : undefined].filter((x): x is string => !!x);
  return { title: multi ? t.label : section.label, trail, section };
}

/** Sections pinned to the mobile bottom bar, in order. */
export function mobilePrimary(sections: readonly NavSection[] = NAV_SECTIONS): NavSection[] {
  return sections.filter(s => s.mobile).sort((a, b) => a.mobile!.order - b.mobile!.order);
}

/** Sections grouped under their NAV_GROUPS heading, skipping empty groups. Unknown group strings
 *  (plain labels in test fixtures) become their own heading, in first-seen order. */
export function groupedSections(sections: readonly NavSection[] = NAV_SECTIONS, groups: readonly NavGroup[] = NAV_GROUPS) {
  const out: Array<{ id: string; label: string; Icon?: NavGroup['Icon']; accent?: Accent; tint?: Accent; utility?: boolean; sections: NavSection[] }> = [];
  const byId = new Map<string, (typeof out)[number]>();
  for (const g of groups) {
    const entry = { id: g.id, label: g.label, Icon: g.Icon, accent: g.accent, tint: g.tint, utility: g.utility, sections: [] as NavSection[] };
    byId.set(g.id, entry);
    out.push(entry);
  }
  for (const s of sections) {
    const key = s.group ?? '';
    let entry = byId.get(key);
    if (!entry) {
      entry = { id: key, label: key, sections: [] };
      byId.set(key, entry);
      out.push(entry);
    }
    entry.sections.push(s);
  }
  return out.filter(g => g.sections.length > 0);
}

export type { NavSection, NavTab, NavGroup, SectionAnchor, PaletteEntry, Accent } from './types';
