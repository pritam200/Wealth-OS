/** Funds are told apart from stocks by the `.MF` suffix, so a typed code or a name-based one always gets it. */
export function mfSymbol(code: string, name: string): string {
  const base = (code.trim() || `MF_${name.trim().replace(/\s+/g, '_').slice(0, 20)}`).toUpperCase();
  return base.endsWith('.MF') ? base : `${base}.MF`;
}
