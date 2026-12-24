package com.marketai.income;

import com.marketai.income.dto.IncomeRequest;
import com.marketai.income.dto.IncomeResponse;
import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.income.service.IncomeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IncomeServiceTest {

    private static final long USER = 3L;
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);

    private IncomeRepository repo;
    private IncomeService service;

    @BeforeEach
    void setUp() {
        repo = mock(IncomeRepository.class);
        service = new IncomeService(repo);
        when(repo.save(any(Income.class))).thenAnswer(inv -> {
            Income i = inv.getArgument(0);
            if (i.getId() == null) i.setId(100L);
            return i;
        });
    }

    private static IncomeRequest request(String description, String amount) {
        IncomeRequest r = new IncomeRequest();
        r.setDescription(description);
        r.setAmount(new BigDecimal(amount));
        r.setSource("Salary");
        r.setIncomeDate(DAY);
        return r;
    }

    private static Income emailed(String payer, String amount) {
        return Income.builder().id(1L).userId(USER).description("NEFT credit").payer(payer)
            .amount(new BigDecimal(amount)).source(IncomeSource.SALARY).incomeDate(DAY).sourceEmailId("msg-1").build();
    }

    @Test
    void handEntryOfACreditAlreadyReadFromEmailReturnsTheExistingRowInsteadOfBookingItTwice() {
        when(repo.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(USER, DAY, DAY))
            .thenReturn(List.of(emailed("ACME TECHNOLOGIES PVT LTD", "150000.00")));

        IncomeResponse r = service.add(USER, request("Acme Technologies", "150000"));

        assertThat(r.isAlreadyRecorded()).isTrue();
        assertThat(r.getId()).isEqualTo(1L);
        verify(repo, never()).save(any());
    }

    @Test
    void confirmedSeparateEntryAndDifferentAmountsAreBooked() {
        when(repo.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(USER, DAY, DAY))
            .thenReturn(List.of(emailed("ACME TECHNOLOGIES PVT LTD", "150000.00")));

        IncomeRequest separate = request("Acme Technologies", "150000");
        separate.setConfirmSeparate(true);
        assertThat(service.add(USER, separate).isAlreadyRecorded()).isFalse();
        assertThat(service.add(USER, request("Acme Technologies", "149999")).isAlreadyRecorded()).isFalse();
    }

    @Test
    void editingACapitalLossKeepsItNegative() {
        Income loss = Income.builder().id(5L).userId(USER).description("Loss on sale")
            .amount(new BigDecimal("-2500")).source(IncomeSource.CAPITAL_GAIN).incomeDate(DAY).build();
        when(repo.findById(5L)).thenReturn(Optional.of(loss));

        IncomeRequest edit = new IncomeRequest();
        edit.setAmount(new BigDecimal("3000"));
        IncomeResponse r = service.update(USER, 5L, edit);

        assertThat(r.getAmount()).isEqualByComparingTo("-3000");
    }

    @Test
    void anotherUsersIncomeIsNeitherEditedNorDeleted() {
        Income theirs = Income.builder().id(6L).userId(99L).amount(BigDecimal.TEN).build();
        when(repo.findById(6L)).thenReturn(Optional.of(theirs));

        service.delete(USER, 6L);

        verify(repo, never()).delete(any());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.update(USER, 6L, new IncomeRequest()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    void monthlySummaryIsZeroForAnEmptyMonthAndKeepsUnmatchedSalesApart() {
        LocalDate from = LocalDate.of(2026, 11, 1), to = LocalDate.of(2026, 11, 30);
        when(repo.sumByUserIdAndDateRange(USER, from, to)).thenReturn(null);
        when(repo.sumBySource(USER, from, to)).thenReturn(List.of(
            new Object[]{IncomeSource.SALARY, new BigDecimal("150000")},
            new Object[]{IncomeSource.UNMATCHED_SALE, new BigDecimal("40000")}));
        when(repo.sumUnmatchedSales(USER, from, to)).thenReturn(new BigDecimal("40000"));

        Map<String, Object> s = service.getMonthlySummary(USER, 2026, 11);

        assertThat((BigDecimal) s.get("total")).isEqualByComparingTo("0");
        @SuppressWarnings("unchecked")
        Map<String, BigDecimal> bySource = (Map<String, BigDecimal>) s.get("bySource");
        assertThat(bySource).containsOnlyKeys("Salary");
        assertThat((BigDecimal) s.get("unmatchedSales")).isEqualByComparingTo("40000");
    }
}
