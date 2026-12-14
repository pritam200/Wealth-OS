package com.marketai.learning;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * One reading a person confirmed or corrected: the masked line the figures came from and the extractor JSON
 * it should have produced. At most three per sender template go into the extractor's prompt, and all of them
 * export as regression fixtures. Only masked text is ever stored (account numbers hidden, last four at most).
 */
@Entity
@Table(name = "extraction_examples",
       uniqueConstraints = @UniqueConstraint(name = "uk_extraction_example", columnNames = {"user_id", "example_key"}),
       indexes = @Index(name = "idx_extraction_example_template", columnList = "user_id, sender_domain, subject_shape, status"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ExtractionExample {

    public static final String USER_EDIT = "USER_EDIT";
    public static final String AUTO_RESOLVED = "AUTO_RESOLVED";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "example_key", nullable = false, length = 64)
    private String exampleKey;

    @Column(name = "sender_domain", nullable = false, length = 120)
    private String senderDomain;

    @Column(name = "subject_shape", nullable = false, length = 200)
    private String subjectShape;

    @Column(name = "input_text", nullable = false, columnDefinition = "text")
    private String inputText;

    @Column(name = "expected_json", nullable = false, columnDefinition = "text")
    private String expectedJson;

    @Column(nullable = false, length = 20)
    private String source;

    @Column(name = "source_review_item_id")
    private Long sourceReviewItemId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LearningStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
