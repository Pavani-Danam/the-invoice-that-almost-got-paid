package com.smartdocs.invoice.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public class BatchStatusResponseDto {
    private Long batchId;
    private String batchName;
    private String status;
    private int selectedCount;
    private int uploadedCount;
    private int queuedCount;
    private int processingCount;
    private int textExtractedCount;
    private int fieldsExtractedCount;
    private int processedCount;
    private int needsReviewCount;
    private int noIssuesCount;
    private int failedCount;
    private int remainingCount;
    private Instant createdAt;
    private Instant updatedAt;
    private List<FileUploadResultDto> files = new ArrayList<>();

    public Long getBatchId() { return batchId; }
    public void setBatchId(Long batchId) { this.batchId = batchId; }

    public String getBatchName() { return batchName; }
    public void setBatchName(String batchName) { this.batchName = batchName; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public int getSelectedCount() { return selectedCount; }
    public void setSelectedCount(int selectedCount) { this.selectedCount = selectedCount; }

    public int getUploadedCount() { return uploadedCount; }
    public void setUploadedCount(int uploadedCount) { this.uploadedCount = uploadedCount; }

    public int getQueuedCount() { return queuedCount; }
    public void setQueuedCount(int queuedCount) { this.queuedCount = queuedCount; }

    public int getProcessingCount() { return processingCount; }
    public void setProcessingCount(int processingCount) { this.processingCount = processingCount; }

    public int getTextExtractedCount() { return textExtractedCount; }
    public void setTextExtractedCount(int textExtractedCount) { this.textExtractedCount = textExtractedCount; }

    public int getFieldsExtractedCount() { return fieldsExtractedCount; }
    public void setFieldsExtractedCount(int fieldsExtractedCount) { this.fieldsExtractedCount = fieldsExtractedCount; }

    public int getProcessedCount() { return processedCount; }
    public void setProcessedCount(int processedCount) { this.processedCount = processedCount; }

    public int getNeedsReviewCount() { return needsReviewCount; }
    public void setNeedsReviewCount(int needsReviewCount) { this.needsReviewCount = needsReviewCount; }

    public int getNoIssuesCount() { return noIssuesCount; }
    public void setNoIssuesCount(int noIssuesCount) { this.noIssuesCount = noIssuesCount; }

    public int getFailedCount() { return failedCount; }
    public void setFailedCount(int failedCount) { this.failedCount = failedCount; }

    public int getRemainingCount() { return remainingCount; }
    public void setRemainingCount(int remainingCount) { this.remainingCount = remainingCount; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public List<FileUploadResultDto> getFiles() { return files; }
    public void setFiles(List<FileUploadResultDto> files) { this.files = files; }
}