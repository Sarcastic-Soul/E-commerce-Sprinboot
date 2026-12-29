package com.anish.e_commerce.repo;

import com.anish.e_commerce.model.Refund;
import com.anish.e_commerce.model.Refund.RefundStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefundRepo extends JpaRepository<Refund, Long> {
    Optional<Refund> findByRazorpayPaymentId(String razorpayPaymentId);

    List<Refund> findTop50ByStatusAndNextAttemptAtLessThanEqualOrderByNextAttemptAt(
        RefundStatus status,
        Instant now
    );
}
