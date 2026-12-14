package com.marketai.ai.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
public class AiResponse {
    private String summary;
    private List<String> risks;
    private List<String> opportunities;
    private String signal;
    private String rawResponse;
    private LocalDateTime generatedAt;
    /** When the underlying market/portfolio figures were retrieved or computed. */
    private LocalDateTime dataTimestamp;
    /** How this answer was assembled and verified (e.g. grounded context + NumberGuard). */
    private String methodology;
    private List<String> assumptions;
    private List<String> limitations;
    /** The sources the figures were drawn from, named so the user can see what the answer rests on. */
    private List<String> dataSources;
    /** HIGH, MEDIUM or LOW: how far the answer can be relied on given its sources and limitations. */
    private String confidence;
}
