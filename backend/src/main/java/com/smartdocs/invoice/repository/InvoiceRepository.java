package com.smartdocs.invoice.repository;

import com.smartdocs.invoice.entity.Invoice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InvoiceRepository extends JpaRepository<Invoice, Long> {
    List<Invoice> findAllByOrderByIdDesc();
    List<Invoice> findByBatchIdOrderByIdAsc(Long batchId);
    Optional<Invoice> findFirstByBatchIdAndFileSha256(Long batchId, String fileSha256);
    long countByBatchIdAndProcessingStatus(Long batchId, String processingStatus);
    List<Invoice> findByFileSha256AndIdNotOrderByIdAsc(String fileSha256, Long id);
    List<Invoice> findByInvoiceNumberIgnoreCaseAndIdNotOrderByIdAsc(String invoiceNumber, Long id);
}