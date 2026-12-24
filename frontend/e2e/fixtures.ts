import type { Page, Route } from '@playwright/test';

export type MockMode = 'full' | 'empty' | 'error';

const today = new Date();
const iso = (offsetDays: number) => {
  const d = new Date(today);
  d.setDate(d.getDate() + offsetDays);
  return d.toISOString().slice(0, 10);
};

const idx = (value: number, changePercent: number) => ({ value, change: value * changePercent / 100, changePercent });

const stockHoldings = [
  { id: 1, portfolioId: 1, symbol: 'RELIANCE.NS', name: 'Reliance Industries Ltd', quantity: 120, averageCost: 2210.5, currentPrice: 2894.2, investedValue: 265260, currentValue: 347304, pnl: 82044, pnlPercent: 30.93, weightPercent: 14.2, broker: 'Zerodha', buyDate: '2023-04-12', xirr: 19.4, valuationBasis: 'MARKET', verificationState: 'VERIFIED' },
  { id: 2, portfolioId: 1, symbol: 'HDFCBANK.NS', name: 'HDFC Bank Ltd', quantity: 200, averageCost: 1620, currentPrice: 1544.8, investedValue: 324000, currentValue: 308960, pnl: -15040, pnlPercent: -4.64, weightPercent: 12.6, broker: 'Zerodha', buyDate: '2022-11-03', xirr: -2.1, valuationBasis: 'MARKET', verificationState: 'UNVERIFIED' },
  { id: 3, portfolioId: 1, symbol: 'INFY.NS', name: 'Infosys Ltd', quantity: 90, averageCost: 1480, currentPrice: 1712.35, investedValue: 133200, currentValue: 154111.5, pnl: 20911.5, pnlPercent: 15.7, weightPercent: 6.3, broker: 'Groww', buyDate: '2023-08-21', xirr: 12.8, valuationBasis: 'MARKET' },
  { id: 4, portfolioId: 1, symbol: 'TCS.NS', name: 'Tata Consultancy Services Ltd', quantity: 40, averageCost: 3320, currentPrice: 3980.1, investedValue: 132800, currentValue: 159204, pnl: 26404, pnlPercent: 19.88, weightPercent: 6.5, broker: 'Groww', buyDate: '2023-01-09', xirr: 14.2, valuationBasis: 'STALE' },
];
const mfHoldings = [
  { id: 11, portfolioId: 1, symbol: 'AXIS-BLUECHIP-DG.MF', name: 'Axis Bluechip Fund - Direct Plan - Growth', quantity: 2450.123, averageCost: 41.2, currentPrice: 58.9, investedValue: 100945, currentValue: 144307, pnl: 43362, pnlPercent: 42.96, weightPercent: 5.9, folio: '9120031', amfiSchemeCode: '120503', buyDate: '2021-06-15', xirr: 14.7, valuationBasis: 'MARKET' },
  { id: 12, portfolioId: 1, symbol: 'PARAG-FLEXICAP-DG.MF', name: 'Parag Parikh Flexi Cap Fund - Direct Plan - Growth', quantity: 3100.5, averageCost: 52.3, currentPrice: 81.7, investedValue: 162161, currentValue: 253307, pnl: 91146, pnlPercent: 56.2, weightPercent: 10.3, folio: '12330011', amfiSchemeCode: '122639', buyDate: '2020-09-01', xirr: 18.1, valuationBasis: 'MARKET' },
  { id: 13, portfolioId: 1, symbol: 'HDFC-MIDCAP-DG.MF', name: 'HDFC Mid-Cap Opportunities Fund - Direct Plan - Growth', quantity: 1280.77, averageCost: 98.1, currentPrice: 171.4, investedValue: 125643, currentValue: 219523, pnl: 93880, pnlPercent: 74.7, weightPercent: 9.0, folio: '4410022', amfiSchemeCode: '118989', buyDate: '2020-02-10', xirr: 21.3, valuationBasis: 'MARKET' },
  { id: 14, portfolioId: 1, symbol: 'ICICIPRU-LIQUID-G.MF', name: 'ICICI Prudential Liquid Fund - Growth', quantity: 540.2, averageCost: 330, currentPrice: 341.2, investedValue: 178266, currentValue: 184317, pnl: 6051, pnlPercent: 3.39, weightPercent: 7.5, folio: '700110', buyDate: '2024-02-10', xirr: 6.9, valuationBasis: 'COST' },
];
const allHoldings = [...stockHoldings, ...mfHoldings];
const sum = (xs: number[]) => xs.reduce((a, b) => a + b, 0);

