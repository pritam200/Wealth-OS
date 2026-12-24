import type { EmailReviewItem, ReviewGroup } from '../../api/review';
import { parseSender } from './format';

export type { ReviewGroup };

export interface ReviewGroupMeta {
  title: string;
  /** One line, plain language: why these are here and what to do. */
  description: string;
  tone: 'neutral' | 'bear' | 'info' | 'muted';
}

export const REVIEW_GROUP_META: Record<ReviewGroup, ReviewGroupMeta> = {
  MISSING_HISTORY: {
    title: 'Missing purchase history',
    description: 'A sale or switch does not match the units we know you hold. Add the earlier purchases or import a statement first, then accept.',
    tone: 'bear',
  },
  NEEDS_DETAILS: {
    title: 'Needs details',
    description: 'The amount, date or what it was for could not be read or confirmed. Check the email and use Edit to fill the gaps.',
    tone: 'neutral',
  },
  DUPLICATE_SUSPECT: {
    title: 'Possible duplicates',
    description: 'These look like something you already have recorded. Usually the right answer is “Not a transaction”.',
    tone: 'info',
  },
  UNVERIFIED_SENDER: {
    title: 'Unverified sender',
    description: 'The sender address could not be verified. Accept only if you recognise it.',
    tone: 'bear',
  },
  OTHER: {
    title: 'Other items to check',
    description: 'The classifier was not confident enough to import these without you.',
    tone: 'muted',
  },
  RETRY_PENDING: {
    title: 'Waiting to retry',
    description: 'Reading or saving failed for a temporary reason. These are retried automatically on the next sync — nothing to do.',
    tone: 'muted',
  },
};

/** The order groups are shown in: what changes your holdings or could mislead you comes first. */
export const REVIEW_GROUP_ORDER: ReviewGroup[] = [
  'MISSING_HISTORY', 'NEEDS_DETAILS', 'DUPLICATE_SUSPECT', 'UNVERIFIED_SENDER', 'OTHER', 'RETRY_PENDING',
];

const GROUP_VALUES = new Set<string>(REVIEW_GROUP_ORDER);

