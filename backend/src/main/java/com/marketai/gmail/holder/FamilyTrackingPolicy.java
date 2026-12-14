package com.marketai.gmail.holder;

import org.springframework.stereotype.Component;

/**
 * Whether the user has chosen to track a family member's statements. Until a choice like that exists,
 * a family member's statement is never unlocked, never tried with a password and never imported.
 * Replace this bean to add the opt-in; every family check in the statement pipeline goes through it.
 */
@Component
public class FamilyTrackingPolicy {

    /** @param holderKey the statement's holder key (see StatementHolderDetector#holderKey) */
    public boolean isTracked(Long userId, String holderKey) {
        return false;
    }
}
