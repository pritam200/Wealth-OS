import { describe, it, expect, vi } from 'vitest';
import type { PendingPdf } from '../../../api/gmail';
import { groupFamilyStatements, groupLockedStatements, passwordHintText, unlockGroup, UNKNOWN_HINT_TEXT } from '../lockedGrouping';

let seq = 0;
const pdf = (over: Partial<PendingPdf> = {}): PendingPdf => ({
  id: ++seq, filename: `note-${seq}.pdf`, sender: 'Zerodha <no-reply-contract-notes@zerodha.com>', subject: 'Contract note',
  providerKey: null, status: 'NEEDS_PASSWORD', resultSummary: null, passwordHint: 'PAN_UPPERCASE', pipelineSteps: null,
  tradesExtracted: null, tradesImported: null, textSnippet: null, createdAt: '2026-03-01T10:00:00', unlockedAt: null, ...over,
});

describe('passwordHintText', () => {
  it('describes known formats in plain words', () => {
    expect(passwordHintText('PAN_UPPERCASE')).toBe('Your PAN in capitals, e.g. ABCDE1234F');
    expect(passwordHintText('PAN_FIRST4_PLUS_DOB_DDMMYYYY')).toBe('First 4 letters of PAN + date of birth DDMMYYYY');
    expect(passwordHintText('DOB_DDMMYYYY')).toContain('DDMMYYYY');
  });
  it('humanises unknown enums and keeps free text', () => {
    expect(passwordHintText('SOME_NEW_FORMAT')).toBe('Some new format');
    expect(passwordHintText('Your client id, then 4 digits')).toBe('Your client id, then 4 digits');
  });
  it('says so when the format is unknown', () => {
    expect(passwordHintText(null)).toBe(UNKNOWN_HINT_TEXT);
    expect(passwordHintText('  ')).toBe(UNKNOWN_HINT_TEXT);
  });
});

