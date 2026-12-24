import type { ReactNode } from 'react';
import { ShieldCheck, Lock, Mail, PieChart, CreditCard, Receipt, Landmark } from 'lucide-react';
import { BrandLogo } from '../../components/shared/BrandLogo';
import { CardFace } from '../../components/wealth/CardFace';

const FEATURES = [
  { Icon: PieChart, label: 'Stocks & funds', hint: 'Returns, tax and risk' },
  { Icon: CreditCard, label: 'Cards & rewards', hint: 'Best card per purchase' },
  { Icon: Receipt, label: 'Spend', hint: 'Every statement reconciled' },
  { Icon: Landmark, label: 'Deposits & loans', hint: 'One net worth' },
] as const;

/** Left half of the sign-in and register pages (large screens): logo, headline, feature tiles, card art, trust notes. */
export function AuthBrandPanel({ headline, children }: { headline: string; children: ReactNode }) {
  return (
    <div className="hidden lg:flex lg:w-[46%] flex-col justify-between gap-8 p-12 text-white relative overflow-hidden isolate"
      style={{ background: 'linear-gradient(140deg, #022C22 0%, #065F46 45%, #0F766E 100%)' }}>
      <div className="absolute inset-0 -z-10 opacity-[0.12]"
        style={{ backgroundImage: 'radial-gradient(circle at 20% 20%, white 1px, transparent 1.2px)', backgroundSize: '26px 26px' }} />
      <div className="absolute -right-32 -top-32 w-[28rem] h-[28rem] rounded-full -z-10"
        style={{ background: 'radial-gradient(circle, rgba(16,185,129,0.45), transparent 65%)' }} />
      <div className="absolute -left-24 -bottom-40 w-[26rem] h-[26rem] rounded-full -z-10"
        style={{ background: 'radial-gradient(circle, rgba(45,212,191,0.25), transparent 65%)' }} />

      <BrandLogo markSize={44} onDark />

      <div className="space-y-6">
        <div>
          <h2 className="text-3xl xl:text-4xl font-bold leading-tight mb-3 max-w-lg">{headline}</h2>
          <div className="text-white/80 text-sm leading-relaxed max-w-md">{children}</div>
        </div>

        <div className="flex items-center gap-8">
          <ul className="grid grid-cols-2 gap-2.5 flex-1 max-w-sm">
            {FEATURES.map(({ Icon, label, hint }) => (
              <li key={label} className="rounded-xl border border-white/15 bg-white/[0.08] backdrop-blur-sm p-3">
                <span className="inline-flex items-center justify-center w-9 h-9 rounded-lg bg-white/15 mb-2" aria-hidden>
                  <Icon size={20} />
                </span>
                <p className="text-sm font-semibold leading-tight">{label}</p>
                <p className="text-2xs text-white/70 mt-0.5">{hint}</p>
              </li>
            ))}
          </ul>
          <div className="relative w-56 h-44 shrink-0 hidden xl:block" aria-hidden>
            <div className="absolute inset-x-0 top-0 rotate-[-10deg] opacity-80">
              <CardFace name="Travel Signature" issuer="" network="Visa" lastFour={null} />
            </div>
            <div className="absolute inset-x-0 top-10 left-6 rotate-[5deg]">
              <CardFace name="Everyday RuPay" issuer="" network="RuPay" lastFour={null} />
            </div>
          </div>
        </div>
      </div>

      <ul className="space-y-2.5 text-sm text-white/85">
        <li className="flex items-center gap-2.5"><ShieldCheck size={16} aria-hidden /> Bank/broker credentials are never stored in plaintext</li>
        <li className="flex items-center gap-2.5"><Lock size={16} aria-hidden /> PAN and DOB are encrypted at rest, never shown back to anyone</li>
        <li className="flex items-center gap-2.5"><Mail size={16} aria-hidden /> Email verified before any account is created</li>
      </ul>
    </div>
  );
}
