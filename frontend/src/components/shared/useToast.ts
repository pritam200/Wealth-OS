import { useContext } from 'react';
import { ToastContext, ToastDismissContext } from './toastContext';
import type { ToastFn } from './toastContext';

/** `const toast = useToast(); toast({ title: 'Synced 14 new transactions', detail: 'Gmail · 2 need review', tone: 'success' })`. */
export function useToast(): ToastFn {
  return useContext(ToastContext);
}

/** Dismiss a toast by the id `toast()` returned. */
export function useDismissToast(): (id: number) => void {
  return useContext(ToastDismissContext);
}
