import { describe, it, expect } from 'vitest';
import type { EmailReviewItem } from '../../../api/review';
import {
  buildReviewView, bucketByGroup, clusterItems, confidenceInfo, DEFAULT_FILTERS, deriveReviewGroup, kindLabel,
  sortClusters,
} from '../reviewGrouping';

let seq = 0;
const item = (over: Partial<EmailReviewItem> = {}): EmailReviewItem => ({
  id: ++seq, status: 'PENDING', proposedType: 'OTHER_EXPENSE', confidence: 0.95, reviewReason: 'Low confidence.',
  sender: 'HDFC Bank <alerts@hdfcbank.net>', subject: 'Alert', amount: 100, transactionDate: '2026-03-10', ...over,
});

describe('deriveReviewGroup', () => {
  it.each([
    ['Already recorded as a transaction on 3 Mar.', 'DUPLICATE_SUSPECT'],
    ['An identical transaction exists in your ledger.', 'DUPLICATE_SUSPECT'],
    ['Cannot sell 50 units — only 20 are held.', 'MISSING_HISTORY'],
    ['Only 12.5 units are held on that date.', 'MISSING_HISTORY'],
    ['The purchase is missing from the history.', 'MISSING_HISTORY'],
    ['The extractor was unavailable when this arrived.', 'RETRY_PENDING'],
    ['Could not be saved automatically.', 'RETRY_PENDING'],
    ['This will be retried on the next sync.', 'RETRY_PENDING'],
    ['Sender could not be verified.', 'UNVERIFIED_SENDER'],
    ['The amount could not be read.', 'NEEDS_DETAILS'],
    ['Folio could not be found.', 'NEEDS_DETAILS'],
    ['Date could not be determined.', 'NEEDS_DETAILS'],
    ['Scheme could not be matched.', 'NEEDS_DETAILS'],
    ['Merchant is not trusted.', 'NEEDS_DETAILS'],
    ['Amount not stated in the email.', 'NEEDS_DETAILS'],
    ['Display name claims HDFC but the address does not match.', 'UNVERIFIED_SENDER'],
    ['A purchase is probably missing from your records.', 'MISSING_HISTORY'],
    ['Something else entirely.', 'OTHER'],
    [undefined, 'OTHER'],
  ])('reads %j as %s', (reviewReason, expected) => {
    expect(deriveReviewGroup({ reviewReason })).toBe(expected);
  });

  it('is case-insensitive', () => {
    expect(deriveReviewGroup({ reviewReason: 'ALREADY RECORDED' })).toBe('DUPLICATE_SUSPECT');
  });

  it('prefers the backend reviewGroup when it is a known value', () => {
    expect(deriveReviewGroup({ reviewGroup: 'NEEDS_DETAILS', reviewReason: 'already recorded' })).toBe('NEEDS_DETAILS');
    expect(deriveReviewGroup({ reviewGroup: 'retry_pending', reviewReason: '' })).toBe('RETRY_PENDING');
  });

  it('falls back to the reason when reviewGroup is missing or unknown', () => {
    expect(deriveReviewGroup({ reviewGroup: 'SOMETHING_NEW', reviewReason: 'already recorded' })).toBe('DUPLICATE_SUSPECT');
    expect(deriveReviewGroup({ reviewGroup: undefined, reviewReason: 'Cannot sell 5' })).toBe('MISSING_HISTORY');
  });
});

describe('kindLabel and confidence', () => {
  it('turns raw enums into plain words', () => {
    expect(kindLabel('UNKNOWN')).toBe('Unclassified');
    expect(kindLabel(undefined)).toBe('Unclassified');
    expect(kindLabel('OTHER_EXPENSE')).toBe('Expense');
    expect(kindLabel('MF_SIP')).toBe('SIP purchase');
    expect(kindLabel('FD_MATURITY')).toBe('FD maturity');
    expect(kindLabel('SELF_TRANSFER')).toBe('Transfer to self');
    expect(kindLabel('SOME_NEW_KIND')).toBe('Some new kind');
  });

  it('hides confidence for unclassified items, however high', () => {
    expect(confidenceInfo({ proposedType: 'UNKNOWN', confidence: 1 }).show).toBe(false);
    expect(confidenceInfo({ proposedType: undefined, confidence: 1 }).show).toBe(false);
    expect(confidenceInfo({ proposedType: 'STOCK_SELL', confidence: undefined }).show).toBe(false);
  });

  it('shows confidence for real kinds and flags low values', () => {
    expect(confidenceInfo({ proposedType: 'STOCK_SELL', confidence: 0.95 })).toEqual({ show: true, percent: 95, low: false });
    expect(confidenceInfo({ proposedType: 'STOCK_SELL', confidence: 0.4 })).toEqual({ show: true, percent: 40, low: true });
  });
});

