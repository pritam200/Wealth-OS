import { create } from 'zustand';
import { persist } from 'zustand/middleware';

export type GainLossMode = 'default' | 'blue-orange';
export type Density = 'comfortable' | 'compact';

// `data-gainloss` / `data-density` on <html> are what the token blocks in index.css key off. As with
// the `dark` class in themeStore.ts, this is the one place those attributes are written.
function applyAppearance(gainloss: GainLossMode, density: Density) {
  const root = document.documentElement;
  if (gainloss === 'default') delete root.dataset.gainloss; else root.dataset.gainloss = gainloss;
  if (density === 'comfortable') delete root.dataset.density; else root.dataset.density = density;
}

interface AppearanceState {
  /** `blue-orange` swaps the red/green gain-loss pair for a colour-blind-safe blue/orange one. */
  gainloss: GainLossMode;
  density: Density;
  setGainLoss: (mode: GainLossMode) => void;
  setDensity: (density: Density) => void;
}

export const useAppearanceStore = create<AppearanceState>()(
  persist(
    (set, get) => ({
      gainloss: 'default',
      density: 'comfortable',
      setGainLoss: (gainloss) => {
        applyAppearance(gainloss, get().density);
        set({ gainloss });
      },
      setDensity: (density) => {
        applyAppearance(get().gainloss, density);
        set({ density });
      },
    }),
    {
      name: 'appearance-store',
      onRehydrateStorage: () => (state) => {
        applyAppearance(state?.gainloss ?? 'default', state?.density ?? 'comfortable');
      },
    },
  ),
);

applyAppearance(useAppearanceStore.getState().gainloss, useAppearanceStore.getState().density);
