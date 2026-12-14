package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.domain.ChargeSourceType;
import com.marketai.charges.domain.ChargeStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;

/** Builds charge candidates the way the source reader would, for the pure steps. */
final class ChargeTestData {

    private static final AtomicLong IDS = new AtomicLong(1);

    private ChargeTestData() {}

    static ChargeCandidate charge(String institution, String mask, ChargeCategory category, String date, String amount) {
        ChargeCandidate c = new ChargeCandidate();
        c.sourceType = ChargeSourceType.CANONICAL;
        c.sourceId = IDS.getAndIncrement();
        c.institution = institution;
        c.accountMask = mask;
        c.accountLabel = institution + " ••" + mask;
        c.date = LocalDate.parse(date);
        c.amount = new BigDecimal(amount);
        c.category = category;
        c.ruleId = "test";
        c.evidence = "test";
        c.confidence = 0.9;
        c.status = ChargeStatus.DETECTED;
        c.base = c.amount;
        return c;
    }

    static ChargeCandidate gst(String institution, String mask, String date, String amount) {
        ChargeCandidate c = charge(institution, mask, ChargeCategory.GST_ON_CHARGES, date, amount);
        c.gstLine = true;
        return c;
    }
}
