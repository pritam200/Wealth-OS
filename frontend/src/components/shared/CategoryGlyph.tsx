import { categoryColor, categoryIcon } from '../../theme/chartTheme';
import { cx } from './cx';

/** Spending/income category icon on a tile tinted with that category's chart colour. */
export function CategoryGlyph({ category, color, size = 'md', className }: {
  category: string; color?: string; size?: 'sm' | 'md'; className?: string;
}) {
  const Icon = categoryIcon(category);
  const c = color ?? categoryColor(category);
  return (
    <span aria-hidden
      className={cx('inline-flex items-center justify-center shrink-0', size === 'sm' ? 'w-6 h-6 rounded-md' : 'w-8 h-8 rounded-lg', className)}
      style={{ color: c, background: `color-mix(in srgb, ${c} 14%, transparent)` }}>
      <Icon size={16} />
    </span>
  );
}
