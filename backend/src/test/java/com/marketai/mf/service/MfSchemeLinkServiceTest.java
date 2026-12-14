package com.marketai.mf.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The confidence gate exists so a holding is left "not linked" rather than showing a
 * similarly-named fund's performance as its own.
 */
class MfSchemeLinkServiceTest {

    private MfSchemeLinkService service;

    @BeforeEach
    void setup() {
        service = new MfSchemeLinkService(null, null); // confidence() does no I/O
    }

    @Test
    @DisplayName("Identical names score a perfect match")
    void identicalNames() {
        String n = "SBI Blue Chip Fund - Direct Plan - Growth";
        assertThat(service.confidence(n, n)).isEqualTo(1.0d);
    }

    @Test
    @DisplayName("Punctuation and spacing differences still score a perfect match")
    void punctuationIgnored() {
        double c = service.confidence(
                "HDFC Mid Cap Opportunities Fund - Direct Plan - Growth",
                "HDFC Mid Cap Opportunities Fund-Direct Plan-Growth");
        assertThat(c).isEqualTo(1.0d);
    }

    @Test
    @DisplayName("Direct vs Regular is rejected outright, however similar the rest of the name")
    void directVsRegularRejected() {
        double c = service.confidence(
                "SBI Bluechip Fund - Direct Plan - Growth",
                "SBI Bluechip Fund - Regular Plan - Growth");

        assertThat(c).isZero();
        assertThat(c).isLessThan(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    @Test
    @DisplayName("Growth vs IDCW is rejected outright")
    void growthVsIdcwRejected() {
        assertThat(service.confidence(
                "SBI Bluechip Fund - Direct Plan - Growth",
                "SBI Bluechip Fund - Direct Plan - IDCW")).isZero();

        assertThat(service.confidence(
                "Axis Small Cap Fund Direct Growth",
                "Axis Small Cap Fund Direct Dividend")).isZero();
    }

    @Test
    @DisplayName("A name that omits the plan/option suffix is NOT confidently linkable")
    void missingPlanSuffixIsNotConfident() {
        double c = service.confidence(
                "SBI Blue Chip Fund",
                "SBI Blue Chip Fund - Direct Plan - Growth");

        assertThat(c).isLessThan(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    @Test
    @DisplayName("A single filler word difference stays above the threshold")
    void oneFillerWordStillMatches() {
        double c = service.confidence(
                "SBI Bluechip Fund - Direct Plan - Growth",
                "SBI Bluechip Fund - Direct - Growth");

        assertThat(c).isGreaterThanOrEqualTo(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    @Test
    @DisplayName("Two different funds from the same AMC do not clear the threshold")
    void differentFundsSameAmcRejected() {
        assertThat(service.confidence(
                "HDFC Mid Cap Opportunities Fund - Direct Plan - Growth",
                "HDFC Small Cap Fund - Direct Plan - Growth"))
                .isLessThan(MfSchemeLinkService.MIN_CONFIDENCE);

        assertThat(service.confidence(
                "SBI Bluechip Fund - Direct Plan - Growth",
                "SBI Focused Equity Fund - Direct Plan - Growth"))
                .isLessThan(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    @Test
    @DisplayName("Null names never match")
    void nullsNeverMatch() {
        assertThat(service.confidence(null, "SBI Bluechip Fund")).isZero();
        assertThat(service.confidence("SBI Bluechip Fund", null)).isZero();
    }

    @Test
    @DisplayName("An ISIN links exactly, even when the stored name would fail the name gate")
    void isinLinksWithoutTheNameGate() {
        var amfi = org.mockito.Mockito.mock(com.marketai.amfi.service.AmfiNavService.class);
        var repo = org.mockito.Mockito.mock(com.marketai.portfolio.repository.HoldingRepository.class);
        org.mockito.Mockito.when(amfi.findByIsin("INF179K01XQ0")).thenReturn(com.marketai.amfi.dto.AmfiNavResult.builder()
                .schemeCode("118989").schemeName("HDFC Mid Cap Fund - Growth Option - Direct Plan").build());
        com.marketai.portfolio.entity.Holding h = new com.marketai.portfolio.entity.Holding();
        h.setSymbol("HDFCMIDCAPFUNDDIRECTPLANGROWTH.MF");
        h.setName("HDFC Mid Cap");
        h.setIsin("INF179K01XQ0");

        assertThat(new MfSchemeLinkService(amfi, repo).resolve(h)).isEqualTo("118989");
        assertThat(h.getAmfiSchemeCode()).isEqualTo("118989");
    }

    private static com.marketai.amfi.dto.AmfiNavResult scheme(String code, String name) {
        return com.marketai.amfi.dto.AmfiNavResult.builder().schemeCode(code).schemeName(name).build();
    }

    private MfSchemeLinkService over(List<com.marketai.amfi.dto.AmfiNavResult> schemes) {
        var amfi = org.mockito.Mockito.mock(com.marketai.amfi.service.AmfiNavService.class);
        org.mockito.Mockito.when(amfi.all()).thenReturn(schemes);
        return new MfSchemeLinkService(amfi, org.mockito.Mockito.mock(com.marketai.portfolio.repository.HoldingRepository.class));
    }

    @Test
    @DisplayName("a registrar's fund name picks the scheme with its plan and option out of all of the fund's schemes")
    void picksThePlanAndOption() {
        var svc = over(List.of(
            scheme("119604", "SBI AGGRESSIVE HYBRID FUND - Direct Plan - IDCW"),
            scheme("119609", "SBI AGGRESSIVE HYBRID FUND - Direct Plan - Growth"),
            scheme("100940", "SBI AGGRESSIVE HYBRID FUND - Regular Plan - Growth"),
            scheme("145075", "ICICI Prudential Manufacturing Fund - Direct Plan - Cumulative"),
            scheme("149894", "Axis Nifty Smallcap 50 Index Fund - Direct Plan - Growth Option")));

        assertThat(svc.resolveSchemeCodeByFundName("SBI Aggressive Hybrid Fund - Direct Growth")).contains("119609");
        assertThat(svc.resolveSchemeCodeByFundName("SBI Aggressive Hybrid Fund Dir Growth")).contains("119609");
        assertThat(svc.resolveSchemeCodeByFundName("SBI Aggressive Hybrid Fund - Direct Growth (formerly SBI Magnum Balanced Fund)"))
            .contains("119609");
        assertThat(svc.resolveSchemeCodeByFundName("ICICI Prudential Manufacturing Fund Direct Plan Growth")).contains("145075");
        assertThat(svc.resolveSchemeCodeByFundName("AXIS Nifty Smallcap 50 Index Fund - Dir (G)")).contains("149894");
        // No plan stated: Direct and Regular Growth are both candidates, so neither is taken.
        assertThat(svc.resolveSchemeCodeByFundName("SBI Aggressive Hybrid Fund - Growth")).isEmpty();
    }

    @Test
    @DisplayName("two schemes that read the same are left unlinked rather than guessed between")
    void aTieIsNotGuessed() {
        var svc = over(List.of(
            scheme("119836", "SBI CONSERVATIVE HYBRID FUND - Direct Plan - IDCW"),
            scheme("119837", "SBI CONSERVATIVE HYBRID FUND - Direct Plan - IDCW")));
        assertThat(svc.resolveSchemeCodeByFundName("SBI Conservative Hybrid Fund - Direct Plan - IDCW")).isEmpty();
    }

    @Test
    @DisplayName("a holding's ISIN corrects a scheme code that was linked by name to the wrong plan")
    void isinCorrectsAWrongLink() {
        var amfi = org.mockito.Mockito.mock(com.marketai.amfi.service.AmfiNavService.class);
        var repo = org.mockito.Mockito.mock(com.marketai.portfolio.repository.HoldingRepository.class);
        org.mockito.Mockito.when(amfi.findByIsin("INF109K01AF8")).thenReturn(scheme("101228", "ICICI Prudential Multi Cap Fund - Regular Plan - Growth"));
        com.marketai.portfolio.entity.Holding h = new com.marketai.portfolio.entity.Holding();
        h.setSymbol("ICICIMULTICAP.MF");
        h.setName("ICICI Prudential Multi Cap Fund - Growth");
        h.setIsin("INF109K01AF8");
        h.setAmfiSchemeCode("120599");
        org.mockito.Mockito.when(repo.findLinkedMfHoldingsWithIsin()).thenReturn(List.of(h));

        assertThat(new MfSchemeLinkService(amfi, repo).linkUnlinkedHoldings()).isEqualTo(1);
        assertThat(h.getAmfiSchemeCode()).isEqualTo("101228");
    }

    @Test
    @DisplayName("Plan codes, Fund/Scheme suffixes and 'Mutual Fund' do not stop a match")
    void registrarNoiseIsIgnored() {
        assertThat(service.confidence("HDFC Flexi Cap Fund - Growth Option - Direct Plan (02T)",
                "HDFC Flexi Cap Fund - Direct Plan - Growth Option")).isGreaterThanOrEqualTo(MfSchemeLinkService.MIN_CONFIDENCE);
        assertThat(service.confidence("ICICI Pru Bluechip Scheme - Direct Plan - Growth",
                "ICICI Prudential Bluechip Fund - Direct Plan - Growth")).isGreaterThanOrEqualTo(MfSchemeLinkService.MIN_CONFIDENCE);
        assertThat(service.confidence("SBI Small Cap Fund - Direct Plan - Growth (G)",
                "SBI Small Cap Fund - Direct Plan - Growth")).isGreaterThanOrEqualTo(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    @Test
    @DisplayName("Different word breaks and '&' vs 'and' still match, with the same plan and option")
    void wordBreaksAndConnectives() {
        assertThat(service.confidence("SBI Blue Chip Fund - Direct Plan - Growth",
                "SBI Bluechip Fund - Direct Plan - Growth")).isGreaterThanOrEqualTo(MfSchemeLinkService.MIN_CONFIDENCE);
        assertThat(service.confidence("Nippon India Mid and Small Cap Fund - Direct - Growth",
                "Nippon India Mid & Small Cap Fund - Direct Plan - Growth")).isGreaterThanOrEqualTo(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    @Test
    @DisplayName("The relaxed matching never merges Direct with Regular, Growth with IDCW, or a name with no plan")
    void relaxedMatchingStillRefusesDifferentPlans() {
        assertThat(service.confidence("SBI Bluechip Fund - Direct Plan - Growth",
                "SBI Blue Chip Fund - Regular Plan - Growth")).isZero();
        assertThat(service.confidence("SBI Bluechip Fund - Direct Plan - Growth",
                "SBI Blue Chip Fund - Direct Plan - IDCW")).isZero();
        assertThat(service.confidence("SBI Blue Chip Fund", "SBI Blue Chip Fund - Direct Plan - Growth"))
                .isLessThan(MfSchemeLinkService.MIN_CONFIDENCE);
    }

    private static com.marketai.amfi.dto.AmfiNavResult scheme(String code, String name, String nav) {
        return com.marketai.amfi.dto.AmfiNavResult.builder().schemeCode(code).schemeName(name)
            .nav(new java.math.BigDecimal(nav)).build();
    }

    private MfSchemeLinkService withAmfi(com.marketai.amfi.dto.AmfiNavResult... rows) {
        var amfi = org.mockito.Mockito.mock(com.marketai.amfi.service.AmfiNavService.class);
        org.mockito.Mockito.when(amfi.all()).thenReturn(List.of(rows));
        return new MfSchemeLinkService(amfi, null);
    }

    @Test
    @DisplayName("A name with no plan is settled by the NAV the document prints, when only one plan is near it")
    void statedNavSettlesAnUnnamedPlan() {
        var svc = withAmfi(
            scheme("120591", "ICICI Prudential Small Cap Fund Direct Plan Growth", "101.38"),
            scheme("106823", "ICICI Prudential Small Cap Fund Regular Plan Growth", "89.08"),
            scheme("106822", "ICICI Prudential Small Cap Fund Regular Plan IDCW", "29.86"),
            scheme("106821", "ICICI Prudential Small Cap Fund", "18.65"));

        assertThat(svc.resolveSchemeCodeByFundName("ICICI Prudential Small Cap Fund - Growth")).isEmpty();
        assertThat(svc.resolveSchemeCodeByFundName("ICICI Prudential Small Cap Fund - Growth", new java.math.BigDecimal("89.07")))
            .contains("106823");
        assertThat(svc.resolveSchemeCodeByFundName("ICICI Prudential Small Cap Fund - Growth", new java.math.BigDecimal("101.1")))
            .contains("120591");
    }

    @Test
    @DisplayName("When two plans are both near the stated NAV, nothing is guessed")
    void statedNavNearTwoPlansStaysUnresolved() {
        var svc = withAmfi(
            scheme("1", "Example Growth Fund Direct Plan Growth", "10.02"),
            scheme("2", "Example Growth Fund Regular Plan Growth", "10.00"));

        assertThat(svc.resolveSchemeCodeByFundName("Example Growth Fund - Growth", new java.math.BigDecimal("10.01"))).isEmpty();
    }

    @Test
    @DisplayName("A stated NAV never overrides a plan the name itself states")
    void statedNavDoesNotOverrideAStatedPlan() {
        var svc = withAmfi(scheme("106823", "ICICI Prudential Small Cap Fund Regular Plan Growth", "89.08"));

        assertThat(svc.resolveSchemeCodeByFundName("ICICI Prudential Small Cap Fund - Direct Plan - Growth",
            new java.math.BigDecimal("89.07"))).isEmpty();
    }

    @Test
    @DisplayName("SBI Focused Fund resolves to the Focused Fund scheme of the same plan, never to Focused Equity or the other plan")
    void focusedFundSameWordsOnly() {
        var svc = withAmfi(
            scheme("119727", "SBI Focused Fund - Direct Plan - Growth", "467.90"),
            scheme("100001", "SBI Focused Fund - Regular Plan - Growth", "420.10"),
            scheme("100002", "SBI Focused Equity Fund - Direct Plan - Growth", "300.00"));

        assertThat(svc.resolveSameScheme("SBI Focused Fund - Direct Plan - Growth")).contains("119727");
        assertThat(svc.resolveSameScheme("SBI Focused Fund - Regular Plan - Growth")).contains("100001");
        assertThat(svc.resolveSameScheme("SBI Focused Equity Fund - Direct Plan - Growth")).contains("100002");
        assertThat(withAmfi(scheme("100002", "SBI Focused Equity Fund - Direct Plan - Growth", "300.00"))
            .resolveSameScheme("SBI Focused Fund - Direct Plan - Growth")).as("a near name is never taken for the scheme").isEmpty();
    }
}
