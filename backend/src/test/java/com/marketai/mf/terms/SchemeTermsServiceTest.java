package com.marketai.mf.terms;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.mf.overlap.SchemePortfolioService;
import com.marketai.ports.FundTerms;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SchemeTermsServiceTest {

    private final Map<String, SchemeTerms> rows = new HashMap<>();
    private SchemeTermsService service;

    @BeforeEach
    void setUp() {
        SchemeTermsRepository repo = mock(SchemeTermsRepository.class);
        when(repo.findByUserIdAndSchemeCode(anyLong(), anyString()))
            .thenAnswer(i -> Optional.ofNullable(rows.get(i.getArgument(1))));
        when(repo.save(any())).thenAnswer(i -> { SchemeTerms t = i.getArgument(0); rows.put(t.getSchemeCode(), t); return t; });
        AmfiNavService amfi = mock(AmfiNavService.class);
        when(amfi.findByCode("119551")).thenReturn(AmfiNavResult.builder().schemeCode("119551")
            .schemeName("Some Dynamic Bond Fund").category("Debt Scheme - Dynamic Bond").build());
        service = new SchemeTermsService(repo, amfi, mock(SchemePortfolioService.class));
    }

    @Test
    void notEnteredIsUnknownNotNone() {
        FundTerms.Terms t = service.terms(1L, "119551", null);
        assertThat(t.amfiCategory()).isEqualTo("Debt Scheme - Dynamic Bond");
        assertThat(t.exitLoad()).isNull();
        assertThat(service.view(1L, "119551").exitLoad()).contains("Not entered");
    }

    @Test
    void savesAScheduleAndReadsItBack() {
        var v = service.save(1L, "119551", new SchemeTermsService.Update(180, new BigDecimal("0.5"), null, "SID dated 1 Apr 2026"));
        assertThat(v.exitLoad()).isEqualTo("0.5% if redeemed within 180 days");
        assertThat(v.taxTreatment()).isEqualTo("SPECIFIED");
        assertThat(v.taxTreatmentEntered()).isFalse();

        FundTerms.ExitLoad load = service.terms(1L, "119551", null).exitLoad();
        assertThat(load.applies(179)).isTrue();
        assertThat(load.applies(180)).isFalse();
    }

    @Test
    void zeroMeansNoExitLoad() {
        service.save(1L, "119551", new SchemeTermsService.Update(0, BigDecimal.ZERO, "OTHER", "KIM"));
        FundTerms.Terms t = service.terms(1L, "119551", null);
        assertThat(t.exitLoad().none()).isTrue();
        assertThat(t.taxTreatment()).isEqualTo("OTHER");
    }

    @Test
    void rejectsIncompleteOrImplausibleInput() {
        assertThatThrownBy(() -> service.save(1L, "119551", new SchemeTermsService.Update(365, null, null, "SID")))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.save(1L, "119551", new SchemeTermsService.Update(365, new BigDecimal("25"), null, "SID")))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.save(1L, "119551", new SchemeTermsService.Update(365, BigDecimal.ONE, null, " ")))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.save(1L, "119551", new SchemeTermsService.Update(null, null, "UNKNOWN", "SID")))
            .isInstanceOf(ResponseStatusException.class);
    }
}
