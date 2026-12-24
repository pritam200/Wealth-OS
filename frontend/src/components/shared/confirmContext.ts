import { createContext } from 'react';
import type { ReactNode } from 'react';

export interface ConfirmOptions {
  title: string;
  description?: ReactNode;
  confirmLabel?: string;
  cancelLabel?: string;
  /** `danger` (default) for deletions and irreversible actions. */
  tone?: 'danger' | 'primary';
}
export type ConfirmFn = (options: ConfirmOptions) => Promise<boolean>;

// Without a provider (isolated component tests) fall back to the native prompt rather than
// silently auto-confirming a destructive action.
const nativeConfirm: ConfirmFn = o => Promise.resolve(window.confirm(`${o.title}${typeof o.description === 'string' ? `\n\n${o.description}` : ''}`));
export const ConfirmContext = createContext<ConfirmFn>(nativeConfirm);


