import { describe, it, expect } from 'vitest';
import { formatINRShort, formatINRWords, formatINRSigned, formatPctSigned, splitINR } from '../money';
describe('money', () => {
  it('short', () => {
    expect(formatINRShort(12500)).toBe('₹12,500');
    expect(formatINRShort(124000)).toBe('₹1.24 L');
    expect(formatINRShort(4_50_00_000)).toBe('₹4.5 Cr');
    expect(formatINRShort(-2007700)).toBe('\u2212₹20.08 L');
    expect(formatINRShort(5120, { sign: true })).toBe('+₹5,120');
    expect(formatINRShort(100000)).toBe('₹1 L');
  });
  it('words/signed/pct/split', () => {
    expect(formatINRWords(1250000)).toBe('12.5 lakh');
    expect(formatINRWords(8000)).toBe('8 thousand');
    expect(formatINRWords(500)).toBe('');
    expect(formatINRSigned(-12400)).toBe('\u2212₹12,400');
    expect(formatINRSigned(1234567.5, 2)).toBe('+₹12,34,567.50');
    expect(formatPctSigned(-4.644)).toBe('\u22124.64%');
    expect(splitINR(2007700)).toEqual({ sign: '', whole: '20,07,700', fraction: '' });
  });
});
