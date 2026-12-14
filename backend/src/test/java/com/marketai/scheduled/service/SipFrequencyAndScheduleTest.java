package com.marketai.scheduled.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.scheduled.dto.RecurringInvestmentRequest;
import com.marketai.scheduled.dto.RecurringInvestmentResponse;
import com.marketai.scheduled.entity.RecurringInvestment;
import com.marketai.scheduled.entity.SipInstallment;
import com.marketai.scheduled.entity.SipMandate;
import com.marketai.scheduled.entity.SipSchedule;
import com.marketai.scheduled.repository.SipInstallmentRepository;
import com.marketai.scheduled.repository.SipMandateRepository;
import com.marketai.scheduled.repository.SipScheduleRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SipFrequencyAndScheduleTest {

    @Autowired private UserRepository userRepo;
    @Autowired private PortfolioRepository portfolioRepo;
    @Autowired private HoldingRepository holdingRepo;
    @Autowired private TransactionRepository txnRepo;
    @Autowired private RecurringInvestmentService recurringService;
    @Autowired private SipMandateRepository mandateRepo;
    @Autowired private SipScheduleRepository scheduleRepo;
    @Autowired private SipInstallmentRepository installmentRepo;

    @Test
    void weeklyAndQuarterlySipsSyncMandateScheduleAndInstallments() {
        User u = userRepo.save(User.builder()
            .email("sip-freq-" + System.nanoTime() + "@test.local")
            .password("hash").name("SIP Tester").build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("MF").build());
        Holding h = holdingRepo.save(Holding.builder()
            .portfolio(p).symbol("WEEKLYFUND.MF").name("Weekly Fund")
            .quantity(new BigDecimal("20")).averageCost(new BigDecimal("100"))
            .build());
        LocalDate start = LocalDate.now().minusWeeks(2);
        txnRepo.save(Transaction.builder()
            .holding(h).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("10")).price(new BigDecimal("100"))
            .transactionDate(start).build());

        RecurringInvestmentRequest req = new RecurringInvestmentRequest();
        req.setType("SIP");
        req.setFrequency("WEEKLY");
        req.setLabel("Weekly Flexi SIP");
        req.setLinkedSymbol("WEEKLYFUND.MF");
        req.setMandateRef("UMRN-HDFC-001");
        req.setAmount(new BigDecimal("1000"));
        req.setStartDate(start);

        RecurringInvestmentResponse resp = recurringService.add(u.getId(), req);
        assertThat(resp.getFrequency()).isEqualTo("WEEKLY");
        assertThat(resp.getNextInstallmentDate()).isNotNull();
        assertThat(resp.getCompletedCount()).isEqualTo(1);
        assertThat(resp.getMissedCount()).isGreaterThanOrEqualTo(1);

        List<SipMandate> mandates = mandateRepo.findByUserIdOrderByCreatedAtDesc(u.getId());
        assertThat(mandates).hasSize(1);
        assertThat(mandates.get(0).getUmrn()).isEqualTo("UMRN-HDFC-001");

        List<SipSchedule> schedules = scheduleRepo.findByUserIdOrderByCreatedAtDesc(u.getId());
        assertThat(schedules).hasSize(1);
        assertThat(schedules.get(0).getFrequency()).isEqualTo(RecurringInvestment.Frequency.WEEKLY);
        assertThat(schedules.get(0).getNextInstallmentDate()).isEqualTo(resp.getNextInstallmentDate());

        List<SipInstallment> installments = installmentRepo.findByScheduleIdOrderByDueDateAsc(schedules.get(0).getId());
        assertThat(installments).isNotEmpty();
        assertThat(installments).anyMatch(i -> i.getStatus() == SipInstallment.Status.EXECUTED);
        assertThat(installments).anyMatch(i -> i.getStatus() == SipInstallment.Status.MISSED);

        // Quarterly next installment date computation
        LocalDate qNext = RecurringInvestmentService.nextDueDate(
            LocalDate.now().minusMonths(4), RecurringInvestment.Frequency.QUARTERLY, LocalDate.now());
        assertThat(qNext).isAfterOrEqualTo(LocalDate.now());
    }
}