const portfolioSummary = {
  portfolioId: 1, name: 'Primary',
  totalInvested: sum(allHoldings.map(h => h.investedValue)),
  currentValue: sum(allHoldings.map(h => h.currentValue)),
  totalPnl: sum(allHoldings.map(h => h.pnl)),
  totalPnlPercent: 21.4, dayChange: 5120.4, dayChangePercent: 0.42, beta: 0.94, sharpeRatio: 1.12, volatility: 14.2, maxDrawdown: -11.3, cagr: 16.4, xirr: 17.2,
  stocksInvested: sum(stockHoldings.map(h => h.investedValue)), stocksCurrentValue: sum(stockHoldings.map(h => h.currentValue)),
  mfInvested: sum(mfHoldings.map(h => h.investedValue)), mfCurrentValue: sum(mfHoldings.map(h => h.currentValue)),
  holdings: allHoldings,
  allocation: [
    { label: 'Large Cap', value: 640000, percent: 42 }, { label: 'Mid Cap', value: 219523, percent: 14 },
    { label: 'Flexi Cap', value: 253307, percent: 17 }, { label: 'Liquid', value: 184317, percent: 12 }, { label: 'IT', value: 154111, percent: 10 },
  ],
  lastUpdated: new Date().toISOString(),
};

const wealthSummary = {
  stocksValue: sum(stockHoldings.map(h => h.currentValue)), mfValue: sum(mfHoldings.map(h => h.currentValue)),
  fdValue: 500000, rdValue: 120000, epfValue: 640000, otherAssetsValue: 350000, cashValue: 285000,
  loansOutstanding: 1850000, cardDues: 42300, totalLiabilities: 1892300,
  totalAssets: 3900000, netWorth: 2007700,
  equityPercent: 52, debtPercent: 30, otherPercent: 12, cashPercent: 6,
  equityInvested: 1380000, equityCurrent: 1700000, equityPnl: 320000, equityPnlPercent: 23.2,
  stockCount: 4, mfCount: 4,
  topStockExposures: [{ label: 'RELIANCE', value: 347304, percentOfTotalAssets: 8.9, percentOfEquity: 20.4, holdingCount: 1, sector: 'Energy' }],
  sectorExposures: [
    { label: 'Financials', value: 308960, percentOfTotalAssets: 7.9, percentOfEquity: 18, holdingCount: 1, sector: 'Financials' },
    { label: 'Energy', value: 347304, percentOfTotalAssets: 8.9, percentOfEquity: 20, holdingCount: 1, sector: 'Energy' },
  ],
  concentrationFlags: [{ type: 'SINGLE_STOCK', label: 'RELIANCE', percent: 20.4, severity: 'MODERATE', message: 'Reliance is 20.4% of equity — above the 20% guideline.' }],
  sectorCoveragePercent: 88, sectorScopeNote: 'Sector data covers direct stocks only.', dataQuality: 'FULL', dataGaps: [],
};

const trackingSummary = {
  fds: [{ id: 1, bank: 'HDFC Bank', principal: 500000, rate: 7.1, compounding: 'QUARTERLY', autoRenew: true, startDate: '2024-03-01', maturityDate: iso(120), maturityValue: 560000, currentValue: 531000, interestEarned: 31000, daysToMaturity: 120, status: 'ACTIVE' }],
  rds: [{ id: 1, bank: 'SBI', monthlyAmount: 10000, rate: 6.5, startDate: '2024-01-01', tenureMonths: 24, monthsElapsed: 12, totalDeposited: 120000, currentValue: 124000, projectedCorpus: 258000, interestEarned: 4000, progressPercent: 50, status: 'ACTIVE' }],
  loans: [{ id: 1, name: 'Home Loan', type: 'HOME', emi: 38000, outstanding: 1850000, rate: 8.4, remainingMonths: 72, totalPayable: 2736000, totalInterestPayable: 886000, repaidPercent: 28 }],
  otherAssets: [{ id: 1, name: 'Gold (physical)', category: 'GOLD', value: 350000, note: '', asOf: iso(-30) }],
  epfAccounts: [{ id: 1, employer: 'Acme Corp', currentBalance: 640000, monthlyContribution: 7200, rate: 8.25, asOfDate: iso(-30), projected5Y: 1100000, annualInterest: 52800 }],
  totalFdPrincipal: 500000, totalFdMaturityValue: 560000, totalFdCurrentValue: 531000, totalFdInterest: 31000, totalRdMonthly: 10000,
  totalRdCorpus: 258000, totalRdCurrentValue: 124000, totalOtherAssets: 350000, totalEpf: 640000, totalLoanOutstanding: 1850000, totalMonthlyEmi: 38000,
};

