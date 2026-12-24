import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { Horizon } from '../api/decision';

interface HorizonState {
  /** The investor's chosen horizon; null until chosen, in which case the engine assumes long-term and says so. */
  horizon: Horizon | null;
  setHorizon: (h: Horizon) => void;
}

export const useHorizonStore = create<HorizonState>()(
  persist(
    (set) => ({
      horizon: null,
      setHorizon: (horizon) => set({ horizon }),
    }),
    { name: 'investment-horizon' },
  ),
);
