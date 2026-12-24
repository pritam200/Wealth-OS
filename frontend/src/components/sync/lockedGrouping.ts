import type { PendingPdf } from '../../api/gmail';
import { parseSender, parseServerTime } from './format';

const HINT_TEXT: Record<string, string> = {
  PAN_UPPERCASE: 'Your PAN in capitals, e.g. ABCDE1234F',
  PAN_LOWERCASE: 'Your PAN in small letters, e.g. abcde1234f',
  DOB_DDMMYYYY: 'Your date of birth as DDMMYYYY',
  DOB_DDMMYY: 'Your date of birth as DDMMYY',
  DOB_DDMM: 'Your date of birth as DDMM (day and month only)',
  PAN_UPPERCASE_PLUS_DOB_DDMMYYYY: 'Your PAN in capitals + date of birth DDMMYYYY',
  PAN_FIRST4_PLUS_DOB_DDMMYYYY: 'First 4 letters of PAN + date of birth DDMMYYYY',
  PAN_FIRST5_PLUS_DOB_DDMMYYYY: 'First 5 letters of PAN + date of birth DDMMYYYY',
  NAME_FIRST4_UPPER_PLUS_DDMM: 'First 4 letters of your name in capitals + birth day and month DDMM',
  NAME_FIRST4_LOWER_PLUS_DDMM: 'First 4 letters of your name in small letters + birth day and month DDMM',
  CUSTOM_SAVED: 'A password you chose earlier',
};

export const UNKNOWN_HINT_TEXT = 'Password format unknown — check the email for instructions';

/** The password format in friendly words. Free-text hints from the backend are shown as they are. */
export function passwordHintText(hint: string | null | undefined): string {
  const h = hint?.trim();
  if (!h) return UNKNOWN_HINT_TEXT;
  if (HINT_TEXT[h]) return HINT_TEXT[h];
  if (/^[A-Z0-9_]+$/.test(h)) {
    const words = h.toLowerCase().replace(/_/g, ' ');
    return words.charAt(0).toUpperCase() + words.slice(1);
  }
  return h;
}

export interface LockedGroup {
  /** Same sending address, same holder and same password rule — one password opens all of them. */
  key: string;
  senderName: string;
  senderAddress: string;
  /** Whose statements these are, for display: "Rupesh" for a family member; null for the user's own or unknown. */
  holderName: string | null;
  hint: string | null;
  hintText: string;
  items: PendingPdf[];
  /** Files where a saved password was tried and no longer works. */
  failedCount: number;
}

/** Senders whose display name says nothing about which of their mails it is. */
const SENDER_LABELS: Record<string, string> = {
  'donotreply@camsonline.com': 'CAMS (mailback)',
};

export function isFamilyStatement(pdf: PendingPdf): boolean {
  return pdf.status === 'FAMILY_HELD' || pdf.holderRole === 'FAMILY';
}

/** One holder of one sender's statements, without any identifier beyond a first name or a last-4. */
function holderPart(pdf: PendingPdf): string {
  if (pdf.holderRole === 'SELF') return 'self';
  const name = pdf.holderFirstName?.trim().toLowerCase();
  if (name) return `name:${name}`;
  const tail = pdf.holderAccountTail?.trim();
  return tail ? `tail:${tail}` : '';
}

function groupBy(pdfs: PendingPdf[], withHolderName: boolean): LockedGroup[] {
  const map = new Map<string, LockedGroup>();
  for (const pdf of pdfs) {
    const sender = parseSender(pdf.sender);
    const address = sender.address || pdf.providerKey?.trim().toLowerCase() || sender.key;
    const rule = pdf.passwordRule?.trim() || pdf.passwordHint?.trim() || null;
    const key = `${address}|${holderPart(pdf)}|${rule ?? ''}`;
    let g = map.get(key);
    if (!g) {
      const ruleHint = pdf.passwordRuleHint?.trim() || null;
      g = {
        key, senderName: SENDER_LABELS[sender.address] ?? sender.name, senderAddress: sender.address,
        holderName: withHolderName ? pdf.holderFirstName?.trim() || null : null,
        hint: ruleHint ?? (pdf.passwordHint?.trim() || null),
        hintText: ruleHint ?? passwordHintText(pdf.passwordHint), items: [], failedCount: 0,
      };
      map.set(key, g);
    }
    g.items.push(pdf);
    if (pdf.status === 'PASSWORD_FAILED') g.failedCount += 1;
  }
  const groups = [...map.values()];
  for (const g of groups) {
    g.items.sort((a, b) => (parseServerTime(b.createdAt) ?? 0) - (parseServerTime(a.createdAt) ?? 0) || b.id - a.id);
  }
  return groups.sort((a, b) =>
    b.items.length - a.items.length || a.senderName.localeCompare(b.senderName) || a.key.localeCompare(b.key));
}

/**
 * Groups the user's locked statements so a password is entered once per sender, holder and password
 * rule. The actual sending address is used, not the domain: one fund house's mailback and its
 * statements share a domain but not a password. Family members' statements are left out — see
 * {@link groupFamilyStatements}. Largest groups first, since they save the most typing.
 */
export function groupLockedStatements(pdfs: PendingPdf[]): LockedGroup[] {
  return groupBy(pdfs.filter((p) => !isFamilyStatement(p)), false);
}

/** Family members' statements, grouped by sender and holder, for display only (no password is asked). */
export function groupFamilyStatements(pdfs: PendingPdf[]): LockedGroup[] {
  return groupBy(pdfs.filter(isFamilyStatement), true);
}

export type UnlockOutcome =
  | { state: 'unlocked'; message: string }
  | { state: 'wrong'; message: string }
  | { state: 'error'; message: string }
  | { state: 'skipped'; message: string };

export interface UnlockStep { unlocked: boolean; message: string }

/**
 * Tries one password on every file of a group, one after another.
 *
 * While nothing has opened yet, a refusal stops the run: if the first file rejects the password,
 * the rest from the same sender will too, and re-sending a wrong password to each is pointless.
 * Once any file has opened, the rest are all tried and each outcome is reported on its own.
 */
export async function unlockGroup(
  ids: number[],
  unlock: (id: number) => Promise<UnlockStep>,
  onResult: (id: number, outcome: UnlockOutcome) => void,
): Promise<{ unlocked: number; failed: number; skipped: number }> {
  let unlocked = 0, failed = 0, skipped = 0;
  for (const id of ids) {
    if (unlocked === 0 && failed > 0) {
      skipped += 1;
      onResult(id, { state: 'skipped', message: 'Not tried — the password was refused for the first statement.' });
      continue;
    }
    try {
      const res = await unlock(id);
      if (res.unlocked) { unlocked += 1; onResult(id, { state: 'unlocked', message: res.message }); }
      else { failed += 1; onResult(id, { state: 'wrong', message: res.message }); }
    } catch {
      failed += 1;
      onResult(id, { state: 'error', message: 'Something went wrong — try again.' });
    }
  }
  return { unlocked, failed, skipped };
}