const cards = [
  { id: 1, name: 'HDFC Regalia Gold', issuer: 'HDFC Bank', network: 'VISA', lastFour: '4821', annualFee: 2500, pointValue: 0.5, pointsBalance: 18420, billingDay: 8, dueDay: 28, benefits: '4 reward points per ₹150 spent\n12 complimentary domestic lounge visits a year\nFee waiver on ₹4 lakh annual spend\nWelcome benefit: ₹2,500 voucher on first spend\nMilestone: ₹1,500 voucher on ₹1.5 lakh quarterly spend', bestFor: 'Travel & dining', rewardRates: { Dining: 5, Travel: 4, Shopping: 2, Others: 1 }, pointsCashValue: 9210, currentDue: 28450, currentDueDate: iso(9), creditLimit: 300000 },
  { id: 2, name: 'Axis Ace', issuer: 'Axis Bank', network: 'MASTERCARD', lastFour: '7733', annualFee: 499, pointValue: 1, pointsBalance: 0, billingDay: 15, dueDay: 5, benefits: '5% cashback on bill payments via Google Pay\n2% cashback on everything else\n4 lounge visits a year', bestFor: 'Bills & UPI', rewardRates: { Bills: 5, Others: 2 }, pointsCashValue: 0, currentDue: 13850, currentDueDate: iso(3), creditLimit: 150000 },
];

const expenseSummary = { total: 84250, byCategory: { Groceries: 14200, 'Food Delivery': 6400, Travel: 12800, Bills: 18600, Shopping: 11250, Fuel: 5200, Medical: 3800, EMI: 38000, 'Bank Charges': 1450 }, transfers: 56000 };
const expenses = [
  { id: 1, description: 'Swiggy order', amount: 642, category: 'Food Delivery', expenseDate: iso(-1), merchant: 'Swiggy', paymentMethod: 'CARD', cashAccountId: null, sourceEmailId: 'em1', note: null, createdAt: iso(-1), refundOfExpenseId: null, spending: true },
  { id: 2, description: 'BigBasket weekly groceries', amount: 3180, category: 'Groceries', expenseDate: iso(-2), merchant: 'BigBasket', paymentMethod: 'UPI', cashAccountId: 1, sourceEmailId: null, note: null, createdAt: iso(-2), refundOfExpenseId: null, spending: true },
  { id: 3, description: 'HDFC credit card bill payment', amount: 28450, category: 'Account Transfer', expenseDate: iso(-3), merchant: 'HDFC Bank', paymentMethod: 'NETBANKING', cashAccountId: 1, sourceEmailId: 'em2', note: null, createdAt: iso(-3), refundOfExpenseId: null, spending: false },
  { id: 4, description: 'Annual fee GST', amount: 450, category: 'Bank Charges', expenseDate: iso(-5), merchant: 'HDFC Bank', paymentMethod: 'CARD', cashAccountId: null, sourceEmailId: 'em3', note: null, createdAt: iso(-5), refundOfExpenseId: null, spending: true },
  { id: 5, description: 'Uber ride refund', amount: -240, category: 'Travel', expenseDate: iso(-6), merchant: 'Uber', paymentMethod: 'UPI', cashAccountId: null, sourceEmailId: null, note: null, createdAt: iso(-6), refundOfExpenseId: 9, spending: true },
];
const incomeSummary = { total: 215000, bySource: { Salary: 185000, Dividend: 6400, Interest: 8600, Freelance: 15000 }, unmatchedSales: 0 };
const incomes = [
  { id: 1, description: 'Salary — Acme Corp', amount: 185000, source: 'Salary', incomeDate: iso(-8), payer: 'Acme Corp', paymentMethod: 'NEFT', sourceEmailId: 'em9', note: null, createdAt: iso(-8) },
  { id: 2, description: 'Dividend RELIANCE', amount: 6400, source: 'Dividend', incomeDate: iso(-12), payer: 'Reliance', paymentMethod: null, sourceEmailId: null, note: null, createdAt: iso(-12) },
];

const scheduled = [
  { sourceKind: 'RECURRING_INVESTMENT', sourceId: 1, investmentType: 'SIP', label: 'Parag Parikh Flexi Cap SIP', amount: 15000, frequency: 'MONTHLY', dueDayOfMonth: 5, sourceAccountId: 1, destination: 'PARAG-FLEXICAP-DG.MF', status: 'ACTIVE', startDate: '2020-09-05', nextInstallmentDate: iso(4) },
  { sourceKind: 'RECURRING_INVESTMENT', sourceId: 2, investmentType: 'SIP', label: 'HDFC Mid-Cap SIP', amount: 10000, frequency: 'MONTHLY', dueDayOfMonth: 10, sourceAccountId: 1, destination: 'HDFC-MIDCAP-DG.MF', status: 'ACTIVE', startDate: '2020-02-10', nextInstallmentDate: iso(9) },
  { sourceKind: 'RECURRING_DEPOSIT', sourceId: 3, investmentType: 'RD', label: 'SBI Recurring Deposit', amount: 10000, frequency: 'MONTHLY', dueDayOfMonth: 1, sourceAccountId: null, destination: 'SBI', status: 'ACTIVE', startDate: '2024-01-01', nextInstallmentDate: iso(21) },
];
const recurring = scheduled.filter(s => s.sourceKind === 'RECURRING_INVESTMENT').map((s, i) => ({
  id: s.sourceId, type: 'SIP', frequency: 'MONTHLY', label: s.label, linkedSymbol: s.destination, sourceAccountId: 1, mandateRef: null, amount: s.amount, startDate: s.startDate,
  nextInstallmentDate: s.nextInstallmentDate, tenureMonths: null, status: 'ACTIVE',
  installments: [
    { dueDate: iso(-56 + i), status: 'COMPLETED', expectedAmount: s.amount, actualAmount: s.amount },
    { dueDate: iso(-26 + i), status: i ? 'PARTIAL' : 'COMPLETED', expectedAmount: s.amount, actualAmount: i ? s.amount - 2500 : s.amount },
    { dueDate: s.nextInstallmentDate, status: 'UPCOMING', expectedAmount: s.amount, actualAmount: null },
  ], completedCount: 40, missedCount: 0, amountHistory: [],
}));

