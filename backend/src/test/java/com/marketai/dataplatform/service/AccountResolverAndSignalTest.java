package com.marketai.dataplatform.service;

import com.marketai.dataplatform.domain.AccountType;
import com.marketai.dataplatform.domain.AssetClass;
import com.marketai.dataplatform.domain.FinancialAccount;
import com.marketai.dataplatform.domain.SourceType;
import com.marketai.gmail.parser.ParsedEmail;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class AccountResolverAndSignalTest extends DataPlatformTestSupport {

    @Autowired AccountResolver resolver;

    @Test
    @DisplayName("EmailSignalRecorder does not mask 9+ digit folio or demat clientId so email and CAS resolve to the same account")
    void emailAndCasFolioConvergeToSingleAccount() {
        ParsedEmail pe = new ParsedEmail();
        pe.setType(ParsedEmail.Type.MF_SIP);
        pe.setProvider("HDFC Mutual Fund");
        pe.setFolio("1234567890");
        pe.setIsin(ISIN_A);
        pe.setFundName("HDFC Flexi Cap");
        pe.setUnits(new BigDecimal("50"));
        pe.setNav(new BigDecimal("200"));
        pe.setAmount(new BigDecimal("10000"));
        pe.setTradeDate(java.time.LocalDate.of(2026, 6, 15));
        pe.setSourceDescription("SIP for PAN ABCDE1234F account 998877665544");

        var node = emailRecorder.payload(pe, "msg-1");
        assertThat(node.get("folio").asText()).isEqualTo("1234567890");
        // Free-text PAN and bank account runs inside sourceDescription remain masked.
        assertThat(node.get("sourceDescription").asText())
            .doesNotContain("ABCDE1234F")
            .doesNotContain("998877665544")
            .contains("••••5544");

        assertThat(emailRecorder.record(USER, pe, "msg-1", "fp-1")).isTrue();
        ingest(SourceType.CAS, "cas-import",
            casTxn("CAS-1", "SIP", "2026-06-15", ISIN_A, "HDFC Flexi Cap", "50", "10000", "1234567890"));

        var accounts = accountRepo.findByOwnerUserIdAndInstitutionIgnoreCase(USER, "HDFC Mutual Fund");
        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).getAccountKey()).isEqualTo("HDFC MUTUAL FUND:1234567890");
        assertThat(accounts.get(0).getMaskedNumber()).isEqualTo("••••7890");
    }

    @Test
    @DisplayName("scopeFor bridges legacy masked account keys (INST:••••1234) into the matching unmasked folio account")
    void scopeForBridgesLegacyMaskedAccounts() {
        FinancialAccount legacyMasked = accountRepo.save(FinancialAccount.builder()
            .ownerUserId(USER).accountType(AccountType.MF_FOLIO).institution("HDFC Mutual Fund")
            .accountKey("HDFC MUTUAL FUND:••••7890").maskedNumber("••••7890").displayName("HDFC Mutual Fund ••••7890").build());
        FinancialAccount unmasked = accountRepo.save(FinancialAccount.builder()
            .ownerUserId(USER).accountType(AccountType.MF_FOLIO).institution("HDFC Mutual Fund")
            .accountKey("HDFC MUTUAL FUND:1234567890").maskedNumber("••••7890").displayName("HDFC Mutual Fund ••••7890").build());

        assertThat(resolver.scopeFor(unmasked)).containsExactlyInAnyOrder(unmasked.getId(), legacyMasked.getId());
    }

    private com.marketai.dataplatform.pipeline.RawRecord casTxn(String ref, String type, String date,
                                                                 String isin, String name, String qty, String amt, String folio) {
        return new com.marketai.dataplatform.pipeline.RawRecord(
            com.marketai.dataplatform.domain.RecordKind.TRANSACTION, folio, ref,
            "{\"institution\":\"HDFC Mutual Fund\",\"accountId\":\"" + folio + "\",\"assetClass\":\"MUTUAL_FUND\","
                + "\"date\":\"" + date + "\",\"type\":\"" + type + "\",\"isin\":\"" + isin + "\",\"name\":\"" + name + "\","
                + "\"quantity\":" + qty + ",\"amount\":" + amt + ",\"reference\":\"" + ref + "\"}",
            com.marketai.dataplatform.pipeline.StatementRowNormalizer.SCHEMA);
    }
}
