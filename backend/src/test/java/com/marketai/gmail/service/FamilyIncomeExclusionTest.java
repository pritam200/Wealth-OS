package com.marketai.gmail.service;

import com.marketai.ai.audit.entity.AiAuditTrail;
import com.marketai.ai.audit.repository.AiAuditTrailRepository;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class FamilyIncomeExclusionTest {

    private static final String AXIS = "Axis Bank Alerts <alerts@axis.bank.in>";

    @Autowired private UserRepository users;
    @Autowired private ExcludedSenderRepository excludedSenders;
    @Autowired private ProcessedEmailRepository processed;
    @Autowired private AiAuditTrailRepository audit;
    @Autowired private EmailFinancialEventRepository events;
    @Autowired private IncomeRepository incomes;
    @Autowired private FamilyIncomeExclusionService service;
    @Autowired private ParsedEmailImporter importer;

    private User user;

    @BeforeEach
    void setup() {
        user = users.save(User.builder()
            .email("fam-" + System.nanoTime() + "@test.local")
            .password("h").name("Pritam Kumar Singh").build());
        excludedSenders.save(ExcludedSender.builder().userId(user.getId())
            .pattern("alerts@axis.bank.in").label("father account").build());
    }

    @Test
    @DisplayName("payouts to the father's and mother's Axis accounts leave income with an audit note; own and unknown credits stay; rerun is a no-op")
    void familyCreditsLeaveIncome() {
        Income rupesh = credit("m-rupesh", AXIS, "243932.01", LocalDate.of(2026, 11, 11),
            "Dear Rupesh Kumar Singh,\nWe wish to inform you that your A/c no. XX3054 has been credited with INR 243932.01 by RTGS/HDFCR");
        Income uma = credit("m-uma", "Bank Alerts <alerts@otherbank.example>", "193606.01", LocalDate.of(2026, 11, 26),
            "Dear Uma Singh,\nYour A/c no. XX6248 has been credited with INR 193606.01 by NEFT/HDFCH");
        Income own = credit("m-own", "HDFC Bank <alerts@hdfcbank.bank.in>", "414.84", LocalDate.of(2026, 11, 28),
            "Dear Pritam Kumar Singh,\nYour A/c XX2548 has been credited with INR 414.84 by MEESHO");
        Income unknown = credit("m-stmt", "HDFC Bank <estatement@hdfcbank.bank.in>", "219859.00", LocalDate.of(2026, 11, 30),
            "30/11/2026 ••••6599 Value Dt 30/11/2026 Ref ••••6599 0.00 2,19,859.00 5,80,799.74");

        List<FamilyIncomeExclusionService.Excluded> done = service.apply(user.getId());
        assertThat(done).extracting(FamilyIncomeExclusionService.Excluded::incomeId)
            .containsExactlyInAnyOrder(rupesh.getId(), uma.getId());
        assertThat(incomes.findById(rupesh.getId())).isEmpty();
        assertThat(incomes.findById(uma.getId())).isEmpty();
        assertThat(incomes.findById(own.getId())).isPresent();
        assertThat(incomes.findById(unknown.getId())).isPresent();

        EmailFinancialEvent rupeshEvent = events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "m-rupesh").get(0);
        assertThat(rupeshEvent.getState()).isEqualTo(EventState.RESOLVED);
        assertThat(rupeshEvent.getReason()).startsWith(FamilyIncomeExclusionService.REASON_PREFIX)
            .contains("excluded").contains("#" + rupesh.getId());
        assertThat(events.findByUserIdAndGmailMessageIdOrderByIdAsc(user.getId(), "m-uma").get(0).getReason())
            .contains("addressed to Uma");

        assertThat(service.apply(user.getId())).isEmpty();
        assertThat(incomes.findById(own.getId())).isPresent();
    }

    @Test
    @DisplayName("re-importing mail from an excluded sender (review approval, re-check) is refused even without its text")
    void importerChecksTheStoredSender() {
        processed.save(ProcessedEmail.builder().userId(user.getId()).gmailMessageId("m-reimport")
            .processedAt(LocalDateTime.now()).type("INCOME").status("IMPORTED").sender(AXIS).build());
        ParsedEmail pe = ParsedEmail.builder().type(ParsedEmail.Type.INCOME).amount(new BigDecimal("27386.77"))
            .tradeDate(LocalDate.of(2026, 11, 18)).paymentMethod("Axis Bank").build();

        assertThat(importer.familyMemberReason(user.getId(), pe, null, "m-reimport")).isPresent();
        assertThat(importer.familyMemberReason(user.getId(), pe, null, "m-unknown")).isEmpty();
    }

    private Income credit(String mid, String sender, String amount, LocalDate date, String body) {
        processed.save(ProcessedEmail.builder().userId(user.getId()).gmailMessageId(mid)
            .processedAt(LocalDateTime.now()).type("INCOME").status("IMPORTED").sender(sender).build());
        audit.save(AiAuditTrail.builder().userId(user.getId()).task("EMAIL_LLM_CLASSIFY").referenceId(mid)
            .prompt("From: " + sender + "\n" + body).status("SUCCESS").build());
        events.save(EmailFinancialEvent.builder()
            .userId(user.getId()).gmailMessageId(mid).eventKey(mid + ":0").itemIndex(0).sourceKind("BODY")
            .eventType("BANK/CREDIT").state(EventState.IMPORTED).eventDate(date).amount(new BigDecimal(amount))
            .account(sender.contains("axis") ? "Axis Bank" : "HDFC Bank").evidence(body)
            .reason("AI-extracted credit").extractionMethod("EMAIL_LLM").build());
        return incomes.save(Income.builder().userId(user.getId()).description("AI-extracted credit: ₹" + amount)
            .amount(new BigDecimal(amount)).source(IncomeSource.OTHER).incomeDate(date).sourceEmailId(mid)
            .note("Auto-imported from email").build());
    }
}