const accounts = [
  { id: 1, name: 'HDFC Savings', bank: 'HDFC Bank', lastFour: '0912', accountType: 'SAVINGS', balance: 214500, asOf: iso(-1), active: true },
  { id: 2, name: 'SBI Salary', bank: 'SBI', lastFour: '3341', accountType: 'SAVINGS', balance: 70500, asOf: iso(-1), active: true },
];

const dataTransactions = Array.from({ length: 14 }, (_, i) => ({
  id: 100 + i, accountId: 1, assetId: null, type: ['BUY', 'SELL', 'DIVIDEND', 'SIP', 'TRANSFER', 'CHARGE'][i % 6],
  occurredOn: iso(-i * 3), tradeDate: iso(-i * 3), description: `Transaction ${i + 1}`, symbol: ['RELIANCE', 'INFY', 'HDFCBANK'][i % 3], quantity: 10 + i, price: 1500 + i * 12, amount: 15000 + i * 1200,
  reconStatus: ['VERIFIED', 'PENDING', 'DUPLICATE', 'MATCHED'][i % 4], source: i % 3 ? 'EMAIL' : 'STATEMENT', sourceStatementId: i % 3 ? null : 77, sourceEmailId: i % 3 ? `em${i}` : null,
}));

const chBucket = (key: string, label: string, total: number, count = 1) => ({ key, label, total, base: Math.round(total / 1.18), gst: Math.round(total - total / 1.18), count });
const chargeItem = (id: number, label: string, cat: string, total: number, off: number, extra = {}) => ({
  id, institution: 'HDFC Bank', accountMask: '4321', accountLabel: 'HDFC Regalia', description: label, date: iso(off), baseAmount: Math.round(total / 1.18), gstAmount: Math.round(total - total / 1.18), totalAmount: total,
  category: cat, categoryLabel: label, status: 'DETECTED', possible: false, counted: true, confidence: 0.92, ruleId: 'R1', evidence: label, recurring: false, expected: true, flags: [], statementId: 4, sourceType: 'STATEMENT', ...extra,
});
const chargesPage = { items: [chargeItem(1, 'Annual fee', 'ANNUAL_FEE', 2500, -9, { flags: [{ flag: 'AVOIDABLE', reason: 'Waived above Rs 3L spend' }] }), chargeItem(2, 'Late payment fee', 'LATE_FEE', 1200, -20), chargeItem(3, 'Forex markup', 'FOREX', 540, -3, { possible: true, status: 'POSSIBLE', counted: false })], page: 0, size: 25, totalItems: 3, countedTotal: 3700, possibleTotal: 540 };
const stmtItem = (id: number, type: string, inst: string, status: string, extra = {}) => ({ id, type, typeLabel: type === 'CREDIT_CARD' ? 'Credit card' : type === 'MF_CAS' ? 'Mutual fund CAS' : 'Bank', institution: inst, accountMask: '4321', periodStart: iso(-60), periodEnd: iso(-30), statementDate: iso(-30), importedAt: iso(-25), originalFilename: `${inst}-statement-${id}.pdf`, format: 'PDF', source: 'GMAIL', processingStatus: status, reconciliationStatus: 'RECONCILED', processingNote: null, extractedCount: 42, importedCount: 40, duplicateCount: 2, failedCount: 0, passwordProtected: false, sizeBytes: 182340, arrivalCount: 1, exactDuplicate: false, probableDuplicate: false, probableDuplicateOfId: null, lastProcessedAt: iso(-25), ...extra });
const statementsPage = { items: [stmtItem(4, 'CREDIT_CARD', 'HDFC Bank', 'PROCESSED'), stmtItem(5, 'MF_CAS', 'CAMS', 'PARTIAL', { failedCount: 3, reconciliationStatus: 'DIFFERENCES' }), stmtItem(6, 'BANK', 'ICICI Bank', 'FAILED', { passwordProtected: true, processingNote: 'Password required' })], page: 0, size: 25, total: 3, totalPages: 1 };
const chargesSummary = {
  year: 2026, asOf: iso(0), thisMonth: chBucket('2026-12', 'Dec 2026', 1450, 3), thisYear: chBucket('2026', '2026', 9870, 14),
  totalThisMonth: 1450, totalThisYear: 9870,
  flaggedCount: 2, flaggedAmount: 1700, avoidableCount: 1, avoidableAmount: 1200, possibleCount: 1, possibleAmount: 500,
  byBank: [chBucket('HDFC', 'HDFC Bank', 6200, 8), chBucket('ICICI', 'ICICI Bank', 3670, 6)],
  byCategory: [chBucket('ANNUAL_FEE', 'Annual fees', 4500), chBucket('LATE_FEE', 'Late payment', 1200), chBucket('GST', 'GST on charges', 1800), chBucket('FOREX', 'Forex markup', 2370)].map(b => ({ ...b, category: b.key, amount: b.total })),
  byAccount: [chBucket('hdfc-regalia', 'HDFC Regalia', 6200, 8)],
  byMonth: [chBucket('2026-10', 'Oct', 2100), chBucket('2026-11', 'Nov', 1800), chBucket('2026-12', 'Dec', 1450)],
  yearly: [{ year: 2025, total: 8200, count: 11 }, { year: 2026, total: 9870, count: 14 }],
  annualFees: [], comparison: [], availableYears: [2025, 2026],
  alerts: [{ chargeId: 1, flag: 'AVOIDABLE', message: 'Possible duplicate annual fee', institution: 'HDFC Bank', accountLabel: 'HDFC Regalia', category: 'ANNUAL_FEE', categoryLabel: 'Annual fee', date: iso(-9), amount: 2500, statementId: 4 }],
};

