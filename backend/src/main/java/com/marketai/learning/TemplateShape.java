package com.marketai.learning;

import com.marketai.ai.review.service.ReviewRuleService;

import java.util.Locale;

/** What identifies "the same kind of email": the sending domain and the shape of the subject. */
public final class TemplateShape {

    private TemplateShape() { }

    /** The domain of the sender's address, lower-cased; empty when there is none. */
    public static String domain(String sender) {
        String address = ReviewRuleService.address(sender);
        int at = address.lastIndexOf('@');
        String d = at >= 0 ? address.substring(at + 1) : address;
        d = d.replaceAll("[^a-z0-9.-]", "");
        return d.length() > 120 ? d.substring(d.length() - 120) : d;
    }

    /** The subject with dates, months and numbers taken out. */
    public static String subject(String subject) {
        String s = ReviewRuleService.shape(subject).toLowerCase(Locale.ROOT);
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
