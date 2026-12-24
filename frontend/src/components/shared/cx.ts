/** Joins class names, skipping falsy values. */
export function cx(...parts: Array<string | false | null | undefined>): string {
  return parts.filter(Boolean).join(' ');
}

/**
 * Colour intent of a component. The semantic ones (bull / bear / neutral …) keep their meaning; the hue ones (teal,
 * rose, blue, orange, fuchsia) give modules their own colour; `section` follows the hue of the page being viewed.
 * Each maps to a `.tone-*` class in index.css that sets --tone / --tone-ink / --tone-from / --tone-to.
 */
export type Tone =
  | 'brand' | 'bull' | 'bear' | 'neutral' | 'gold' | 'accent' | 'violet' | 'muted'
  | 'teal' | 'rose' | 'blue' | 'orange' | 'fuchsia' | 'indigo' | 'amber' | 'green' | 'red' | 'sky' | 'slate' | 'section';

/** `.tone-*` class for a Tone. */
export const toneClass = (tone: Tone) => `tone-${tone}`;
