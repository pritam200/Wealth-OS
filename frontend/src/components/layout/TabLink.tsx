import type { AnchorHTMLAttributes, MouseEvent } from 'react';
import { tabHref } from '../../navigation/registry';
import { prefetchTab } from '../../navigation/prefetch';

interface Props extends Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href' | 'onClick' | 'onSelect'> {
  tabId: number;
  /** Marks the link as the current page (`aria-current="page"`). */
  current?: boolean;
  onSelect: (tabId: number) => void;
}

/** Real link to `/?tab=<id>` (so middle-click / "open in new tab" work) that navigates in-app on a plain click.
 *  Hovering or focusing it warms the target tab's code and data, so the click lands on a ready page. */
export function TabLink({ tabId, current, onSelect, children, ...rest }: Props) {
  const onClick = (e: MouseEvent<HTMLAnchorElement>) => {
    if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    onSelect(tabId);
  };
  return (
    <a
      href={tabHref(tabId)}
      aria-current={current ? 'page' : undefined}
      onClick={onClick}
      onPointerEnter={() => { if (!current) prefetchTab(tabId); }}
      onFocus={() => { if (!current) prefetchTab(tabId); }}
      {...rest}
    >
      {children}
    </a>
  );
}
