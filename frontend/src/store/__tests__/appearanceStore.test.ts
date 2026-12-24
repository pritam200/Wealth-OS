import { describe, it, expect, beforeEach } from 'vitest';
import { useAppearanceStore } from '../appearanceStore';

beforeEach(() => {
  useAppearanceStore.getState().setGainLoss('default');
  useAppearanceStore.getState().setDensity('comfortable');
});

describe('appearanceStore', () => {
  it('writes data-gainloss and data-density on <html> and removes them on reset', () => {
    const root = document.documentElement;
    expect(root.dataset.gainloss).toBeUndefined();
    useAppearanceStore.getState().setGainLoss('blue-orange');
    useAppearanceStore.getState().setDensity('compact');
    expect(root.dataset.gainloss).toBe('blue-orange');
    expect(root.dataset.density).toBe('compact');
    useAppearanceStore.getState().setGainLoss('default');
    expect(root.dataset.gainloss).toBeUndefined();
    expect(root.dataset.density).toBe('compact');
  });

  it('persists the choice', () => {
    useAppearanceStore.getState().setGainLoss('blue-orange');
    expect(JSON.parse(localStorage.getItem('appearance-store')!).state.gainloss).toBe('blue-orange');
  });
});
