import { createContext } from 'react';

export type ToastTone = 'success' | 'error' | 'warning' | 'info';

export interface ToastOptions {
  title: string;
  /** One quiet line under the title (the reason, or what happens next). */
  detail?: string;
  tone?: ToastTone;
  /** Inline action link, e.g. `{ label: 'Review', onClick }`. */
  action?: { label: string; onClick: () => void };
  /** Auto-dismiss delay in ms. Defaults to 5000; errors persist until dismissed. `0` also persists. */
  duration?: number;
}

export interface ToastItem extends ToastOptions { id: number }
export type ToastFn = (options: ToastOptions) => number;

// Without a provider (isolated component tests) a toast is simply dropped.
export const ToastContext = createContext<ToastFn>(() => -1);
export const ToastDismissContext = createContext<(id: number) => void>(() => {});
