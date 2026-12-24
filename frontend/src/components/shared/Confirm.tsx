import { useCallback, useState } from 'react';
import type { ReactNode } from 'react';
import { AlertTriangle } from 'lucide-react';
import { Button } from './Button';
import { Dialog } from './Dialog';
import { ConfirmContext } from './confirmContext';
import type { ConfirmFn, ConfirmOptions } from './confirmContext';

/* ── Confirmation ─────────────────────────────────────────────────────────────────────────── */

export function ConfirmProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState<(ConfirmOptions & { resolve: (v: boolean) => void }) | null>(null);

  const confirm = useCallback<ConfirmFn>(options => new Promise<boolean>(resolve => setState({ ...options, resolve })), []);
  const settle = (value: boolean) => { state?.resolve(value); setState(null); };

  const danger = (state?.tone ?? 'danger') === 'danger';
  return (
    <ConfirmContext.Provider value={confirm}>
      {children}
      <Dialog
        open={!!state}
        onClose={() => settle(false)}
        role="alertdialog"
        size="sm"
        title={
          <span className="flex items-center gap-2">
            {danger && <span className="icon-badge-bear icon-badge-sm"><AlertTriangle size={16} aria-hidden /></span>}
            {state?.title}
          </span>
        }
        footer={
          <>
            <Button onClick={() => settle(false)}>{state?.cancelLabel ?? 'Cancel'}</Button>
            <Button variant={danger ? 'danger' : 'primary'} onClick={() => settle(true)} data-autofocus>
              {state?.confirmLabel ?? (danger ? 'Delete' : 'Confirm')}
            </Button>
          </>
        }
      >
        {state?.description && <div className="text-sm text-gray-300 leading-relaxed whitespace-pre-line">{state.description}</div>}
      </Dialog>
    </ConfirmContext.Provider>
  );
}
