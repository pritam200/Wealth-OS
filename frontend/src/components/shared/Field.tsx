import { forwardRef, useId, useState } from 'react';
import type { InputHTMLAttributes, ReactNode, SelectHTMLAttributes, TextareaHTMLAttributes } from 'react';
import { AlertCircle, Search } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { formatINRWords } from '../../utils/money';
import { cx } from './cx';

interface FieldFrameProps {
  label?: ReactNode;
  hint?: ReactNode;
  error?: ReactNode;
  required?: boolean;
  /** Visually hide the label but keep it for screen readers (toolbar-style filters). */
  hideLabel?: boolean;
  className?: string;
}

function FieldFrame({ id, label, hint, error, required, hideLabel, className, children }: FieldFrameProps & { id: string; children: ReactNode }) {
  return (
    <div className={cx('relative min-w-0', className)}>
      {label && (
        <label htmlFor={id} className={cx('field-label', hideLabel && 'sr-only')}>
          {label}{required && <span className="text-bear ml-0.5" aria-hidden>*</span>}
        </label>
      )}
      {children}
      {error
        ? <p id={`${id}-err`} role="alert" className="field-error mt-1"><AlertCircle size={16} aria-hidden />{error}</p>
        : hint && <p id={`${id}-hint`} className="field-hint mt-1">{hint}</p>}
    </div>
  );
}

const describedBy = (id: string, error: ReactNode, hint: ReactNode) => (error ? `${id}-err` : hint ? `${id}-hint` : undefined);

export interface InputProps extends Omit<InputHTMLAttributes<HTMLInputElement>, 'size'>, FieldFrameProps {
  LeadingIcon?: LucideIcon;
  /** Short text inside the field's left edge (a `₹`); the input text starts after it. */
  Leading?: ReactNode;
}

/** Labelled text input with hint / error wiring (aria-describedby, aria-invalid). */
export const Input = forwardRef<HTMLInputElement, InputProps>(function Input(
  { label, hint, error, required, hideLabel, className, id: idProp, LeadingIcon, Leading, ...rest }, ref,
) {
  const auto = useId();
  const id = idProp ?? auto;
  return (
    <FieldFrame id={id} label={label} hint={hint} error={error} required={required} hideLabel={hideLabel} className={className}>
      <div className="relative">
        {LeadingIcon && <LeadingIcon size={16} aria-hidden className="absolute left-3 top-1/2 -translate-y-1/2 text-gray-500 pointer-events-none" />}
        {Leading && <span aria-hidden className="absolute left-3 top-1/2 -translate-y-1/2 text-gray-500 num pointer-events-none">{Leading}</span>}
        <input
          ref={ref} id={id} required={required}
          aria-invalid={error ? true : undefined}
          aria-describedby={describedBy(id, error, hint)}
          className={cx('input-field', LeadingIcon && '!pl-9', !!Leading && '!pl-7')}
          {...rest}
        />
      </div>
    </FieldFrame>
  );
});

export type AmountInputProps = Omit<InputProps, 'type' | 'LeadingIcon' | 'Leading' | 'inputMode'> & {
  /** Show the lakh / crore reading ("12.5 lakh") under the field. Default on. */
  words?: boolean;
};

/** Rupee amount field: `₹` inside the left edge, decimal keypad on phones, and a live "12.5 lakh" reading as the helper. */
export const AmountInput = forwardRef<HTMLInputElement, AmountInputProps>(function AmountInput(
  { words = true, hint, value, defaultValue, onChange, ...rest }, ref,
) {
  const [typed, setTyped] = useState(() => String(defaultValue ?? ''));
  const current = value !== undefined ? String(value) : typed;
  const reading = words ? formatINRWords(Number(current.replace(/[,\s]/g, ''))) : '';
  const helper = reading ? <>{hint ? <>{hint} · </> : null}<span className="num">{reading}</span></> : hint;
  return (
    <Input
      ref={ref}
      type="text"
      inputMode="decimal"
      autoComplete="off"
      Leading="₹"
      hint={helper}
      value={value}
      defaultValue={defaultValue}
      onChange={e => { setTyped(e.target.value); onChange?.(e); }}
      {...rest}
    />
  );
});

export function SearchInput(props: Omit<InputProps, 'LeadingIcon' | 'type'>) {
  return <Input type="search" LeadingIcon={Search} {...props} />;
}

export interface SelectProps extends Omit<SelectHTMLAttributes<HTMLSelectElement>, 'size'>, FieldFrameProps {
  children: ReactNode;
}

/** Native select (its popup is drawn by the OS, so it can never be clipped by a card) with a consistent chevron. */
export const Select = forwardRef<HTMLSelectElement, SelectProps>(function Select(
  { label, hint, error, required, hideLabel, className, id: idProp, children, ...rest }, ref,
) {
  const auto = useId();
  const id = idProp ?? auto;
  return (
    <FieldFrame id={id} label={label} hint={hint} error={error} required={required} hideLabel={hideLabel} className={className}>
      <div className="relative">
        <select
          ref={ref} id={id} required={required}
          aria-invalid={error ? true : undefined}
          aria-describedby={describedBy(id, error, hint)}
          className="input-field"
          {...rest}
        >
          {children}
        </select>
      </div>
    </FieldFrame>
  );
});

export interface TextareaProps extends TextareaHTMLAttributes<HTMLTextAreaElement>, FieldFrameProps {}

export const Textarea = forwardRef<HTMLTextAreaElement, TextareaProps>(function Textarea(
  { label, hint, error, required, hideLabel, className, id: idProp, ...rest }, ref,
) {
  const auto = useId();
  const id = idProp ?? auto;
  return (
    <FieldFrame id={id} label={label} hint={hint} error={error} required={required} hideLabel={hideLabel} className={className}>
      <textarea
        ref={ref} id={id} required={required}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy(id, error, hint)}
        className={cx('input-field min-h-[5rem]')}
        {...rest}
      />
    </FieldFrame>
  );
});