const marketOverview = {
  nifty50: idx(24850.45, 0.42), bankNifty: idx(53120.3, -0.18), sensex: idx(81520.1, 0.38), niftyMidcap: idx(58210.7, 0.91),
  sectors: [{ sector: 'IT', changePercent: 1.2, trend: 'UP' }, { sector: 'Banks', changePercent: -0.4, trend: 'DOWN' }, { sector: 'Auto', changePercent: 0.7, trend: 'UP' }, { sector: 'Pharma', changePercent: 0.1, trend: 'FLAT' }],
  lastUpdated: new Date().toISOString(),
};

const history = Array.from({ length: 90 }, (_, i) => {
  const base = 2400 + Math.sin(i / 8) * 90 + i * 3;
  return { date: iso(-(90 - i)), open: base, high: base + 18, low: base - 20, close: base + 6, volume: 1_000_000 + i * 5000 };
});

const redemptions = [{ id: 1, symbol: 'SBI-SMALLCAP-DG.MF', fundName: 'SBI Small Cap Fund', unitsRedeemed: 420.5, navAtRedemption: 162.3, redeemedAmount: 68245, investedValueAtRedemption: 50000, redemptionDate: iso(-20), holdingPeriodDays: 640, gainType: 'LTCG', capitalGain: 18245, estimatedTax: 2280, reinvestedAmount: 25000, status: 'ACTIVE', reinvestments: [{ id: 1, amount: 25000, date: iso(-10), targetFund: 'Parag Parikh Flexi Cap', note: null }], cashRemaining: 43245 }];

const mfTransactions = [
  { id: 1, holdingId: 12, symbol: 'PARAG-FLEXICAP-DG.MF', fundName: 'Parag Parikh Flexi Cap Fund', type: 'BUY', quantity: 183.2, price: 81.9, totalAmount: 15000, charges: 0, transactionDate: iso(-4), notes: 'SIP', broker: null, folio: '12330011', createdAt: iso(-4) },
  { id: 2, holdingId: 13, symbol: 'HDFC-MIDCAP-DG.MF', fundName: 'HDFC Mid-Cap Opportunities', type: 'BUY', quantity: 58.3, price: 171.4, totalAmount: 10000, charges: 0, transactionDate: iso(-6), notes: 'SIP', broker: null, folio: '4410022', createdAt: iso(-6) },
];

