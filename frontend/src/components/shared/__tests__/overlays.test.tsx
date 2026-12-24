import { describe, it, expect, vi } from 'vitest';
import { useState } from 'react';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { Alert, ConfirmProvider, Dialog, Input, MilestoneProgress, ProgressBar, Select, Tooltip, useConfirm } from '..';

function DialogHarness({ onClose = () => {} }: { onClose?: () => void }) {
  const [open, setOpen] = useState(true);
  return (
    <div>
      <button onClick={() => setOpen(true)}>opener</button>
      <Dialog open={open} onClose={() => { setOpen(false); onClose(); }} title="Edit goal" footer={<button>Save</button>}>
        <input aria-label="Name" />
      </Dialog>
    </div>
  );
}

describe('Dialog', () => {
  it('renders in a portal on document.body as a labelled modal dialog', () => {
    const { container } = render(<DialogHarness />);
    const dialog = screen.getByRole('dialog', { name: /edit goal/i });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(container.contains(dialog)).toBe(false);
    expect(document.body.contains(dialog)).toBe(true);
  });

  it('moves focus inside, traps Tab, and closes on Escape', () => {
    const onClose = vi.fn();
    render(<DialogHarness onClose={onClose} />);
    const dialog = screen.getByRole('dialog');
    expect(dialog.contains(document.activeElement)).toBe(true);
    const save = screen.getByRole('button', { name: 'Save' });
    save.focus();
    fireEvent.keyDown(document, { key: 'Tab' });
    expect(dialog.contains(document.activeElement)).toBe(true);
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('locks page scroll while open and restores it afterwards', () => {
    document.body.style.overflow = '';
    render(<DialogHarness />);
    expect(document.body.style.overflow).toBe('hidden');
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(document.body.style.overflow).toBe('');
  });
});

function ConfirmHarness({ onResult }: { onResult: (v: boolean) => void }) {
  const confirm = useConfirm();
  return <button onClick={async () => onResult(await confirm({ title: 'Delete goal?', description: 'No undo.', confirmLabel: 'Delete goal' }))}>ask</button>;
}

describe('useConfirm', () => {
  it('resolves true on confirm and false on cancel / Escape', async () => {
    const onResult = vi.fn();
    render(<ConfirmProvider><ConfirmHarness onResult={onResult} /></ConfirmProvider>);

    fireEvent.click(screen.getByText('ask'));
    expect(await screen.findByRole('alertdialog', { name: /delete goal\?/i })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Delete goal' }));
    await waitFor(() => expect(onResult).toHaveBeenLastCalledWith(true));

    fireEvent.click(screen.getByText('ask'));
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(onResult).toHaveBeenLastCalledWith(false));

    fireEvent.click(screen.getByText('ask'));
    await screen.findByRole('alertdialog');
    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => expect(onResult).toHaveBeenLastCalledWith(false));
  });
});

describe('Tooltip', () => {
  it('shows on focus, describes the trigger and hides on Escape', async () => {
    render(<Tooltip content="Why this matters"><button>info</button></Tooltip>);
    const trigger = screen.getByRole('button', { name: 'info' });
    act(() => { trigger.focus(); });
    const tip = await screen.findByRole('tooltip');
    expect(tip).toHaveTextContent('Why this matters');
    expect(trigger.getAttribute('aria-describedby')).toBe(tip.id);
    fireEvent.keyDown(document, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('tooltip')).toBeNull());
  });
});

describe('form fields', () => {
  it('associates the label with the control and exposes the error', () => {
    render(<Input label="Amount" error="Enter an amount" />);
    const input = screen.getByLabelText('Amount');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByText('Enter an amount')).toBeInTheDocument();
  });

  it('renders a native select with its label', () => {
    render(<Select label="Account"><option value="a">HDFC</option><option value="b">ICICI</option></Select>);
    expect(screen.getByLabelText('Account').tagName).toBe('SELECT');
  });
});

describe('progress and alerts', () => {
  it('clamps the progress bar and exposes its value', () => {
    render(<ProgressBar value={150} max={100} label="Spend" />);
    const bar = screen.getByRole('progressbar', { name: 'Spend' });
    expect(bar).toHaveAttribute('aria-valuenow', '100');
  });

  it('states spent, target and remaining for a milestone', () => {
    const fmt = (n: number) => `Rs ${n}`;
    render(<MilestoneProgress title="Annual spend" spent={40} target={100} format={fmt} />);
    expect(screen.getByText('Rs 40 of Rs 100')).toBeInTheDocument();
    expect(screen.getByText(/Rs 60 to go/)).toBeInTheDocument();
    expect(screen.getByText('40%')).toBeInTheDocument();
  });

  it('marks a reached milestone in words as well as colour', () => {
    render(<MilestoneProgress title="Fee waiver" spent={120} target={100} format={String} />);
    expect(screen.getByText('Milestone reached')).toBeInTheDocument();
  });

  it('announces warnings assertively and info politely', () => {
    render(<><Alert tone="warning" title="Careful">x</Alert><Alert tone="info" title="FYI">y</Alert></>);
    expect(screen.getByRole('alert')).toHaveTextContent('Careful');
    expect(screen.getByRole('status')).toHaveTextContent('FYI');
  });
});
