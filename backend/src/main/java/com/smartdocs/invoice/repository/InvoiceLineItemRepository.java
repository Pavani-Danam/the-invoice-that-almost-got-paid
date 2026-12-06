package com.smartdocs.invoice.repository;

import com.smartdocs.invoice.entity.InvoiceLineItem;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface InvoiceLineItemRepository extends JpaRepository<InvoiceLineItem, Long> {
    List<InvoiceLineItem> findByInvoiceIdOrderByLineNumberAsc(Long invoiceId);
    void deleteByInvoiceId(Long invoiceId);
}