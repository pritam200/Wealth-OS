import type { ComponentType } from 'react';
import type { LucideIcon } from 'lucide-react';

/** A destination in the app. The URL is `/?tab=<id>`; ids are stable and bookmarked. */
export interface NavTab {
  id: number;
  label: string;
  /** Extra words the command palette matches on (synonyms, old names, module names). */
  keywords?: readonly string[];
  /** Jump targets inside the page: drive the section pill bar AND the command palette. */
  anchors?: readonly SectionAnchor[];
  /** Page to render. Optional so pure-data fixtures (tests) can omit it. */
  component?: ComponentType<TabComponentProps>;
}

export interface TabComponentProps {
  /** Navigate to another destination by tab id. */
  onNavigate: (tabId: number) => void;
}

export interface SectionAnchor {
  /** DOM id of the section on the page. */
  id: string;
  label: string;
  keywords?: readonly string[];
}

/** Section hue (index.css `[data-accent]` / `.tone-*`). Drives the page's hero, header chip, tabs and nav pill. */
export type Accent = 'indigo' | 'violet' | 'blue' | 'amber' | 'rose' | 'teal' | 'green' | 'orange' | 'sky' | 'fuchsia' | 'slate';

/** A sidebar entry. A one-tab section is a plain link; a multi-tab one expands into its tabs. */
export interface NavSection {
  id: string;
  label: string;
  Icon: LucideIcon;
  tabs: readonly NavTab[];
  /** Id of the group (see NAV_GROUPS) this section is listed under. Legacy fixtures may use a plain label. */
  group?: string;
  keywords?: readonly string[];
  /** Pin to the mobile bottom bar. Keep these to four: the fifth slot is the "More" sheet. */
  mobile?: { label: string; order: number };
  /** Hue of the section; falls back to its group's, then indigo. */
  accent?: Accent;
  /** Colour of this entry's icon tile in the navigation only; the page itself uses `accent`. */
  tint?: Accent;
}

export interface NavGroup {
  id: string;
  label: string;
  Icon: LucideIcon;
  accent?: Accent;
  /** Colour of this entry's icon tile in the navigation only; the page itself uses `accent`. */
  tint?: Accent;
  /** Housekeeping pages (data, settings): pinned to the foot of the sidebar, apart from the everyday groups. */
  utility?: boolean;
}

export type PaletteEntryKind = 'page' | 'section' | 'action' | 'record';

export interface PaletteEntry {
  id: string;
  kind: PaletteEntryKind;
  label: string;
  /** Where it lives, shown as secondary text: "Investments › Stocks". */
  context?: string;
  keywords: readonly string[];
  Icon: LucideIcon;
  /** Tab to open (pages and sections). */
  tabId?: number;
  /** Section id to scroll to once the page has rendered. For records: the DOM id of the row/card to scroll to, when it has one. */
  anchorId?: string;
  /** Action handler (kind === 'action'). */
  run?: () => void;
}
