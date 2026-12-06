package com.smartdocs.invoice.repository;

import com.smartdocs.invoice.entity.UploadBatch;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UploadBatchRepository extends JpaRepository<UploadBatch, Long> {
}