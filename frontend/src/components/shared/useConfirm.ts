import { useContext } from 'react';
import { ConfirmContext } from './confirmContext';
import type { ConfirmFn } from './confirmContext';

/** `const confirm = useConfirm(); if (!(await confirm({ title: 'Delete goal?' }))) return;` */
export function useConfirm(): ConfirmFn {
  return useContext<ConfirmFn>(ConfirmContext);
}
