import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { Plus } from 'lucide-react';
import { Avatar, Icon, ICON_SIZE, IconButton, Img, MediaFrame } from '..';

describe('icon scale', () => {
  it('exposes exactly 16 / 20 / 24px', () => {
    expect(ICON_SIZE).toEqual({ sm: 16, md: 20, lg: 24 });
  });

  it('Icon renders the scale size, is decorative by default and named when labelled', () => {
    const { container, rerender } = render(<Icon icon={Plus} size="md" />);
    const svg = container.querySelector('svg')!;
    expect(svg).toHaveAttribute('width', '20');
    expect(svg).toHaveClass('w-5', 'h-5');
    expect(svg).toHaveAttribute('aria-hidden', 'true');
    rerender(<Icon icon={Plus} size="lg" label="Add" />);
    expect(screen.getByRole('img', { name: 'Add' })).toHaveAttribute('width', '24');
  });
});

describe('IconButton', () => {
  it('is a named >=40px target with a 20px glyph by default and honours the size scale', () => {
    const onClick = vi.fn();
    const { container } = render(<IconButton Icon={Plus} label="Add holding" onClick={onClick} />);
    const btn = screen.getByRole('button', { name: 'Add holding' });
    expect(btn).toHaveClass('btn-icon');
    expect(btn).toHaveAttribute('title', 'Add holding');
    expect(container.querySelector('svg')).toHaveAttribute('width', '20');
    fireEvent.click(btn);
    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it('can render the dense 16px glyph while keeping the same hit area class', () => {
    const { container } = render(<IconButton Icon={Plus} label="Row action" iconSize="sm" />);
    expect(container.querySelector('svg')).toHaveAttribute('width', '16');
    expect(screen.getByRole('button')).toHaveClass('btn-icon');
  });
});

describe('Img', () => {
  it('writes width/height, lazy-loads and decodes async by default', () => {
    render(<Img src="/logo.png" alt="HDFC Bank" width={40} height={40} />);
    const img = screen.getByRole('img', { name: 'HDFC Bank' });
    expect(img).toHaveAttribute('width', '40');
    expect(img).toHaveAttribute('height', '40');
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(img).toHaveAttribute('decoding', 'async');
    expect(img).toHaveClass('object-cover');
  });

  it('loads eagerly for priority media', () => {
    render(<Img src="/hero.png" alt="Hero" width={640} height={360} priority />);
    expect(screen.getByRole('img', { name: 'Hero' })).toHaveAttribute('loading', 'eager');
  });

  it('swaps in a placeholder (not a broken image) when the file errors', () => {
    render(<Img src="/missing.png" alt="Axis Bluechip" width={48} height={48} fallback={<span>AX</span>} />);
    fireEvent.error(screen.getByRole('img', { name: 'Axis Bluechip' }));
    expect(screen.getByTestId('img-fallback')).toHaveTextContent('AX');
    expect(screen.getByTestId('img-fallback')).toHaveAttribute('aria-label', 'Axis Bluechip');
    expect(document.querySelector('img')).toBeNull();
  });

  it('shows the placeholder straight away when there is no src', () => {
    render(<Img src={null} alt="" width={36} height={36} />);
    expect(screen.getByTestId('img-fallback')).toHaveAttribute('aria-hidden', 'true');
  });
});

describe('Avatar', () => {
  it('is a square 36/40/48px thumbnail, round by default, with initials as the fallback', () => {
    render(<Avatar name="Priya Sharma" size="lg" />);
    const fb = screen.getByTestId('img-fallback');
    expect(fb).toHaveTextContent('PS');
    expect(fb).toHaveClass('w-12', 'h-12', 'aspect-square', 'rounded-full');
    expect(fb).toHaveStyle({ width: '48px', height: '48px' });
  });

  it('uses a rounded square for institutions and passes the size attrs to the image', () => {
    render(<Avatar name="Axis Bank" src="/axis.png" size="sm" shape="md" />);
    const img = screen.getByRole('img', { name: 'Axis Bank' });
    expect(img).toHaveClass('w-9', 'h-9', 'rounded-md', 'object-cover');
    expect(img).toHaveAttribute('width', '36');
  });
});

describe('MediaFrame', () => {
  it('fixes the aspect ratio so grids align and caps hero height', () => {
    const { container, rerender } = render(<MediaFrame><span>x</span></MediaFrame>);
    expect(container.firstElementChild).toHaveClass('aspect-video', 'max-h-[180px]');
    rerender(<MediaFrame ratio="4/3" hero><span>x</span></MediaFrame>);
    expect(container.firstElementChild).toHaveClass('aspect-[4/3]', 'max-h-[240px]');
  });
});
