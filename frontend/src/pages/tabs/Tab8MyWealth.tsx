import { useState, useCallback } from 'react';
import { UploadCloud, Wallet } from 'lucide-react';
import { BulkImportModal } from '../../components/BulkImportModal';
import { DividendSection } from '../../components/wealth/DividendSection';
import { NetWorthTrend } from '../../components/wealth/NetWorthTrend';
import { EpfSection } from '../../components/wealth/EpfSection';
import { FDSection } from '../../components/wealth/FDSection';
import { RDSection } from '../../components/wealth/RDSection';
import { LoanSection } from '../../components/wealth/LoanSection';
import { InsuranceSection } from '../../components/wealth/InsuranceSection';
import { OtherAssetsSection } from '../../components/wealth/OtherAssetsSection';
import { WealthCalculator } from '../../components/wealth/WealthCalculator';
import { CashAccountsSection } from '../../components/wealth/CashAccountsSection';
import { ChunkRebalancingTracker } from '../../components/wealth/ChunkRebalancingTracker';
import { ConcentrationRiskCard } from '../../components/wealth/ConcentrationRiskCard';
import { TargetMixCard } from '../../components/wealth/TargetMixCard';
import { useCachedQuery } from '../../data/useCachedQuery';
import { Q } from '../../data/queries';
import { PortfolioSection, NetWorthBar } from './Tab7RiskMatrix';
import { LoadFailure } from '../../components/shared/LoadFailure';
import { StickyToolbar, TabWorkspace } from '../../components/shared/Workspace';
import { Button } from '../../components/shared/Button';
import { SectionHeader } from '../../components/shared/SectionHeader';
import { SectionNav } from '../../components/shared/SectionNav';
import { PageHeader } from '../../components/shared/PageHeader';
import { PAGE_ANCHORS } from '../../navigation/anchors';

/* ─────────────────────────────────────────────────────────────
   MAIN TAB — MY WEALTH
───────────────────────────────────────────────────────────── */
export function Tab8MyWealth() {
  const [showImport, setShowImport] = useState(false);

  // Both loads used to swallow their error, leaving wealth null — which renders a net worth of
  // ₹0 and silently hides the trend chart, indistinguishable from a genuinely empty account.
  // Cached: coming back shows the last figures immediately and refreshes them behind the page.
  const trackingQ = useCachedQuery(Q.trackingSummary.key, Q.trackingSummary.fetch);
  const wealthQ = useCachedQuery(Q.wealthSummary.key, Q.wealthSummary.fetch);
  const summary = trackingQ.data;
  const wealth = wealthQ.data;
  const failed = trackingQ.error !== null || wealthQ.error !== null;
  const reloadTracking = trackingQ.reload;
  const reloadWealth = wealthQ.reload;
  const loadSummary = useCallback(() => { void reloadTracking(); void reloadWealth(); }, [reloadTracking, reloadWealth]);

  const totalAssets = wealth?.totalAssets ?? 0;

  return (
    <TabWorkspace className="!space-y-5">
      {showImport && (
        <BulkImportModal
          onClose={() => setShowImport(false)}
          onDone={() => { loadSummary(); setShowImport(false); }}
        />
      )}
      <PageHeader art="wealth" Icon={Wallet} title="My Wealth" subtitle="Everything you own and owe: cash, deposits, investments, loans and insurance" />
      <StickyToolbar
        actions={<Button size="sm" Icon={UploadCloud} onClick={() => setShowImport(true)}>Bulk import</Button>}
        below={<SectionNav embedded items={PAGE_ANCHORS[8]} />}
      />

      <div id="wealth-networth" className="scroll-mt-anchor space-y-5">
        {failed
          ? <LoadFailure what="your wealth summary" onRetry={loadSummary} />
          : <NetWorthBar wealth={wealth} emi={summary?.totalMonthlyEmi ?? 0} />}

        {!failed && totalAssets > 0 && <NetWorthTrend />}
      </div>

      {/* Asset breakdown — what you own, by class. Kept separate from the transaction
          ledger below it, which is the record of how it got that way. */}
      <div id="wealth-liquid" className="scroll-mt-anchor">
        <SectionHeader title="Liquid Assets" description="Cash accounts and rebalancing buckets" />
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <CashAccountsSection />
          <ChunkRebalancingTracker />
        </div>
      </div>

      <div id="wealth-equity" className="scroll-mt-anchor">
        <SectionHeader title="Equity &amp; Funds" description="Stocks and mutual funds you hold" />
        <PortfolioSection onValues={() => {}} />
      </div>

      <div id="wealth-target-mix" className="scroll-mt-anchor">
        <TargetMixCard />
      </div>

      <div id="wealth-concentration" className="scroll-mt-anchor">
        <ConcentrationRiskCard />
      </div>

      <div id="wealth-fixed" className="scroll-mt-anchor">
        <SectionHeader title="Fixed Income &amp; Retirement" description="Deposits and provident fund" />
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <FDSection onRefresh={loadSummary} />
          <RDSection onRefresh={loadSummary} />
          <EpfSection onRefresh={loadSummary} />
        </div>
      </div>

      <div id="wealth-other" className="scroll-mt-anchor">
        <SectionHeader title="Other Assets &amp; Liabilities" description="Property, loans and insurance" />
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <OtherAssetsSection onRefresh={loadSummary} />
          <LoanSection onRefresh={loadSummary} />
          <InsuranceSection onRefresh={loadSummary} />
        </div>
      </div>

      <div id="wealth-income" className="scroll-mt-anchor">
        <SectionHeader title="Passive Income" description="Dividends received" />
        <DividendSection />
      </div>

      <div id="wealth-projections" className="scroll-mt-anchor">
        <SectionHeader title="Wealth Projections" description="What your savings could grow into" />
        <WealthCalculator />
      </div>
    </TabWorkspace>
  );
}
