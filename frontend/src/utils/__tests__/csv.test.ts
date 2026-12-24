import { describe, it, expect } from 'vitest';
import { escapeCsvCell, buildCsv } from '../csv';

describe('csv serializer', () => {
  it('escapes formula injection prefixes and RFC-4180 characters', () => {
    expect(escapeCsvCell('=CMD()')).toBe("'=CMD()");
    expect(escapeCsvCell('+1234')).toBe("'+1234");
    expect(escapeCsvCell('-100')).toBe("'-100");
    expect(escapeCsvCell('@SUM(A1)')).toBe("'@SUM(A1)");
    expect(escapeCsvCell('HDFC, Bank')).toBe('"HDFC, Bank"');
    expect(escapeCsvCell('Say "Hi"')).toBe('"Say ""Hi"""');
    expect(escapeCsvCell(null)).toBe('');
  });

  it('builds CRLF-delimited CSV rows', () => {
    const out = buildCsv(['Symbol', 'Amount'], [['TCS', 1200], ['=HYPERLINK("x")', 'a,b']]);
    expect(out).toBe('Symbol,Amount\r\nTCS,1200\r\n"\'=HYPERLINK(""x"")","a,b"\r\n');
  });
});
