package com.smartdocs.invoice.dto;

public class FileUploadResultDto {
    private Long invoiceId;
    private String originalFilename;
    private long fileSizeBytes;
    private String fileSha256;
    private String processingStatus;
    private String extractionSource;
    private int extractedCharacterCount;
    private String validationOutcome;
    private String validationOutcomeLabel;
    private int validationIssueCount;
    private String reviewStatus;
    private String paymentStatus;
    private boolean accepted;
    private boolean duplicateInBatch;
    private String message;

    public Long getInvoiceId() { return invoiceId; }
    public void setInvoiceId(Long invoiceId) { this.invoiceId = invoiceId; }

    public String getOriginalFilename() { return originalFilename; }
    public void setOriginalFilename(String originalFilename) { this.originalFilename = originalFilename; }

    public long getFileSizeBytes() { return fileSizeBytes; }
    public void setFileSizeBytes(long fileSizeBytes) { this.fileSizeBytes = fileSizeBytes; }

    public String getFileSha256() { return fileSha256; }
    public void setFileSha256(String fileSha256) { this.fileSha256 = fileSha256; }

    public String getProcessingStatus() { return processingStatus; }
    public void setProcessingStatus(String processingStatus) { this.processingStatus = processingStatus; }

    public String getExtractionSource() { return extractionSource; }
    public void setExtractionSource(String extractionSource) { this.extractionSource = extractionSource; }

    public int getExtractedCharacterCount() { return extractedCharacterCount; }
    public void setExtractedCharacterCount(int extractedCharacterCount) { this.extractedCharacterCount = extractedCharacterCount; }

    public String getValidationOutcome() { return validationOutcome; }
    public void setValidationOutcome(String validationOutcome) { this.validationOutcome = validationOutcome; }

    public String getValidationOutcomeLabel() { return validationOutcomeLabel; }
    public void setValidationOutcomeLabel(String validationOutcomeLabel) { this.validationOutcomeLabel = validationOutcomeLabel; }

    public int getValidationIssueCount() { return validationIssueCount; }
    public void setValidationIssueCount(int validationIssueCount) { this.validationIssueCount = validationIssueCount; }

    public String getReviewStatus() { return reviewStatus; }
    public void setReviewStatus(String reviewStatus) { this.reviewStatus = reviewStatus; }

    public String getPaymentStatus() { return paymentStatus; }
    public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }

    public boolean isAccepted() { return accepted; }
    public void setAccepted(boolean accepted) { this.accepted = accepted; }

    public boolean isDuplicateInBatch() { return duplicateInBatch; }
    public void setDuplicateInBatch(boolean duplicateInBatch) { this.duplicateInBatch = duplicateInBatch; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
}