describe('clustering', () => {
  it('collapses items sharing a kind key and leaves the rest alone', () => {
    const a = item(), b = item(), c = item();
    const clusters = clusterItems([a, b, c], { [a.id]: 'k1', [b.id]: 'k1' });
    expect(clusters).toHaveLength(2);
    expect(clusters[0].items.map(i => i.id)).toEqual([a.id, b.id]);
    expect(clusters[0].lead.id).toBe(a.id);
    expect(clusters[1].items).toEqual([c]);
  });

  it('keeps every item separate when no kinds are known', () => {
    expect(clusterItems([item(), item(), item()], {})).toHaveLength(3);
  });
});

describe('buildReviewView', () => {
  const dup = item({ reviewReason: 'Already recorded', amount: 500 });
  const missing = item({ reviewReason: 'Cannot sell 10 — only 4 are held', proposedType: 'STOCK_SELL', amount: 90000 });
  const needs = item({ reviewReason: 'Amount could not be read', proposedType: 'UNKNOWN', amount: undefined, confidence: 1 });
  const unverified = item({ reviewReason: 'Sender could not be verified', sender: 'x@evil.test' });
  const retry1 = item({ reviewReason: 'The extractor was unavailable' });
  const retry2 = item({ reviewGroup: 'RETRY_PENDING', reviewReason: '' });
  const all = [dup, missing, needs, unverified, retry1, retry2];

  it('puts retry-pending items in the waiting list, never in the main list', () => {
    const v = buildReviewView(all, {});
    expect(v.toReview.flatMap(b => b.clusters.map(c => c.lead.id)).sort()).toEqual([dup, missing, needs, unverified].map(i => i.id).sort());
    expect(v.waiting).toHaveLength(1);
    expect(v.waiting[0].group).toBe('RETRY_PENDING');
    expect(v.waiting[0].itemCount).toBe(2);
    expect(v.totals).toMatchObject({ items: 6, toReviewItems: 4, waitingItems: 2 });
  });

  it('orders groups by priority and omits empty ones', () => {
    const v = buildReviewView(all, {});
    expect(v.toReview.map(b => b.group)).toEqual(['MISSING_HISTORY', 'NEEDS_DETAILS', 'DUPLICATE_SUSPECT', 'UNVERIFIED_SENDER']);
  });

  it('counts clustered members towards a group total', () => {
    const a = item({ reviewReason: 'Already recorded' }), b = item({ reviewReason: 'Already recorded' });
    const v = buildReviewView([a, b], { [a.id]: 'same', [b.id]: 'same' });
    expect(v.toReview[0].clusters).toHaveLength(1);
    expect(v.toReview[0].itemCount).toBe(2);
    expect(v.totals.kinds).toBe(1);
  });

  it('filters by search text, kind and sender', () => {
    expect(buildReviewView(all, {}, { ...DEFAULT_FILTERS, search: 'sell' }).toReview.flatMap(b => b.clusters)).toHaveLength(1);
    expect(buildReviewView(all, {}, { ...DEFAULT_FILTERS, kind: 'UNKNOWN' }).toReview.flatMap(b => b.clusters)).toHaveLength(1);
    const bySender = buildReviewView(all, {}, { ...DEFAULT_FILTERS, sender: 'x@evil.test' });
    expect(bySender.toReview.flatMap(b => b.clusters.map(c => c.lead.id))).toEqual([unverified.id]);
  });

  it('exposes kind and sender options with counts', () => {
    const v = buildReviewView(all, {});
    expect(v.kindOptions.find(o => o.value === 'STOCK_SELL')).toMatchObject({ label: 'Stock sale', count: 1 });
    expect(v.senderOptions.find(o => o.value === 'alerts@hdfcbank.net')).toMatchObject({ label: 'HDFC Bank', count: 3 });
  });
});

describe('sortClusters', () => {
  const lo = item({ amount: 10, transactionDate: '2026-01-02' });
  const hi = item({ amount: 9000, transactionDate: '2026-03-01' });
  const none = item({ amount: undefined, transactionDate: undefined, createdAt: undefined });
  const clusters = clusterItems([lo, none, hi], {});
  const ids = (sort: Parameters<typeof sortClusters>[1]) => sortClusters(clusters, sort).map(c => c.lead.id);

  it('sorts by amount in both directions, unknown last', () => {
    expect(ids('AMOUNT_DESC')).toEqual([hi.id, lo.id, none.id]);
    expect(ids('AMOUNT_ASC')).toEqual([lo.id, hi.id, none.id]);
  });

  it('sorts by date in both directions, unknown last', () => {
    expect(ids('DATE_DESC')).toEqual([hi.id, lo.id, none.id]);
    expect(ids('DATE_ASC')).toEqual([lo.id, hi.id, none.id]);
  });

  it('does not mutate its input', () => {
    const before = clusters.map(c => c.lead.id);
    sortClusters(clusters, 'AMOUNT_ASC');
    expect(clusters.map(c => c.lead.id)).toEqual(before);
  });
});

describe('bucketByGroup', () => {
  it('returns nothing for no clusters', () => {
    expect(bucketByGroup([])).toEqual([]);
  });
});