type Handler = unknown | ((url: URL, method: string) => unknown);
const FULL: Array<[RegExp, Handler]> = [
  [/^\/api\/market\/overview/, marketOverview],
  [/^\/api\/market\/history\//, history],
  [/^\/api\/market\/quote\//, { symbol: 'RELIANCE.NS', name: 'Reliance Industries Ltd', price: 2894.2, change: 12.4, changePercent: 0.43, open: 2880, high: 2905, low: 2871, previousClose: 2881.8, volume: 4200000, marketCap: 1958000000000, pe: 24.3, week52High: 3025, week52Low: 2220 }],
  [/^\/api\/market\/search/, []],
  [/^\/api\/portfolios\/combined-summary/, portfolioSummary],
  [/^\/api\/portfolios\/\d+\/summary/, portfolioSummary],
  [/^\/api\/portfolios\/integrity-check/, { totalHoldings: 8, issueCount: 0, issues: [] }],
  [/^\/api\/portfolios\/mf-transactions/, mfTransactions],
  [/^\/api\/portfolios\/\d+\/holdings\/\d+\/transactions/, mfTransactions],
  [/^\/api\/portfolios$/, [{ id: 1, name: 'Primary', description: 'Main', createdAt: iso(-900) }]],
  [/^\/api\/wealth\/summary/, wealthSummary],
  [/^\/api\/tracking\/summary/, trackingSummary],
  [/^\/api\/tracking\/fd/, trackingSummary.fds],
  [/^\/api\/tracking\/rd/, trackingSummary.rds],
  [/^\/api\/tracking\/loan/, trackingSummary.loans],
  [/^\/api\/tracking\/epf/, trackingSummary.epfAccounts],
  [/^\/api\/tracking\/other/, trackingSummary.otherAssets],
  [/^\/api\/reconciliation\/report/, { issues: [] }],
  [/^\/api\/expenses\/summary/, expenseSummary],
  [/^\/api\/expenses\/merchant-rules/, []],
  [/^\/api\/expenses\/miscategorized/, []],
  [/^\/api\/expenses/, expenses],
  [/^\/api\/income\/summary/, incomeSummary],
  [/^\/api\/income/, incomes],
  [/^\/api\/cards\/detected/, []],
  [/^\/api\/cards\/charges/, { statementsChecked: 3, bankChargesTotal: 1450, unusualCount: 1, statements: [] }],
  [/^\/api\/cards\/catalog/, [{ name: 'SBI Cashback', issuer: 'SBI Card', network: 'VISA', bestFor: 'Online', annualFee: 999, pointValue: 1, benefits: ['5% cashback online'], rewardRates: { Online: 5, Others: 1 } }]],
  [/^\/api\/cards\/categories/, ['Dining', 'Travel', 'Shopping', 'Bills', 'Others']],
  [/^\/api\/cards\/points-tips/, [{ cardId: 1, cardName: 'HDFC Regalia Gold', pointsBalance: 18420, cashValue: 9210, bestValue: 14736, recommendation: 'Redeem against travel via SmartBuy for 0.8/pt.' }]],
  [/^\/api\/cards\/optimizer\/catalog-all/, { spendWindow: { days: 180, observedSpend: 410000, projectedAnnualSpend: 820000, coverage: 0.9, note: null, byCategory: [{ category: 'Groceries', observedAmount: 90000, projectedAnnual: 180000, txnCount: 80 }] }, trustworthy: true, caveats: [], candidates: [{ cardId: null, cardName: 'SBI Cashback', annualFee: 999, projectedAnnualRewards: 12400, netValue: 11401, breakEvenSpend: 99900, feeWaiverSpend: 200000, verdict: 'WORTH_IT', verdictBasis: 'Based on 6 months of spend' }] }],
  [/^\/api\/cards\/recommend/, [{ cardId: 1, cardName: 'HDFC Regalia Gold', issuer: 'HDFC Bank', rewardRate: 4, expectedReward: 400, reason: 'Best reward rate for Dining', best: true, fromCatalog: false, eligible: true }]],
  [/^\/api\/cards\/\d+\/statements/, []],
  [/^\/api\/cards$/, cards],
  [/^\/api\/scheduled-investments/, scheduled],
  [/^\/api\/recurring-investments/, recurring],
  [/^\/api\/redemptions\/\d+\/deployment-plan/, { tranches: [{ label: 'Tranche 1', amount: 15000, percentOfTotal: 35, trigger: 'Immediately' }], suitableFunds: ['Nifty 50 Index'], basis: 'Based on your risk profile' }],
  [/^\/api\/redemptions/, redemptions],
  [/^\/api\/ledger\/accounts/, accounts],
  [/^\/api\/ledger\/cash-total/, { totalCash: 285000 }],
  [/^\/api\/ledger\/transfers/, []],
  [/^\/api\/data\/transactions/, dataTransactions],
  [/^\/api\/data\/health/, { scorePercent: 86, formula: 'verified / considered', counts: {}, considered: 120, verified: 103, pending: 9, unconfirmed: 4, missing: 2, conflicts: 1, possibleDuplicates: 1, duplicatesPrevented: 5, holdingMismatches: 0, awaitingConfirmation: 3, bySource: { EMAIL: 70, STATEMENT: 50 }, hasAuthoritativeSource: false, lastVerifiedAt: iso(-1), accounts: [], holdings: [], warnings: [] }],
  [/^\/api\/data\/connections/, { connections: [], availableProviders: [], institutionSourceConnected: false, message: null }],
  [/^\/api\/data\/issues/, []],
  [/^\/api\/data\/sync-runs/, []],
  [/^\/api\/data\/families/, []],
  [/^\/api\/cashflow\/forecast/, Array.from({ length: 90 }, (_, i) => ({ date: iso(i), projectedBalance: 285000 + i * 1800 - (i % 30 === 5 ? 25000 : 0), events: i % 30 === 5 ? [{ label: 'SIP — Parag Parikh', amount: 15000, type: 'SIP', estimated: false }] : [], hasEstimatedComponent: i % 7 === 0 }))],
  [/^\/api\/planner\/categories/, []],
  [/^\/api\/rent/, []],
  [/^\/api\/tax\/summary/, { fyLabel: 'FY 2026-27', capitalGains: 142000, dividendIncome: 6400, interestIncome: 31000, salaryIncome: 2220000, totalTaxableInvestmentIncome: 179400, estimatedTaxLow: 18000, estimatedTaxHigh: 24500, tdsDeducted: 3100, notes: ['Estimates only.'] }],
  [/^\/api\/reconciliation\/center/, { ingestion: { emailsScanned: 412, emailsFailed: 3, attachments: 96, eventsExtracted: 240, imported: 221, duplicatesPrevented: 14, conflicts: 2, failedEvents: 3, needsReview: 4, passwordFailures: 1, awaitingPassword: 1, unreadableScans: 0, documentsByOutcome: { IMPORTED: 80, SKIPPED: 12 }, documentsWithoutCounts: 0 }, openIssues: [], ignoredIssues: [], recentlyResolved: [], failedEmails: [], backgroundJobs: [], lastSync: null, checks: [], checkedAt: iso(-1) }],
  [/^\/api\/networth\/series/, Array.from({ length: 12 }, (_, i) => ({ id: i + 1, snapshotDate: iso(-(11 - i) * 30), netWorth: 1600000 + i * 38000, totalAssets: 3200000 + i * 60000 }))],
  [/^\/api\/todays-actions/, { generatedAt: new Date().toISOString(), scopeNote: 'Based on your holdings.', portfolioContext: wealthSummary, buy: [], sellReduce: [], bookProfit: [], hold: [], watch: [], notAnalysed: [] }],
  [/^\/api\/actions/, []],
  [/^\/api\/review\/count/, { pending: 3 }],
  [/^\/api\/review/, []],
  [/^\/api\/subscriptions/, [{ merchant: 'Netflix', category: 'Entertainment', cadence: 'MONTHLY', typicalAmount: 649, currentAmount: 649, lastSeenDate: iso(-6), occurrenceCount: 14, priceIncreased: false }, { merchant: 'Spotify', category: 'Entertainment', cadence: 'MONTHLY', typicalAmount: 119, currentAmount: 139, lastSeenDate: iso(-9), occurrenceCount: 9, priceIncreased: true, previousAmount: 119 }]],
  [/^\/api\/charges\/summary/, chargesSummary],
  [/^\/api\/charges$/, chargesPage],
  [/^\/api\/statements\/institutions/, { institutions: ['HDFC Bank', 'CAMS', 'ICICI Bank'] }],
  [/^\/api\/statements$/, statementsPage],
  [/^\/api\/insurance/, []],
  [/^\/api\/goals/, []],
  [/^\/api\/reminders/, []],
  [/^\/api\/gmail\/events\/unresolved/, { byState: { IMPORTED: 210, UNRESOLVED: 4 }, total: 214, unresolved: 4, emailsWithUnresolved: 3, events: [] }],
  [/^\/api\/onboarding\/inbound/, { address: 'inbox-demo@mail.example.com', items: [], active: true }],
  [/^\/api\/gmail\/status/, { connected: true, email: 'demo@example.com', lastSyncAt: iso(-1) }],
  [/^\/api\/gmail\//, []],
  [/^\/api\/news/, []],
  [/^\/api\/identity/, { }],
  [/^\/api\/onboarding\/checklist/, { sources: [{ id: 1, kind: 'MUTUAL_FUNDS', name: 'CAMS CAS', syncedThrough: iso(-9), lastImportAt: iso(-9), lastImportNote: null, status: 'CURRENT', daysBehind: 9, nextUpdateDue: iso(20), fileImportable: true }, { id: 2, kind: 'STOCKS', name: 'Zerodha', syncedThrough: iso(-70), lastImportAt: iso(-70), lastImportNote: null, status: 'STALE', daysBehind: 70, nextUpdateDue: iso(-10), fileImportable: true }], guides: [{ kind: 'MUTUAL_FUNDS', title: 'Mutual funds', best: 'Consolidated statement', steps: ['Request a CAS'], ongoing: 'Monthly', fileImportable: true }, { kind: 'STOCKS', title: 'Stocks', best: 'Broker holdings', steps: ['Download holdings'], ongoing: 'Monthly', fileImportable: true }, { kind: 'FIXED_DEPOSITS', title: 'Fixed deposits', best: 'Manual', steps: ['Add each FD'], ongoing: 'On change', fileImportable: false }], gmail: { connected: true, email: 'demo@example.com', lastSyncAt: iso(-1) }, total: 3, current: 1 }],
  [/^\/api\/rebalancing\/suggestions/, { generatedAt: new Date().toISOString(), totalAssets: 3900000, assetClassBreakdown: [{ label: 'Equity', value: 2000000, percentOfTotalAssets: 52 }], sectorBreakdown: wealthSummary.sectorExposures, concentrationFlags: wealthSummary.concentrationFlags, trimSuggestions: [], dataGaps: [], scopeNote: 'Read-only report.' }],
  [/^\/api\/recommendation\/benchmarks/, []],
  [/^\/api\/mf-nav\/[^/]+\/performance/, { schemeCode: '122639', return1Y: 24.1, return3YCagr: 19.8, return5YCagr: 21.4, annualisedVolatility: 11.2, maxDrawdownPercent: -14.2, sharpeRatio: 1.31, sortinoRatio: 1.8, rolling1YAvg: 18, rolling1YMin: -4, rolling1YMax: 52, rolling3YAvg: 19, rolling3YMin: 8, rolling3YMax: 31, rolling5YAvg: 20, rolling5YMin: 14, rolling5YMax: 27, firstNavDate: '2013-05-28', lastNavDate: iso(-1), observationCount: 3200, dataQuality: 'FULL' }],
  [/^\/api\/mf-nav\/[^/]+\/comparison/, { schemeCode: '122639', benchmarkSymbol: '^NSEI', benchmarkName: 'Nifty 50 TRI', benchmarkAvailable: true, benchmarkLastDate: iso(-1), benchmarkObservations: 3000, fund1Y: 24.1, benchmark1Y: 18.2, excess1Y: 5.9, fund3YCagr: 19.8, benchmark3YCagr: 14.1, excess3YCagr: 5.7, fund5YCagr: 21.4, benchmark5YCagr: 15.9, excess5YCagr: 5.5, expenseRatioPercent: 0.63, expenseRatioStatus: 'RECORDED', expenseRatioSource: 'AMC', expenseRatioAsOf: iso(-30), constituentOverlapPercent: null, constituentOverlapStatus: 'UNAVAILABLE', notes: [] }],
  [/^\/api\/llm-config/, { }],
];

/** Same response shape with no data: lists emptied, numbers zeroed. What a brand-new account returns. */
function emptied(v: unknown): unknown {
  if (Array.isArray(v)) return [];
  if (typeof v === 'number') return 0;
  if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, emptied(x)]));
  return v;
}

