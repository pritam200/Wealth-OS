import { useEffect, useState } from 'react';
import type { ImgHTMLAttributes, ReactNode } from 'react';
import { AVAILABLE_LOGOS, institutionVisual, monogramStyle } from '../../theme/institutionTheme';
import type { InstitutionKind } from '../../theme/institutionTheme';
import { cx } from './cx';

/** Pixel size per avatar step: 24 / 32 (dense rows), 36 (list rows), 40 (default), 48 (cards / headers). */
export const AVATAR_PX = { xs: 24, compact: 32, sm: 36, md: 40, lg: 48 } as const;
export type AvatarSize = keyof typeof AVATAR_PX;
const AVATAR_CLASS: Record<AvatarSize, string> = { xs: 'w-6 h-6', compact: 'w-8 h-8', sm: 'w-9 h-9', md: 'w-10 h-10', lg: 'w-12 h-12' };

export interface ImgProps extends Omit<ImgHTMLAttributes<HTMLImageElement>, 'width' | 'height' | 'src'> {
  src?: string | null;
  /** Required: describes the image, or "" for purely decorative ones. */
  alt: string;
  /** Intrinsic size, written to the width/height attributes so the browser reserves the space
   *  before the file arrives (no layout shift). */
  width: number;
  height: number;
  /** Rendered instead of the image when `src` is empty or fails to load. */
  fallback?: ReactNode;
  /** Set for above-the-fold media: skips lazy loading. */
  priority?: boolean;
}

/**
 * Every <img> in the app goes through this: explicit width/height, `loading="lazy"` and
 * `decoding="async"` by default, and a placeholder block (never the browser's broken-image icon)
 * when the file is missing or errors.
 */
export function Img({ src, alt, width, height, fallback, priority, className, onError, ...rest }: ImgProps) {
  const [failed, setFailed] = useState(false);
  useEffect(() => { setFailed(false); }, [src]);

  if (!src || failed) {
    return (
      <span
        role={alt ? 'img' : undefined}
        aria-label={alt || undefined}
        aria-hidden={alt ? undefined : true}
        data-testid="img-fallback"
        className={cx('inline-flex items-center justify-center bg-surface-hover text-gray-500 overflow-hidden', className)}
        style={{ width, height }}
      >
        {fallback ?? <span aria-hidden className="block w-1/2 h-1/2 rounded-sm bg-surface-border" />}
      </span>
    );
  }
  return (
    <img
      src={src}
      alt={alt}
      width={width}
      height={height}
      loading={priority ? 'eager' : 'lazy'}
      decoding="async"
      className={cx('object-cover', className)}
      onError={e => { setFailed(true); onError?.(e); }}
      {...rest}
    />
  );
}

function initialsOf(name: string): string {
  const words = name.replace(/[^\p{L}\p{N}\s&]/gu, ' ').trim().split(/\s+/).filter(Boolean);
  if (words.length === 0) return '?';
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}

export interface AvatarProps {
  /** Person, bank, card, fund or company name — used for the alt text and the initials fallback. */
  name: string;
  src?: string | null;
  size?: AvatarSize;
  /** `full` / `circle` for people and stocks, `md` / `square` (rounded square) for institutions, funds and merchants. */
  shape?: 'full' | 'md' | 'circle' | 'square';
  /**
   * Treat `name` as an institution: the fallback becomes a deterministic tinted monogram (same name, same colour,
   * everywhere) and a licensed logo from /public/logos is used when one exists.
   */
  kind?: InstitutionKind;
  /** The name is printed next to the avatar, so screen readers should skip the image. */
  decorative?: boolean;
  className?: string;
}

/** Square avatar / logo, 24–48px, `object-cover`, with an initials fallback of the same size when there is no
 *  image or it fails to load (so rows never shift). */
export function Avatar({ name, src, size = 'md', shape = 'full', kind, decorative, className }: AvatarProps) {
  const px = AVATAR_PX[size];
  const round = shape === 'full' || shape === 'circle';
  const frame = cx(
    AVATAR_CLASS[size], 'aspect-square shrink-0 overflow-hidden',
    round ? 'rounded-full' : 'rounded-md', className,
  );
  const visual = kind ? institutionVisual(name, kind) : null;
  const logo = src ?? (visual && AVAILABLE_LOGOS.has(visual.slug) ? visual.logoSrc : null);
  return (
    <Img
      src={logo}
      alt={decorative ? '' : name}
      width={px}
      height={px}
      className={frame}
      fallback={
        <span
          aria-hidden
          style={visual ? monogramStyle(visual.series) : undefined}
          className={cx(
            'flex h-full w-full items-center justify-center font-semibold select-none',
            !visual && 'font-bold text-brand-light',
            size === 'lg' ? 'text-base' : 'text-xs',
          )}
        >
          {visual ? visual.initials : initialsOf(name)}
        </span>
      }
    />
  );
}

export interface MediaFrameProps {
  /** `video` (16:9) or `4/3`, so a grid of previews lines up whatever the source dimensions. */
  ratio?: 'video' | '4/3';
  /** Hero / banner media: caps the height (240px) instead of letting it grow with the width. Every other preview is capped at 180px. */
  hero?: boolean;
  className?: string;
  children: ReactNode;
}

/** Fixed-aspect container for card previews and hero media. Put an <Img className="w-full h-full"/>
 *  inside; it is cropped with `object-cover`, never stretched. */
export function MediaFrame({ ratio = 'video', hero, className, children }: MediaFrameProps) {
  return (
    <div
      className={cx(
        'relative w-full overflow-hidden rounded-card bg-surface-hover',
        ratio === 'video' ? 'aspect-video' : 'aspect-[4/3]',
        hero ? 'max-h-[240px]' : 'max-h-[180px]',
        className,
      )}
    >
      {children}
    </div>
  );
}
