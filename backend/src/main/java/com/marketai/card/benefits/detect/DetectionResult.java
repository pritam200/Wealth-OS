package com.marketai.card.benefits.detect;

import com.marketai.card.benefits.domain.BenefitCategory;
import com.marketai.card.benefits.domain.BenefitChangeType;

import java.util.ArrayList;
import java.util.List;

/** What applying one extraction changed. */
public class DetectionResult {

    /** One change, in words the user can read. */
    public record Event(String productKey, String benefitName, BenefitCategory category, BenefitChangeType type,
                        boolean material, List<String> changedFields, String summary) {}

    public int added;
    public int changed;
    public int removed;
    public int discontinued;
    public final List<Event> events = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    public List<Event> materialEvents() { return events.stream().filter(Event::material).toList(); }
}
