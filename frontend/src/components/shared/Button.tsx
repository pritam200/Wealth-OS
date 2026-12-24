import type { ButtonHTMLAttributes, ReactNode } from 'react';
import { Loader2 } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import { ICON_SIZE } from './Icon';
import type { IconSize } from './Icon';

type Variant = 'primary' | 'secondary' | 'ghost' | 'danger';
type Size = 'sm' | 'md' | 'lg';

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: Variant;
  size?: Size;
  Icon?: LucideIcon;
  /** Trailing glyph (an arrow after "Details"). */
  IconRight?: LucideIcon;
  /** Shows a spinner in place of `Icon` (the label stays), disables the button and sets aria-busy. */
  loading?: boolean;
  children?: ReactNode;
}

const VARIANT: Record<Variant, string> = {
  primary: 'btn-primary', secondary: 'btn-secondary', ghost: 'btn-ghost', danger: 'btn-danger',
};
const SIZE: Record<Size, string> = { sm: 'btn-sm', md: '', lg: 'btn-lg' };

/** Standard text button. Variants map onto the `.btn-*` classes so class-based and component
 *  buttons are visually identical. */
export function Button({
  variant = 'secondary', size = 'md', Icon, IconRight, loading, disabled, className, children, type = 'button', ...rest
}: ButtonProps) {
  const iconSize = size === 'sm' ? ICON_SIZE.sm : ICON_SIZE.md;
  return (
    <button
      type={type}
      className={cx(VARIANT[variant], SIZE[size], className)}
      disabled={disabled || loading}
      aria-busy={loading || undefined}
      {...rest}
    >
      {loading ? <Loader2 size={iconSize} className="animate-spin" aria-hidden /> : Icon && <Icon size={iconSize} aria-hidden />}
      {children}
      {IconRight && <IconRight size={iconSize} aria-hidden />}
    </button>
  );
}

export interface IconButtonProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label'> {
  Icon: LucideIcon;
  /** Required: icon-only buttons have no visible text, so this is their accessible name and tooltip. */
  label: string;
  /** Glyph size on the 16/20/24 scale. The hit area is unaffected (36px, 44px on touch). */
  iconSize?: IconSize;
}

/** Icon-only button: 36px (44px on touch), glyph 20px by default (`.btn-icon`); sit adjacent ones `gap-2` apart. */
export function IconButton({ Icon, label, iconSize = 'md', className, type = 'button', ...rest }: IconButtonProps) {
  return (
    <button type={type} aria-label={label} title={label} className={cx('btn-icon', className)} {...rest}>
      <Icon size={ICON_SIZE[iconSize]} aria-hidden />
    </button>
  );
}
