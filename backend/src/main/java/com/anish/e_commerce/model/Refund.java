package com.anish.e_commerce.model;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Money owed back to a buyer. Saved in the same transaction that closes the order,
 * so a failed call to Razorpay leaves a row to retry instead of a lost refund.
 */
@Entity
@Table(
    name = "refunds",
    indexes = @Index(
        name = "idx_refunds_status_next_attempt",
        columnList = "status, next_attempt_at"
    )
)
@Getter
@Setter
@NoArgsConstructor
public class Refund {

    public enum RefundStatus {
        PENDING,
        DONE,
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Two workers cannot both claim the same attempt.
    @Version
    @Column(nullable = false)
    private long version;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Column(nullable = false, unique = true)
    private String razorpayPaymentId;

    @Column(nullable = false)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RefundStatus status = RefundStatus.PENDING;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private Instant nextAttemptAt;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant completedAt;
}
