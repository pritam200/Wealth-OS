package com.marketai.card.rewards.service;

import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.spi.TransferPartnerView;

import java.util.Map;

/** All reward data after every provider has been merged. */
public record RewardCatalog(Map<String, RewardProgramView> programs, Map<String, TransferPartnerView> partners) {
}
