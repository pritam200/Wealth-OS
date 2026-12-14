package com.marketai.learning;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * A failure that keeps repeating for one sender template with one reason: one gap, with a count and a masked
 * sample, instead of a review item per email. Later occurrences are grouped under the first item still waiting
 * and come back when a learned rule or a parser fix settles the gap.
 */
@Entity
@Table(name = "parser_gaps",
       uniqueConstraints = @UniqueConstraint(name = "uk_parser_gap", columnNames = {"user_id", "gap_key"}),
       indexes = @Index(name = "idx_parser_gap_user", columnList = "user_id, status"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ParserGap {

    public enum Status { OPEN, RESOLVED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "gap_key", nullable = false, length = 64)
    private String gapKey;

    @Column(name = "sender_domain", nullable = false, length = 120)
    private String senderDomain;

    @Column(name = "subject_shape", nullable = false, length = 200)
    private String subjectShape;

    @Column(name = "reason_code", nullable = false, length = 60)
    private String reasonCode;

    @Column(length = 500)
    private String sample;

    @Column(name = "open_count", nullable = false)
    private int openCount;

    /** The most recent messages the failure was seen on, comma separated, so they can be read again. */
    @Column(name = "message_ids", length = 2000)
    private String messageIds;

    @Column(name = "representative_item_id")
    private Long representativeItemId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(name = "first_seen", nullable = false)
    private LocalDateTime firstSeen;

    @Column(name = "last_seen", nullable = false)
    private LocalDateTime lastSeen;
}
