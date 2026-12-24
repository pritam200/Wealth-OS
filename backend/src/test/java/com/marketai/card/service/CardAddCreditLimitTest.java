package com.marketai.card.service;

import com.marketai.card.dto.CardDtos.CardRequest;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The credit limit given when a card is added must be kept, or utilisation can never be shown. */
class CardAddCreditLimitTest {

    private final CreditCardRepository repo = mock(CreditCardRepository.class);
    private final CardService service = new CardService(repo, mock(RewardLedgerService.class));

    private CreditCard saved(CardRequest req) {
        when(repo.save(any(CreditCard.class))).thenAnswer(i -> i.getArgument(0));
        service.add(7L, req);
        ArgumentCaptor<CreditCard> card = ArgumentCaptor.forClass(CreditCard.class);
        verify(repo).save(card.capture());
        return card.getValue();
    }

    @Test
    void keepsTheLimitForACatalogCard() {
        CardRequest req = new CardRequest();
        req.setCatalogName("SBI Cashback");
        req.setCreditLimit(new BigDecimal("250000"));
        assertThat(saved(req).getCreditLimit()).isEqualByComparingTo("250000");
    }

    @Test
    void keepsTheLimitForACustomCard() {
        CardRequest req = new CardRequest();
        req.setName("My card");
        req.setIssuer("Some Bank");
        req.setCreditLimit(new BigDecimal("90000"));
        assertThat(saved(req).getCreditLimit()).isEqualByComparingTo("90000");
    }
}
