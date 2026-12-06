package com.smartdocs.invoice.repository;

import com.smartdocs.invoice.entity.ReviewDecision;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ReviewDecisionRepository extends JpaRepository<ReviewDecision, Long> {
    List<ReviewDecision> findByInvoiceIdOrderByIdDesc(Long invoiceId);
}