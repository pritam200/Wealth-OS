import { describe, it, expect } from 'vitest';
import { formatDay, formatInr, formatIst, parseSender, parseServerTime, timeAgo } from '../format';

describe('formatInr', () => {
  it('uses Indian digit grouping', () => {
    expect(formatInr(150000).replace(/\s/g, '')).toBe('₹1,50,000');
    expect(formatInr(12345678).replace(/\s/g, '')).toBe('₹1,23,45,678');
  });
  it('shows paise only when present and dashes out missing values', () => {
    expect(formatInr(99.5).replace(/\s/g, '')).toBe('₹99.50');
    expect(formatInr(null)).toBe('—');
    expect(formatInr(undefined)).toBe('—');
  });
});

describe('IST handling', () => {
  it('reads zone-less server timestamps as India time', () => {
    expect(parseServerTime('2026-12-08T14:12:00')).toBe(Date.UTC(2026, 11, 8, 8, 42, 0));
  });
  it('honours an explicit zone', () => {
    expect(parseServerTime('2026-12-08T08:42:00Z')).toBe(Date.UTC(2026, 11, 8, 8, 42, 0));
    expect(parseServerTime('2026-12-08T14:12:00+05:30')).toBe(Date.UTC(2026, 11, 8, 8, 42, 0));
  });
  it('labels times as IST', () => {
    const text = formatIst('2026-12-08T14:12:00');
    expect(text).toMatch(/^8 Dec 2026, 2:12 (pm|PM) IST$/);
    expect(formatIst('2026-12-08T08:42:00Z')).toBe(text);
    expect(formatIst(null)).toBe('—');
    expect(formatIst('not a date')).toBe('—');
  });
  it('describes elapsed time', () => {
    const now = parseServerTime('2026-12-08T14:32:00')!;
    expect(timeAgo('2026-12-08T14:12:00', now)).toBe('20 min ago');
    expect(timeAgo('2026-12-08T14:31:40', now)).toBe('Just now');
    expect(timeAgo('2026-12-08T09:32:00', now)).toBe('5h ago');
    expect(timeAgo('2026-12-05T14:32:00', now)).toBe('3d ago');
    expect(timeAgo(null, now)).toBe('Never');
  });
});

describe('formatDay', () => {
  it('formats a calendar date without shifting it', () => {
    expect(formatDay('2026-03-12')).toBe('12 Mar 2026');
    expect(formatDay('2026-03-02T00:00:00')).toBe('2 Mar 2026');
    expect(formatDay(undefined)).toBe('—');
  });
});

describe('parseSender', () => {
  it('splits name and address', () => {
    expect(parseSender('"HDFC Bank" <Alerts@HDFCBank.net>')).toEqual({ name: 'HDFC Bank', address: 'alerts@hdfcbank.net', key: 'alerts@hdfcbank.net' });
  });
  it('handles a bare address and missing values', () => {
    expect(parseSender('a@b.in')).toMatchObject({ name: 'a@b.in', address: 'a@b.in' });
    expect(parseSender(undefined).name).toBe('Unknown sender');
  });
});
