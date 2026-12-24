import { apiClient } from './client';

export type ValuationMode = 'CASH_FLOOR' | 'BEST_AVAILABLE' | 'USER_GOAL';

export interface RewardRoute {
  label: string;
  type: string;
  liquidity: 'CASH' | 'FLEXIBLE' | 'TRAVEL';
  description: string;
  valuePerPoint: number;
  estimate: boolean;
  status: string | null;
  sourceUrl: string | null;
  note: string | null;
}

export type MilestoneStatus =
  | 'IN_PROGRESS' | 'ACHIEVED' | 'MISSED' | 'NO_DATA' | 'NEEDS_ISSUE_DATE' | 'NEEDS_BILLING_DAY' | 'NOT_IN_FORCE';

export interface Milestone {
  key: string;
  name: string;
  kind: 'SPEND_REWARD' | 'FEE_WAIVER' | 'WELCOME' | 'ACCESS_GATE';
  status: MilestoneStatus;
  applicability: 'CONFIRMED' | 'DEPENDS_ON_VARIANT';
  /** How well the issuer's page backs the threshold; anything but VERIFIED is shown, never counted. */
  verification: string;
  thresholdInr: number | null;
  eligibleSpend: number | null;
  spendRemaining: number | null;
  progressPct: number | null;
  windowStart: string | null;
  windowEnd: string | null;
  daysLeft: number | null;
  /** Rupee value at stake; null for a privilege with no stated value. */
  rewardValueInr: number | null;
  rewardPoints: number | null;
  rewardLabel: string | null;
  rewardIsCash: boolean;
  unlockedNow: boolean;
  previousSpend: number | null;
  dataThrough: string | null;
  /** This milestone's value is part of the ranking's milestone value. */
  counted: boolean;
  countedValue: number;
  /** This purchase alone would reach the threshold. */
  wouldUnlock: boolean;
  conditionNote: string | null;
  exclusions: string[];
  notes: string[];
  sourceUrl: string | null;
  lastVerifiedAt: string | null;
}

export interface CardRanking {
  rank: number;
  best: boolean;
  cardId: number;
  cardName: string;
  issuer: string | null;
  network: string | null;
  lastFour: string | null;
  eligible: boolean;
  ineligibilityNote: string | null;
  programKey: string | null;
  programName: string | null;
  currencyName: string | null;
  valuationBasis: 'PROGRAM' | 'CATALOG_RATE';
  pointsEarned: number | null;
  pointsEstimated: boolean;
  earnRule: string | null;
  rewardValue: number;
  cashFloorValue: number;
  bestAvailableValue: number;
  milestoneValue: number;
  surcharge: number;
  netValue: number;
  effectivePct: number;
  cashFloorPct: number;
  route: RewardRoute | null;
  cashFloorRoute: RewardRoute | null;
  bestRoute: RewardRoute | null;
  variantAssumed: boolean;
  alternativeVariants: string[];
  currentBalance: number;
  caveats: string[];
  milestones: Milestone[];
  /** Forex, DCC and category fees (GST included) already deducted from netValue; surcharge is the earn rule's own fee. */
  friction: number;
  frictionNotes: string[];
  /** Steps that keep this purchase's value: perks it can trigger, milestone windows about to close. */
  reminders: string[];
  /** One line on why the top card beat the runner-up; null on every other row. */
  why: string | null;
}

export type ForeignSpend = 'NONE' | 'FOREIGN_CURRENCY' | 'DCC';

export type CatalogStatus = 'VERIFIED' | 'PARTIAL' | 'PENDING_VERIFICATION' | 'NOT_FOUND' | 'DISCONTINUED';

export type CatalogBucketKey =
  | 'EARN_RULES' | 'MILESTONES_WAIVERS' | 'ACCESS_PERKS' | 'ACTION_TRIGGERED_PERKS' | 'REDEMPTION_ROUTES' | 'FRICTION_COSTS';

export interface CatalogRow {
  key: string;
  title: string;
  detail: string | null;
  status: CatalogStatus;
  cycle: string | null;
  sourceUrl: string | null;
  verifiedOn: string | null;
  effectiveFrom: string | null;
  effectiveTo: string | null;
  /** TERMS when curated from issuer documents, PIPELINE when read by the benefits refresh. */
  origin: 'TERMS' | 'PIPELINE';
  notes: string | null;
}

