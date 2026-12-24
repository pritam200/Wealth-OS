import { describe, it, expect } from 'vitest';
import { institutionVisual, initialsOf } from '../institutionTheme';
describe('institution', () => {
  it('maps', () => {
    expect(institutionVisual('HDFC Bank Ltd').initials).toBe('HD');
    expect(institutionVisual('Parag Parikh Flexi Cap Fund - Direct Growth').initials).toBe('PP');
    expect(institutionVisual('Axis Ace Credit Card', 'card').series).toBe(4);
    const a = institutionVisual('Some Random Shop'), b = institutionVisual('some random shop');
    expect(a.series).toBe(b.series); expect(a.series).toBeGreaterThanOrEqual(1); expect(a.series).toBeLessThanOrEqual(10);
    expect(institutionVisual('RELIANCE', 'stock').initials).toBe('RE');
    expect(initialsOf('')).toBe('?');
  });
});
