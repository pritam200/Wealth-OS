import { usePrivacyStore } from '../store/privacyStore';

export const MASK_TEXT = '••••••';

const RUPEES_IN_TEXT = /[+−-]?₹\s?[−-]?[\d,]+(?:\.\d+)?/g;

export function useMaskedText() {
  const masked = usePrivacyStore(s => s.masked);
  return (value: string | number) => (masked ? MASK_TEXT : String(value));
}

export function useMaskedSentence() {
  const masked = usePrivacyStore(s => s.masked);
  return (text: string | null | undefined) =>
    text == null ? '' : masked ? text.replace(RUPEES_IN_TEXT, MASK_TEXT) : text;
}
