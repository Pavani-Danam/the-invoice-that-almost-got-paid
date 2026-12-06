package com.smartdocs.invoice.repository;

import com.smartdocs.invoice.entity.ValidationIssue;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ValidationIssueRepository extends JpaRepository<ValidationIssue, Long> {
    List<ValidationIssue> findByInvoiceIdOrderByIdAsc(Long invoiceId);
    void deleteByInvoiceId(Long invoiceId);
}