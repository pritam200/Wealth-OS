import type { SectionAnchor } from './types';

/**
 * In-page section anchors for the long pages, keyed by tab id. The SAME list feeds the sticky
 * pill bar on the page (`<SectionNav items={PAGE_ANCHORS[8]} />`) and the command palette's
 * "section" results, so adding a section means adding one line here plus an `id` on the page.
 * Order is page order.
 */
export const PAGE_ANCHORS = {
  // Dashboard
  0: [
    { id: 'dash-networth', label: 'Net worth', keywords: ['hero', 'assets', 'liabilities'] },
    { id: 'dash-cashflow', label: 'Cash flow', keywords: ['income', 'expenses', 'performance'] },
    { id: 'dash-upcoming', label: 'SIPs & activity', keywords: ['sip', 'recent', 'transactions'] },
    { id: 'dash-charges', label: 'Charges & cards', keywords: ['banking charges', 'card benefits', 'fees'] },
    { id: 'dash-alerts', label: 'Alerts & insights', keywords: ['dues', 'ai'] },
    { id: 'dash-modules', label: 'All modules', keywords: ['jump', 'shortcuts', 'links'] },
  ],
  // Mutual Funds
  6: [
    { id: 'mf-overview', label: 'My funds', keywords: ['summary', 'portfolio', 'invested', 'returns', 'holdings', 'signals', 'nav'] },
    { id: 'mf-ideas', label: 'Ideas', keywords: ['best funds', 'top funds', 'what to buy', 'invest my savings', 'deploy', 'surplus', 'ai recommendations', 'advice'] },
    { id: 'mf-performance', label: 'Performance', keywords: ['allocation', 'benchmark', 'nifty', 'sharpe', 'risk'] },
    { id: 'mf-activity', label: 'SIPs & activity', keywords: ['sip schedules', 'installments', 'recurring', 'recent purchases', 'buys', 'redemptions', 'reinvest'] },
    { id: 'mf-terms-view', label: 'Exit loads & tax', keywords: ['exit load', 'specified', 'debt fund tax', 'scheme terms'] },
  ],
  // Net Worth & Risk
  7: [
    { id: 'risk-score', label: 'Risk score', keywords: ['gauge', 'allocation', 'diversification', 'recommendations'] },
    { id: 'risk-summary', label: 'Net worth summary', keywords: ['assets', 'equity', 'fixed income'] },
    { id: 'risk-investments', label: 'Investments', keywords: ['stocks', 'funds', 'holdings'] },
    { id: 'risk-liabilities', label: 'Liabilities', keywords: ['loans', 'emi', 'debt'] },
    { id: 'risk-projections', label: 'Wealth projections', keywords: ['calculator', 'growth'] },
  ],
  // My Wealth
  8: [
    { id: 'wealth-networth', label: 'Net worth', keywords: ['summary', 'trend', 'total'] },
    { id: 'wealth-liquid', label: 'Liquid assets', keywords: ['cash', 'bank', 'accounts', 'rebalancing'] },
    { id: 'wealth-equity', label: 'Equity & funds', keywords: ['stocks', 'mutual funds', 'holdings'] },
    { id: 'wealth-target-mix', label: 'Target mix', keywords: ['rebalance', 'asset allocation', 'drift', 'target'] },
    { id: 'wealth-concentration', label: 'Concentration risk', keywords: ['sector', 'overweight'] },
    { id: 'wealth-fixed', label: 'Fixed income', keywords: ['fd', 'rd', 'epf', 'provident fund', 'deposits'] },
    { id: 'wealth-other', label: 'Other assets & liabilities', keywords: ['property', 'loans', 'insurance', 'emi'] },
    { id: 'wealth-income', label: 'Passive income', keywords: ['dividends'] },
    { id: 'wealth-projections', label: 'Projections', keywords: ['calculator', 'growth', 'future'] },
  ],
  // Income & Expenses
  10: [
    { id: 'cashflow-savings', label: 'Savings', keywords: ['ratio', 'rate'] },
    { id: 'cashflow-money', label: 'Income & expenses', keywords: ['salary', 'spending', 'bills'] },
    { id: 'cashflow-plan', label: 'Investment plan', keywords: ['sip', 'monthly', 'scheduled'] },
    { id: 'cashflow-rent', label: 'Rent', keywords: ['hra', 'landlord'] },
    { id: 'cashflow-merchants', label: 'Where it goes', keywords: ['merchants', 'categories', 'spend'] },
  ],
  // Cards & Rewards
  11: [
    { id: 'cards-overview', label: 'Overview', keywords: ['dues', 'utilisation', 'limit'] },
    { id: 'cards-optimizer', label: 'Which card to use', keywords: ['best card', 'optimizer', 'rewards rate'] },
    { id: 'cards-points', label: 'Points & redemption', keywords: ['points', 'wallet', 'redeem', 'smartbuy', 'statement credit'] },
    { id: 'cards-review', label: 'Yearly review', keywords: ['annual fee', 'keep', 'cancel', 'downgrade', 'spend plan', 'fee waiver'] },
    { id: 'cards-terms', label: 'Card terms', keywords: ['benefits', 'lounge', 'milestone', 'forex', 'boarding', 'changelog', 'verified'] },
    { id: 'cards-mine', label: 'My cards & statements', keywords: ['credit card', 'statement', 'charges', 'add card'] },
    { id: 'cards-explore', label: 'Explore cards', keywords: ['new card', 'which card to get', 'compare', 'benefits guide'] },
  ],
  // Financial Planning
  12: [
    { id: 'planning-reminders', label: 'Reminders', keywords: ['due', 'bills', 'alerts'] },
    { id: 'planning-sips', label: 'Scheduled investments', keywords: ['sip', 'ppf', 'nps'] },
    { id: 'planning-goals', label: 'Financial goals', keywords: ['targets', 'savings'] },
    { id: 'planning-tax', label: 'Tax summary', keywords: ['80c', 'capital gains', 'itr'] },
  ],
  // Household Plan
  17: [
    { id: 'household-overview', label: 'Plan overview', keywords: ['budget', 'limit', 'monthly'] },
    { id: 'household-spend', label: 'Log a spend', keywords: ['add expense', 'quick add'] },
    { id: 'household-categories', label: 'Category boxes', keywords: ['planner', 'envelopes'] },
    { id: 'household-travel', label: 'Travel funds', keywords: ['sinking fund', 'trip', 'vacation'] },
    { id: 'household-review', label: 'Month-end review', keywords: ['reflection', 'insights'] },
  ],
  // Settings
  18: [
    { id: 'settings-identity', label: 'Financial identity', keywords: ['pan', 'name aliases', 'email', 'profile'] },
    { id: 'settings-danger', label: 'Delete account', keywords: ['danger', 'remove data', 'close'] },
  ],
  // Banking Charges
  26: [
    { id: 'charges-summary', label: 'Summary', keywords: ['total', 'kpi'] },
    { id: 'charges-alerts', label: 'Alerts', keywords: ['flags', 'penalties'] },
    { id: 'charges-trends', label: 'Trends', keywords: ['by month', 'by category', 'by bank'] },
    { id: 'charges-fees', label: 'Fees & comparison', keywords: ['annual fees', 'renewals', 'compare'] },
    { id: 'charges-all', label: 'All charges', keywords: ['list', 'table', 'filter'] },
  ],
} as const satisfies Record<number, readonly SectionAnchor[]>;