export interface CatalogBucket {
  bucket: CatalogBucketKey;
  label: string;
  rows: CatalogRow[];
  verified: number;
  notVerified: number;
}

export interface CatalogChange {
  date: string | null;
  kind: 'ISSUER_CHANGE' | 'SOURCE_CONFLICT' | 'ADDED' | 'CHANGED' | 'REMOVED' | 'DISCONTINUED';
  title: string;
  detail: string | null;
  status: CatalogStatus | null;
  sourceUrl: string | null;
  material: boolean;
}

export interface CardCatalog {
  cardId: number;
  cardName: string;
  programKey: string | null;
  programName: string | null;
  productKeys: string[];
  variantAssumed: boolean;
  buckets: CatalogBucket[];
  changelog: CatalogChange[];
  notes: string[];
}

export interface TransferPartner {
  partnerKey: string;
  partnerName: string;
  kind: string;
  unitName: string;
  /** Null for a placeholder: no value is assumed, and the partner is left out of rankings until you set one. */
  assumedInrPerUnit: number | null;
  placeholder?: boolean;
  estimate: boolean;
  valuationBasis: string | null;
  sourceUrl: string | null;
}

export interface BestCardResponse {
  mode: ValuationMode;
  goal: string | null;
  amount: number;
  category: string;
  date: string;
  rankings: CardRanking[];
  assumptions: string[];
  partnerAssumptions: Record<string, TransferPartner>;
}

export interface WalletOption {
  label: string;
  type: string;
  liquidity: string;
  netValue: number;
  grossValue: number;
  fee: number;
  valuePerPoint: number;
  redemptions: number;
  redeemableNow: boolean;
  estimate: boolean;
  status: string | null;
  sourceUrl: string | null;
  note: string | null;
  partnerUnits: number | null;
  unitName: string | null;
  description: string;
}

export interface WalletCard {
  cardId: number;
  cardName: string;
  issuer: string | null;
  lastFour: string | null;
  programKey: string;
  programName: string;
  currencyName: string;
  balance: number;
  variantAssumed: boolean;
  alternativeVariants: string[];
  chosenValue: number;
  chosenRoute: RewardRoute | null;
  cashFloorValue: number;
  cashFloorRoute: RewardRoute | null;
  bestValue: number;
  bestRoute: RewardRoute | null;
  options: WalletOption[];
  expiryMonths: number | null;
  caveats: string[];
  milestones: Milestone[];
}

/** A card the valuation data does not cover, kept visible with its saved balance. */
export interface UnvaluedCard {
  cardId: number;
  cardName: string;
  issuer: string | null;
  lastFour: string | null;
  network: string | null;
  balance: number;
  savedPointValue: number | null;
  savedValue: number | null;
  reason: string;
}

export interface WalletResponse {
  mode: ValuationMode;
  goal: string | null;
  cards: WalletCard[];
  totalChosenValue: number;
  totalCashFloorValue: number;
  totalBestValue: number;
  notes: string[];
  partnerAssumptions: Record<string, TransferPartner>;
  unvaluedCards: UnvaluedCard[];
}

export interface CardMilestones {
  cardId: number;
  cardName: string;
  programKey: string | null;
  variantAssumed: boolean;
  issueDate: string | null;
  milestones: Milestone[];
  notes: string[];
}

export interface RewardQuery {
  mode: ValuationMode;
  goal?: string;
  partnerValues?: Record<string, number>;
}

export interface BestCardQuery extends RewardQuery {
  amount: number;
  category?: string;
  merchant?: string;
  mcc?: string;
  online?: boolean;
  date?: string;
  foreignSpend?: ForeignSpend;
}

export const rewardsApi = {
  bestCard: (q: BestCardQuery) => apiClient.post<BestCardResponse>('/api/cards/rewards/best-card', q),
  wallet: (q: RewardQuery) => apiClient.post<WalletResponse>('/api/cards/rewards/wallet', q),
  partners: () => apiClient.get<TransferPartner[]>('/api/cards/rewards/partners'),
  cardCatalog: (cardId: number) => apiClient.get<CardCatalog>(`/api/cards/rewards/cards/${cardId}/catalog`),
  cardMilestones: (cardId: number) => apiClient.get<CardMilestones>(`/api/cards/rewards/cards/${cardId}/milestones`),
  setIssueDate: (cardId: number, issueDate: string | null) =>
    apiClient.put<CardMilestones>(`/api/cards/rewards/cards/${cardId}/issue-date`, { issueDate }),
};