describe('groupLockedStatements', () => {
  it('puts the same sender and hint into one group', () => {
    const files = Array.from({ length: 10 }, () => pdf());
    const groups = groupLockedStatements(files);
    expect(groups).toHaveLength(1);
    expect(groups[0].items).toHaveLength(10);
    expect(groups[0].senderName).toBe('Zerodha');
    expect(groups[0].senderAddress).toBe('no-reply-contract-notes@zerodha.com');
    expect(groups[0].hintText).toBe('Your PAN in capitals, e.g. ABCDE1234F');
  });

  it('splits by hint and by sender', () => {
    const groups = groupLockedStatements([
      pdf(), pdf(),
      pdf({ passwordHint: 'DOB_DDMMYYYY' }),
      pdf({ sender: 'HDFC Securities <noreply@hdfcsec.com>' }),
      pdf({ passwordHint: null }),
    ]);
    expect(groups).toHaveLength(4);
  });

  it('matches senders regardless of display name or case', () => {
    const groups = groupLockedStatements([
      pdf({ sender: 'ZERODHA <A@Zerodha.com>' }), pdf({ sender: 'a@zerodha.com' }),
    ]);
    expect(groups).toHaveLength(1);
  });

  it('keeps two addresses of one domain apart: CAMS mailback is not the CAMS statement', () => {
    const groups = groupLockedStatements([
      pdf({ sender: 'CAMS <donotreply@camsonline.com>', providerKey: 'camsonline.com', passwordRule: 'MAILBACK_CUSTOM' }),
      pdf({ sender: 'CAMS <donotreply@camsonline.com>', providerKey: 'camsonline.com', passwordRule: 'MAILBACK_CUSTOM' }),
      pdf({ sender: 'CAMS <camsmailer@camsonline.com>', providerKey: 'camsonline.com', passwordRule: 'PAN_UPPER' }),
    ]);
    expect(groups).toHaveLength(2);
    expect(groups[0].senderName).toBe('CAMS (mailback)');
    expect(groups[0].items).toHaveLength(2);
  });

  it('splits one sender by holder, so one holder\'s password is never typed for another', () => {
    const axis = 'Axis Bank <statements@axis.bank.in>';
    const groups = groupLockedStatements([
      pdf({ sender: axis, holderRole: 'SELF', passwordRule: 'NAME4_CUSTOMERID9' }),
      pdf({ sender: axis, holderRole: 'UNKNOWN', holderAccountTail: '1111', passwordRule: 'NAME4_CUSTOMERID9' }),
      pdf({ sender: axis, holderRole: 'SELF', passwordRule: 'NAME4_CUSTOMERID9' }),
    ]);
    expect(groups.map(g => g.items.length)).toEqual([2, 1]);
  });

  it('shows the rule worded for the holder in preference to the generic hint', () => {
    const [g] = groupLockedStatements([pdf({
      sender: 'HDFC Bank <corporatenetbanking@hdfcbank.bank.in>', holderRole: 'SELF', passwordHint: 'PAN_UPPERCASE',
      passwordRule: 'ACCOUNT_FIRST6', passwordRuleHint: 'First 6 digits of your HDFC Bank account number ending 9546',
    })]);
    expect(g.hintText).toBe('First 6 digits of your HDFC Bank account number ending 9546');
  });

  it('leaves family members\' statements out of the locked groups', () => {
    const groups = groupLockedStatements([
      pdf({ status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Rupesh' }),
      pdf({ holderRole: 'FAMILY', holderFirstName: 'Uma' }),
      pdf({ holderRole: 'SELF' }),
    ]);
    expect(groups).toHaveLength(1);
    expect(groups[0].items).toHaveLength(1);
  });

  it('counts files whose saved password failed and puts the biggest group first', () => {
    const groups = groupLockedStatements([
      pdf({ sender: 'solo@bank.in' }),
      pdf({ status: 'PASSWORD_FAILED' }), pdf({ status: 'PASSWORD_FAILED' }), pdf(),
    ]);
    expect(groups[0].items).toHaveLength(3);
    expect(groups[0].failedCount).toBe(2);
    expect(groups[1].items).toHaveLength(1);
  });

  it('is empty for no statements', () => {
    expect(groupLockedStatements([])).toEqual([]);
  });
});

describe('groupFamilyStatements', () => {
  it('groups family statements by sender and holder, with the first name', () => {
    const axis = 'Axis Bank <statements@axis.bank.in>';
    const groups = groupFamilyStatements([
      pdf({ sender: axis, status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Uma', passwordRule: 'NAME4_DDMM' }),
      pdf({ sender: axis, status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Uma', passwordRule: 'NAME4_DDMM' }),
      pdf({ sender: axis, status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Rupesh', passwordRule: 'NAME4_CUSTOMERID9' }),
      pdf({ sender: 'CAMS <donotreply@camsonline.com>', status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Rupesh' }),
      pdf({ holderRole: 'SELF' }),
    ]);
    expect(groups).toHaveLength(3);
    expect(groups[0].holderName).toBe('Uma');
    expect(groups[0].items).toHaveLength(2);
    expect(groups.map(g => g.senderName)).toContain('CAMS (mailback)');
  });
});

describe('unlockGroup', () => {
  it('tries every file and reports each result', async () => {
    const unlock = vi.fn(async (id: number) => ({ unlocked: id !== 2, message: id === 2 ? 'Wrong password' : 'Unlocked' }));
    const seen: Record<number, string> = {};
    const res = await unlockGroup([1, 2, 3], unlock, (id, o) => { seen[id] = o.state; });
    expect(unlock).toHaveBeenCalledTimes(3);
    expect(seen).toEqual({ 1: 'unlocked', 2: 'wrong', 3: 'unlocked' });
    expect(res).toEqual({ unlocked: 2, failed: 1, skipped: 0 });
  });

  it('stops after the first refusal when nothing has opened yet', async () => {
    const unlock = vi.fn(async () => ({ unlocked: false, message: 'Wrong password' }));
    const seen: Record<number, string> = {};
    const res = await unlockGroup([1, 2, 3], unlock, (id, o) => { seen[id] = o.state; });
    expect(unlock).toHaveBeenCalledTimes(1);
    expect(seen).toEqual({ 1: 'wrong', 2: 'skipped', 3: 'skipped' });
    expect(res).toEqual({ unlocked: 0, failed: 1, skipped: 2 });
  });

  it('records a thrown request as an error', async () => {
    const seen: string[] = [];
    await unlockGroup([1], async () => { throw new Error('network'); }, (_id, o) => seen.push(o.state));
    expect(seen).toEqual(['error']);
  });
});
