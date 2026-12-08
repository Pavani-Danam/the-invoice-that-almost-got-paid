package com.smartdocs.invoice.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.smartdocs.invoice.entity.Invoice;

public interface InvoiceRepository extends JpaRepository<Invoice, Long> {
    List<Invoice> findAllByOrderByIdDesc();
    List<Invoice> findByBatchIdOrderByIdAsc(Long batchId);
    Optional<Invoice> findFirstByBatchIdAndFileSha256(Long batchId, String fileSha256);
    long countByBatchIdAndProcessingStatus(Long batchId, String processingStatus);
    List<Invoice> findByFileSha256AndIdNotOrderByIdAsc(String fileSha256, Long id);
    List<Invoice> findByInvoiceNumberIgnoreCaseAndIdNotOrderByIdAsc(String invoiceNumber, Long id);

    @Query("SELECT i FROM Invoice i WHERE i.fileSha256 = :sha ORDER BY i.id ASC")
    List<Invoice> findAllByFileSha256OrderByIdAsc(@Param("sha") String sha);
}