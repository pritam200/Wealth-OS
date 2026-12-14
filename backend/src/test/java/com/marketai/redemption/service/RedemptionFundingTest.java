package com.marketai.redemption.service;

import com.marketai.ledger.repository.CashAccountRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.redemption.dto.PurchaseFunding;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.entity.ReinvestmentFundingLink;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.redemption.repository.ReinvestmentFundingLinkRepository;
import com.marketai.technical.service.TechnicalIndicatorService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedemptionFundingTest {

    private static final Long USER = 7L, BUY = 900L;

    @Test
    @DisplayName("a purchase funded by two redemptions traces back to both, with the amount each paid")
    void purchaseFundedByTwoRedemptions() {
        MfRedemptionRepository redemptionRepo = mock(MfRedemptionRepository.class);
        ReinvestmentFundingLinkRepository linkRepo = mock(ReinvestmentFundingLinkRepository.class);
        Map<String, ReinvestmentFundingLink> links = new HashMap<>();
        when(linkRepo.findByRedemptionIdAndTransactionId(anyLong(), anyLong())).thenAnswer(i ->
            Optional.ofNullable(links.get(i.getArgument(0) + ":" + i.getArgument(1))));
        when(linkRepo.save(any(ReinvestmentFundingLink.class))).thenAnswer(i -> {
            ReinvestmentFundingLink l = i.getArgument(0);
            links.put(l.getRedemptionId() + ":" + l.getTransactionId(), l);
            return l;
        });
        when(linkRepo.findByUserIdAndTransactionId(USER, BUY)).thenAnswer(i -> new ArrayList<>(links.values()));

        MfRedemption first = redemption(1L, "HDFC.MF", new BigDecimal("50000"));
        MfRedemption second = redemption(2L, "ICICI.MF", new BigDecimal("30000"));
        when(redemptionRepo.findById(1L)).thenReturn(Optional.of(first));
        when(redemptionRepo.findById(2L)).thenReturn(Optional.of(second));
        when(redemptionRepo.save(any(MfRedemption.class))).thenAnswer(i -> i.getArgument(0));
        when(redemptionRepo.findAllById(anyIterable())).thenReturn(List.of(first, second));

        RedemptionService service = service(redemptionRepo, linkRepo, mock(CashAccountRepository.class));
        service.recordReinvestment(USER, 1L, new BigDecimal("40000"), LocalDate.of(2026, 6, 10), "Parag", null, BUY);
        service.recordReinvestment(USER, 2L, new BigDecimal("20000"), LocalDate.of(2026, 6, 10), "Parag", null, BUY);

        List<PurchaseFunding> sources = service.fundingForPurchase(USER, BUY);
        assertThat(sources).extracting(PurchaseFunding::redemptionId).containsExactlyInAnyOrder(1L, 2L);
        assertThat(sources.stream().map(PurchaseFunding::amount).reduce(BigDecimal.ZERO, BigDecimal::add))
            .isEqualByComparingTo("60000");
        assertThat(sources.stream().filter(s -> s.redemptionId() == 1L).findFirst().orElseThrow().amount())
            .isEqualByComparingTo("40000");
    }

    @Test
    @DisplayName("a payout account that is not on the user's profile is refused before the sale is recorded")
    void payoutAccountMustBelongToUser() {
        CashAccountRepository cash = mock(CashAccountRepository.class);
        when(cash.findByIdAndUser_Id(55L, USER)).thenReturn(Optional.empty());
        RedemptionService service = service(mock(MfRedemptionRepository.class),
            mock(ReinvestmentFundingLinkRepository.class), cash);

        Holding holding = Holding.builder().id(3L).symbol("HDFC.MF").name("HDFC").build();
        assertThatThrownBy(() -> service.recordRedemption(USER, holding, BigDecimal.ONE, BigDecimal.TEN,
                BigDecimal.ONE, LocalDate.of(2026, 6, 1), null, "REDEMPTION", null, 55L))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("payout bank account");
    }

    private static MfRedemption redemption(Long id, String symbol, BigDecimal redeemed) {
        return MfRedemption.builder().id(id).userId(USER).symbol(symbol).fundName(symbol)
            .redeemedAmount(redeemed).reinvestedAmount(BigDecimal.ZERO)
            .redemptionDate(LocalDate.of(2026, 6, 1)).redemptionType("REDEMPTION").status("ACTIVE").build();
    }

    private static RedemptionService service(MfRedemptionRepository redemptionRepo,
                                             ReinvestmentFundingLinkRepository linkRepo, CashAccountRepository cash) {
        return new RedemptionService(redemptionRepo, mock(PortfolioRepository.class), mock(HoldingRepository.class),
            mock(TransactionRepository.class), mock(TechnicalIndicatorService.class), cash, linkRepo);
    }
}
