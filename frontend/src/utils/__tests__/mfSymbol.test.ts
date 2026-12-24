import { describe, it, expect } from 'vitest';
import { mfSymbol } from '../mfSymbol';

describe('mfSymbol', () => {
  it('marks a typed fund code as a fund', () => {
    expect(mfSymbol(' inf209kb12x5 ', 'Any')).toBe('INF209KB12X5.MF');
  });
  it('keeps an existing .MF suffix', () => {
    expect(mfSymbol('MIRAE_LARGECAP.mf', 'Any')).toBe('MIRAE_LARGECAP.MF');
  });
  it('builds one from the fund name when no code is given', () => {
    expect(mfSymbol('', 'Parag Parikh Flexi Cap Fund')).toBe('MF_PARAG_PARIKH_FLEXI_C.MF');
  });
});
