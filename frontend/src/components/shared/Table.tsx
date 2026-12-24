import type { HTMLAttributes, ReactNode, ThHTMLAttributes } from 'react';
import { ChevronDown, ChevronsUpDown, ChevronUp } from 'lucide-react';
import { cx } from './cx';

/**
 * Scroll container for a `.data-table`: framed, vertically scrollable with a sticky header (and a sticky
 * `<tfoot>` of totals), and horizontally scrollable on narrow screens.
 *
 * Usage: <TableScroll><table className="data-table">…</table></TableScroll>
 * Right-align numeric columns with `className="text-right"` on both <th> and <td> (or `num-col`),
 * and format money with `formatINR` from utils/currency so amounts read ₹1,50,000.
 * Add `col-extra` to the <th>/<td> of secondary columns: they hide below 1280px (and beside an open
 * PeekDrawer), and `table-stack` on the <table> turns rows into labelled cards on phones.
 */
export function TableScroll({ className, children, ...rest }: HTMLAttributes<HTMLDivElement>) {
  return <div className={cx('table-scroll', className)} {...rest}>{children}</div>;
}

export interface TableGroupRowProps {
  /** Number of columns in the table, so the band spans the full width. */
  colSpan: number;
  /** Group name (a broker, a month). */
  label: ReactNode;
  /** Right-hand subtotal / count, e.g. `2 · ₹6,58,264`. */
  summary?: ReactNode;
  className?: string;
}

/** 32px band that titles a run of rows ("Zerodha · 2") with an optional subtotal at the right. Render inside `<tbody>`. */
export function TableGroupRow({ colSpan, label, summary, className }: TableGroupRowProps) {
  return (
    <tr className={cx('data-table-group', className)}>
      <td colSpan={colSpan}>
        <span className="flex items-center justify-between gap-3">
          <span className="font-semibold text-gray-300">{label}</span>
          {summary && <span className="num">{summary}</span>}
        </span>
      </td>
    </tr>
  );
}

export type SortDirection = 'asc' | 'desc';

export interface SortableThProps extends Omit<ThHTMLAttributes<HTMLTableCellElement>, 'onClick' | 'aria-sort'> {
  /** Current direction when this column is the sort key, otherwise `null`. */
  direction: SortDirection | null;
  onSort: () => void;
  children: ReactNode;
}

/** Column header that sorts: a real button inside the `<th>`, `aria-sort` on the cell, a chevron that shows the state. */
export function SortableTh({ direction, onSort, className, children, ...rest }: SortableThProps) {
  const Chevron = direction === 'asc' ? ChevronUp : direction === 'desc' ? ChevronDown : ChevronsUpDown;
  return (
    <th
      aria-sort={direction === 'asc' ? 'ascending' : direction === 'desc' ? 'descending' : 'none'}
      className={className}
      {...rest}
    >
      <button
        type="button"
        onClick={onSort}
        className={cx('inline-flex items-center gap-1 font-medium hover:text-ink', direction && 'text-ink')}
      >
        {children}
        <Chevron size={16} aria-hidden />
      </button>
    </th>
  );
}