export interface MockOptions {
  /** Artificial latency per API response, to mimic the remote database. */
  delayMs?: number;
  /** Called for every API request the page makes (for refetch counting). */
  onRequest?: (method: string, path: string) => void;
}

export async function installMocks(page: Page, mode: MockMode = 'full', opts: MockOptions = {}) {
  await page.route(url => url.pathname.startsWith('/api/'), async (route: Route) => {
    const req = route.request();
    const url = new URL(req.url());
    const path = url.pathname;
    const method = req.method();
    opts.onRequest?.(method, path);
    if (opts.delayMs) await new Promise(r => setTimeout(r, opts.delayMs));
    if (mode === 'error') return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: 'Mock server error' }) });
    if (method === 'POST' && path === '/api/cards/rewards/wallet' && mode !== 'error') {
      const wallet = { mode: 'CASH_FLOOR', goal: null, cards: [], totalChosenValue: 0, totalCashFloorValue: 0, totalBestValue: 0, notes: [], partnerAssumptions: {}, unvaluedCards: [] };
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(wallet) });
    }
    if (mode === 'empty' && method !== 'GET') return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    if (method !== 'GET') return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    for (const [re, data] of FULL) {
      if (re.test(path)) {
        const raw = typeof data === 'function' ? (data as (u: URL, m: string) => unknown)(url, method) : data;
        const body = mode === 'empty' ? emptied(raw) : raw;
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
      }
    }
    return route.fulfill({ status: 404, contentType: 'application/json', body: JSON.stringify({ message: 'No mock for ' + path }) });
  });
}

export async function seedAuth(page: Page, theme: 'dark' | 'light' = 'dark') {
  await page.addInitScript(([t]) => {
    localStorage.setItem('access_token', 'test-token');
    localStorage.setItem('refresh_token', 'test-refresh');
    localStorage.setItem('auth-store', JSON.stringify({ state: { user: { userId: 1, name: 'Priya Sharma', email: 'priya@example.com', roles: ['USER'] }, isAuthenticated: true }, version: 0 }));
    localStorage.setItem('theme-store', JSON.stringify({ state: { theme: t }, version: 0 }));
    localStorage.setItem('privacy-store', JSON.stringify({ state: { masked: false }, version: 0 }));
  }, [theme]);
}
