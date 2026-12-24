const IST_OFFSET_MIN = 330;
const ZONELESS = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?$/;
const DATE_ONLY = /^(\d{4})-(\d{2})-(\d{2})$/;
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** ₹1,50,000 — Indian digit grouping, paise only when the amount has them. */
export function formatInr(n: number | null | undefined): string {
  if (n == null || Number.isNaN(n)) return '—';
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: 'INR',
    maximumFractionDigits: Number.isInteger(n) ? 0 : 2,
  }).format(n);
}

/**
 * Epoch milliseconds of a timestamp from the API, or null when it can't be read.
 *
 * The backend serialises `LocalDateTime` without a zone ("2026-12-08T14:12:00"), written in the
 * server's own clock, which for this app is India time. Such values are therefore read as IST
 * rather than as the browser's local zone, so the displayed time does not shift with the viewer.
 * Values carrying an explicit zone ("…Z", "+05:30") are honoured as they are.
 */
export function parseServerTime(iso: string | null | undefined): number | null {
  if (!iso) return null;
  const m = ZONELESS.exec(iso);
  if (m) {
    const [, y, mo, d, h, mi, s] = m;
    return Date.UTC(+y, +mo - 1, +d, +h, +mi, +(s ?? 0)) - IST_OFFSET_MIN * 60_000;
  }
  const t = new Date(iso).getTime();
  return Number.isNaN(t) ? null : t;
}

const IST_DATE_TIME = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata', day: 'numeric', month: 'short', year: 'numeric',
  hour: 'numeric', minute: '2-digit', hour12: true,
});
const IST_TIME = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata', hour: 'numeric', minute: '2-digit', hour12: true,
});

/** "8 Dec 2026, 2:12 pm IST". */
export function formatIst(iso: string | null | undefined): string {
  const t = parseServerTime(iso);
  return t == null ? '—' : `${IST_DATE_TIME.format(t)} IST`;
}

/** "2:12 pm IST". */
export function formatIstTime(iso: string | null | undefined): string {
  const t = parseServerTime(iso);
  return t == null ? '—' : `${IST_TIME.format(t)} IST`;
}

/** "20 min ago" / "Never". */
export function timeAgo(iso: string | null | undefined, now: number = Date.now()): string {
  const t = parseServerTime(iso);
  if (t == null) return 'Never';
  const mins = Math.floor((now - t) / 60_000);
  if (mins < 1) return 'Just now';
  if (mins < 60) return `${mins} min ago`;
  if (mins < 1440) return `${Math.floor(mins / 60)}h ago`;
  return `${Math.floor(mins / 1440)}d ago`;
}

/** A calendar date ("2026-03-12") as "12 Mar 2026" — no zone maths, since it has no time. */
export function formatDay(value: string | null | undefined): string {
  if (!value) return '—';
  const m = DATE_ONLY.exec(value.slice(0, 10));
  if (!m) return value;
  return `${+m[3]} ${MONTHS[+m[2] - 1]} ${m[1]}`;
}

export interface SenderParts {
  /** What to show: the display name, or the address when there is no name. */
  name: string;
  /** Lower-cased address, '' when none could be found. */
  address: string;
  /** Stable key for grouping and filtering. */
  key: string;
}

/** Splits `"HDFC Bank" <alerts@hdfcbank.net>` into its name and address. */
export function parseSender(sender: string | null | undefined): SenderParts {
  const raw = (sender ?? '').trim();
  if (!raw) return { name: 'Unknown sender', address: '', key: 'unknown' };
  const angle = /^(.*?)<\s*([^>\s]+)\s*>\s*$/.exec(raw);
  const address = (angle ? angle[2] : /[^\s<>"]+@[^\s<>"]+/.exec(raw)?.[0] ?? '').toLowerCase();
  const display = (angle ? angle[1] : address ? '' : raw).replace(/^["'\s]+|["'\s]+$/g, '');
  return { name: display || address || raw, address, key: address || raw.toLowerCase() };
}
