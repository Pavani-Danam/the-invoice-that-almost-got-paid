package com.smartdocs.invoice.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "upload_batches")
public class UploadBatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "batch_name", nullable = false)
    private String batchName;

    @Column(name = "total_files", nullable = false)
    private int totalFiles = 0;

    @Column(name = "uploaded_files", nullable = false)
    private int uploadedFiles = 0;

    @Column(name = "processed_files", nullable = false)
    private int processedFiles = 0;

    @Column(name = "failed_files", nullable = false)
    private int failedFiles = 0;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "IN_PROGRESS";

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getBatchName() { return batchName; }
    public void setBatchName(String batchName) { this.batchName = batchName; }

    public int getTotalFiles() { return totalFiles; }
    public void setTotalFiles(int totalFiles) { this.totalFiles = totalFiles; }

    public int getUploadedFiles() { return uploadedFiles; }
    public void setUploadedFiles(int uploadedFiles) { this.uploadedFiles = uploadedFiles; }

    public int getProcessedFiles() { return processedFiles; }
    public void setProcessedFiles(int processedFiles) { this.processedFiles = processedFiles; }

    public int getFailedFiles() { return failedFiles; }
    public void setFailedFiles(int failedFiles) { this.failedFiles = failedFiles; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}