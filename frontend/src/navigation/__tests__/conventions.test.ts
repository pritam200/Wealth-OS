import { describe, it, expect } from 'vitest';

const modules = import.meta.glob(['/src/**/*.tsx', '!/src/**/__tests__/**'], {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>;

const files = Object.entries(modules);

describe('icon and image conventions', () => {
  it('scans the source tree', () => {
    expect(files.length).toBeGreaterThan(100);
  });

  it('only uses the 16 / 20 / 24px icon sizes', () => {
    const bad: string[] = [];
    for (const [path, text] of files) {
      for (const m of text.matchAll(/<[A-Z]\w*[^>]*?\bsize=\{(\d+)\}/g)) {
        if (![16, 20, 24].includes(Number(m[1]))) bad.push(`${path}: size={${m[1]}}`);
      }
    }
    expect(bad).toEqual([]);
  });

  it('has no raw <img> outside the shared Image component', () => {
    const bad = files
      .filter(([path]) => !path.endsWith('/shared/Image.tsx'))
      .filter(([, text]) => /<img[\s>]/.test(text))
      .map(([path]) => path);
    expect(bad).toEqual([]);
  });
});
