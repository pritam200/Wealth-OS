import type { LucideIcon, LucideProps } from 'lucide-react';
import { cx } from './cx';

/**
 * The only three glyph sizes the UI uses.
 *  - `sm` 16px  inline with text, badges, chips, dense table actions
 *  - `md` 20px  nav links, buttons, form controls, icon buttons
 *  - `lg` 24px  primary mobile tab-bar icons and prominent headers / empty states
 */
export const ICON_SIZE = { sm: 16, md: 20, lg: 24 } as const;
export type IconSize = keyof typeof ICON_SIZE;

export const ICON_CLASS: Record<IconSize, string> = {
  sm: 'w-4 h-4',
  md: 'w-5 h-5',
  lg: 'w-6 h-6',
};

export interface IconProps extends Omit<LucideProps, 'size' | 'ref'> {
  icon: LucideIcon;
  size?: IconSize;
  /** Accessible name. Omit for decorative glyphs (they are hidden from assistive tech). */
  label?: string;
}

/** Sized, non-shrinking wrapper around a lucide glyph. Prefer it in new code; existing call
 *  sites pass `size={16|20|24}` straight to the glyph, which is equivalent. */
export function Icon({ icon: Glyph, size = 'sm', label, className, ...rest }: IconProps) {
  return (
    <Glyph
      size={ICON_SIZE[size]}
      className={cx(ICON_CLASS[size], 'shrink-0', className)}
      aria-hidden={label ? undefined : true}
      aria-label={label}
      role={label ? 'img' : undefined}
      {...rest}
    />
  );
}