// Same precedence and phrases as the backend's ReviewGroup.of, so a row without `reviewGroup`
// lands where the backend would have put it.
const RULES: [ReviewGroup, RegExp][] = [
  ['RETRY_PENDING', /extractor (?:was|is) unavailable|extractor returned unreadable|could not be saved automatically|will be retried|retried automatically|temporar(?:y|ily) unavailable/],
  ['UNVERIFIED_SENDER', /sender could not be verified|sender (?:is )?not verified|unverified sender|display name claims/],
  ['DUPLICATE_SUSPECT', /already recorded|identical transaction|possible duplicate|looks like a duplicate|duplicate of|matches a transaction already|was read before by a different model|a second, separate|second, separate deposit|already on record/],
  ['MISSING_HISTORY', /cannot sell|can't sell|only [\d.,]+ (?:units )?(?:are|is) held|missing from (?:the|your) history|a purchase is probably missing|no holding found|more units than/],
  ['NEEDS_DETAILS', /could not be (?:read|found|determined|matched|confirmed|identified)|not trusted|not stated|not specified|confirm which stock|did not cite|does not state|does not name|no readable payee|unclear|is incomplete|confirm whether|scheme could not be matched/],
];

/**
 * The review group of an item. The backend's `reviewGroup` wins when it is one we know; otherwise
 * the group is read from the reason text, so older rows and older backends still sort sensibly.
 */
export function deriveReviewGroup(item: Pick<EmailReviewItem, 'reviewGroup' | 'reviewReason'>): ReviewGroup {
  const given = item.reviewGroup?.toString().toUpperCase();
  if (given && GROUP_VALUES.has(given)) return given as ReviewGroup;
  const reason = (item.reviewReason ?? '').toLowerCase();
  for (const [group, re] of RULES) if (re.test(reason)) return group;
  return 'OTHER';
}

const KIND_LABELS: Record<string, string> = {
  UNKNOWN: 'Unclassified',
  OTHER_EXPENSE: 'Expense',
  UPI_EXPENSE: 'UPI payment',
  CARD_EXPENSE: 'Card spend',
  NETBANKING_EXPENSE: 'Net banking payment',
  ATM_WITHDRAWAL: 'ATM withdrawal',
  AUTO_DEBIT_EXPENSE: 'Auto-debit',
  EMI_PAYMENT: 'EMI payment',
  BILL_PAYMENT: 'Bill payment',
  CARD_BILL_GENERATED: 'Card bill generated',
  CARD_BILL_PAID: 'Card bill paid',
  STOCK_BUY: 'Stock purchase',
  STOCK_SELL: 'Stock sale',
  DIVIDEND: 'Dividend',
  MF_SIP: 'SIP purchase',
  MF_LUMPSUM: 'Mutual fund purchase',
  MF_REDEMPTION: 'Mutual fund redemption',
  MF_SWITCH: 'Mutual fund switch',
  FD_OPEN: 'FD opened',
  FD_MATURITY: 'FD maturity',
  RD_OPEN: 'RD opened',
  SALARY: 'Salary',
  INTEREST_CREDIT: 'Interest credit',
  REFUND: 'Refund',
  RENTAL_INCOME: 'Rental income',
  OTHER_INCOME: 'Income',
  INTERNAL_TRANSFER: 'Internal transfer',
  SELF_TRANSFER: 'Transfer to self',
  STATEMENT_ONLY: 'Statement only',
  PROMOTIONAL: 'Promotional',
  OTP_OR_ALERT: 'Alert / OTP',
};

/** A human label for a raw type enum ("MF_SIP" → "SIP purchase"). */
export function kindLabel(type: string | null | undefined): string {
  if (!type) return KIND_LABELS.UNKNOWN;
  const known = KIND_LABELS[type];
  if (known) return known;
  const words = type.toLowerCase().replace(/_/g, ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

export const isUnclassified = (type: string | null | undefined) => !type || type === 'UNKNOWN';

export interface ConfidenceInfo {
  /** Whether to render it at all. */
  show: boolean;
  percent: number;
  /** Below the level where the answer should be trusted without a look. */
  low: boolean;
}

/**
 * Confidence only means something for a real classification. “100% confident” of UNKNOWN reads as
 * a contradiction, so it is hidden there; elsewhere it is shown, flagged when low.
 */
export function confidenceInfo(item: Pick<EmailReviewItem, 'confidence' | 'proposedType'>): ConfidenceInfo {
  if (item.confidence == null || isUnclassified(item.proposedType)) return { show: false, percent: 0, low: false };
  const percent = Math.round(item.confidence * 100);
  return { show: true, percent, low: percent < 70 };
}

/** Items that are the same question from the same sender, shown once with “+N more like this”. */
export interface ReviewCluster {
  key: string;
  lead: EmailReviewItem;
  items: EmailReviewItem[];
  group: ReviewGroup;
}

export function clusterItems(items: EmailReviewItem[], kinds: Record<string, string>): ReviewCluster[] {
  const byKey = new Map<string, EmailReviewItem[]>();
  for (const item of items) {
    const key = kinds[String(item.id)] ?? `item-${item.id}`;
    const bucket = byKey.get(key);
    if (bucket) bucket.push(item); else byKey.set(key, [item]);
  }
  return [...byKey.entries()].map(([key, members]) => ({
    key, lead: members[0], items: members, group: deriveReviewGroup(members[0]),
  }));
}

export type ReviewSort = 'AMOUNT_DESC' | 'AMOUNT_ASC' | 'DATE_DESC' | 'DATE_ASC';

export interface ReviewFilters {
  search: string;
  /** A raw proposedType, or '' for all. */
  kind: string;
  /** A sender key from `parseSender`, or '' for all. */
  sender: string;
  sort: ReviewSort;
}

export const DEFAULT_FILTERS: ReviewFilters = { search: '', kind: '', sender: '', sort: 'AMOUNT_DESC' };

export const itemDate = (i: EmailReviewItem): string | null =>
  (i.transactionDate ?? i.createdAt ?? '').slice(0, 10) || null;

function matchesItem(item: EmailReviewItem, f: ReviewFilters): boolean {
  if (f.kind && (item.proposedType ?? 'UNKNOWN') !== f.kind) return false;
  if (f.sender && parseSender(item.sender).key !== f.sender) return false;
  const q = f.search.trim().toLowerCase();
  if (!q) return true;
  const hay = [
    kindLabel(item.proposedType), item.proposedType, item.subject, item.sender, item.counterparty,
    item.reviewReason, item.amount != null ? String(item.amount) : '',
  ].join(' ').toLowerCase();
  return q.split(/\s+/).every(term => hay.includes(term));
}

/** A cluster stays when any of its members matches, so “+N more” never hides a match. */
export function filterClusters(clusters: ReviewCluster[], f: ReviewFilters): ReviewCluster[] {
  return clusters.filter(c => c.items.some(i => matchesItem(i, f)));
}

/** Missing values sort last in either direction, so an unknown amount never leads the list. */
export function sortClusters(clusters: ReviewCluster[], sort: ReviewSort): ReviewCluster[] {
  const dir = sort.endsWith('_ASC') ? 1 : -1;
  const value = (c: ReviewCluster): number | string | null =>
    sort.startsWith('AMOUNT') ? (c.lead.amount ?? null) : itemDate(c.lead);
  return [...clusters].sort((a, b) => {
    const va = value(a);
    const vb = value(b);
    if (va == null && vb == null) return a.lead.id - b.lead.id;
    if (va == null) return 1;
    if (vb == null) return -1;
    if (va === vb) return a.lead.id - b.lead.id;
    return va < vb ? -dir : dir;
  });
}

export interface ReviewBucket {
  group: ReviewGroup;
  clusters: ReviewCluster[];
  /** Pending items, counting every member of each cluster. */
  itemCount: number;
}

export function bucketByGroup(clusters: ReviewCluster[]): ReviewBucket[] {
  const map = new Map<ReviewGroup, ReviewCluster[]>();
  for (const c of clusters) {
    const list = map.get(c.group);
    if (list) list.push(c); else map.set(c.group, [c]);
  }
  return REVIEW_GROUP_ORDER.filter(g => map.has(g)).map(group => {
    const list = map.get(group)!;
    return { group, clusters: list, itemCount: list.reduce((n, c) => n + c.items.length, 0) };
  });
}

export interface ReviewView {
  /** Everything except RETRY_PENDING, grouped, after filters and sort. */
  toReview: ReviewBucket[];
  /** RETRY_PENDING only, after the same filters and sort. */
  waiting: ReviewBucket[];
  /** Unfiltered totals, for tab badges and headings. */
  totals: { items: number; kinds: number; toReviewItems: number; waitingItems: number };
  kindOptions: { value: string; label: string; count: number }[];
  senderOptions: { value: string; label: string; count: number }[];
}

const countBy = (items: EmailReviewItem[], keyOf: (i: EmailReviewItem) => string, labelOf: (i: EmailReviewItem) => string) => {
  const m = new Map<string, { value: string; label: string; count: number }>();
  for (const i of items) {
    const value = keyOf(i);
    const hit = m.get(value);
    if (hit) hit.count += 1; else m.set(value, { value, label: labelOf(i), count: 1 });
  }
  return [...m.values()].sort((a, b) => b.count - a.count || a.label.localeCompare(b.label));
};

/** The whole pipeline: cluster → split off retry-pending → filter → sort → bucket by group. */
export function buildReviewView(
  items: EmailReviewItem[], kinds: Record<string, string>, filters: ReviewFilters = DEFAULT_FILTERS,
): ReviewView {
  const clusters = clusterItems(items, kinds);
  const review = clusters.filter(c => c.group !== 'RETRY_PENDING');
  const waiting = clusters.filter(c => c.group === 'RETRY_PENDING');
  const prep = (list: ReviewCluster[]) => bucketByGroup(sortClusters(filterClusters(list, filters), filters.sort));
  const count = (list: ReviewCluster[]) => list.reduce((n, c) => n + c.items.length, 0);
  return {
    toReview: prep(review),
    waiting: prep(waiting),
    totals: { items: items.length, kinds: clusters.length, toReviewItems: count(review), waitingItems: count(waiting) },
    kindOptions: countBy(review.flatMap(c => c.items), i => i.proposedType ?? 'UNKNOWN', i => kindLabel(i.proposedType)),
    senderOptions: countBy(review.flatMap(c => c.items), i => parseSender(i.sender).key, i => parseSender(i.sender).name),
  };
}
