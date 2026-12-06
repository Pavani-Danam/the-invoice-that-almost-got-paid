package com.smartdocs.invoice.service;

import com.smartdocs.invoice.dto.BatchStatusResponseDto;
import com.smartdocs.invoice.dto.FileUploadResultDto;
import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.entity.UploadBatch;
import com.smartdocs.invoice.repository.InvoiceRepository;
import com.smartdocs.invoice.repository.UploadBatchRepository;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class InvoiceUploadService {

    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L; // 10 MB
    public static final int MAX_FILES_PER_BATCH = 300;
    private static final Set ALLOWED_EXTENSIONS = Set.of("pdf", "png", "jpg", "jpeg");
    private static final Set ALLOWED_MIME_TYPES = Set.of(
            "application/pdf",
            "image/png",
            "image/jpeg",
            "image/jpg"
    );

    private final UploadBatchRepository batchRepository;
    private final InvoiceRepository invoiceRepository;
    private final TransactionTemplate transactionTemplate;
    private final Path uploadRootDir;
    private final ExecutorService workerPool;

    public InvoiceUploadService(
            UploadBatchRepository batchRepository,
            InvoiceRepository invoiceRepository,
            TransactionTemplate transactionTemplate,
            @Value("${app.storage.upload-dir:uploads}") String uploadDir
    ) {
        this.batchRepository = batchRepository;
        this.invoiceRepository = invoiceRepository;
        this.transactionTemplate = transactionTemplate;
        this.uploadRootDir = Paths.get(uploadDir).toAbsolutePath().normalize();
        this.workerPool = Executors.newFixedThreadPool(4);
    }

    @PreDestroy
    public void shutdownWorkerPool() {
        workerPool.shutdown();
    }

    public UploadBatch createBatch(String batchName) {
        UploadBatch batch = new UploadBatch();
        String safeName = (batchName == null || batchName.isBlank())
                ? "Batch-" + Instant.now().toString()
                : batchName.trim();
        if (safeName.length() > 250) {
            safeName = safeName.substring(0, 250);
        }
        batch.setBatchName(safeName);
        batch.setStatus("OPEN");
        return batchRepository.save(batch);
    }

    public BatchStatusResponseDto uploadFilesToBatch(Long batchId, List files) {
        UploadBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Batch not found: " + batchId));

        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("At least one invoice file must be provided.");
        }

        int existingCount = invoiceRepository.findByBatchIdOrderByIdAsc(batchId).size();
        if (existingCount + files.size() > MAX_FILES_PER_BATCH) {
            throw new IllegalArgumentException("Batch limit exceeded. Maximum " + MAX_FILES_PER_BATCH + " files allowed per batch.");
        }

        List results = new ArrayList();
        List queuedIdsToProcess = new ArrayList();
        Set seenHashesInThisRequest = new HashSet();

        for (Object fileObj : files) { MultipartFile file = (MultipartFile) fileObj;
            FileUploadResultDto itemResult = handleSingleIncomingFile(batch, file, seenHashesInThisRequest, queuedIdsToProcess);
            results.add(itemResult);
        }

        refreshBatchCounters(batchId);

        for (Object idObj : queuedIdsToProcess) {
            Long invoiceId = (Long) idObj;
            workerPool.submit(() -> stageQueuedInvoice(invoiceId));
        }

        BatchStatusResponseDto response = getBatchStatus(batchId);
        response.setFiles(results);
        return response;
    }

    private FileUploadResultDto handleSingleIncomingFile(
            UploadBatch batch,
            MultipartFile file,
            Set seenHashesInThisRequest,
            List queuedIdsToProcess
    ) {
        FileUploadResultDto dto = new FileUploadResultDto();
        String safeOriginalName = sanitizeOriginalFilename(file != null ? file.getOriginalFilename() : null);
        dto.setOriginalFilename(safeOriginalName);
        dto.setFileSizeBytes(file != null ? file.getSize() : 0L);

        if (file == null || file.isEmpty() || file.getSize() <= 0) {
            Invoice failed = persistRejectedOrFailedRecord(batch, safeOriginalName, "NONE", 0L,
                    "Empty file (0 bytes). Please upload a valid PDF, PNG, JPG, or JPEG invoice.");
            dto.setInvoiceId(failed.getId());
            dto.setAccepted(false);
            dto.setProcessingStatus(failed.getProcessingStatus());
            dto.setValidationOutcome(failed.getValidationOutcome());
            dto.setReviewStatus(failed.getReviewStatus());
            dto.setPaymentStatus(failed.getPaymentStatus());
            dto.setMessage(failed.getErrorMessage());
            return dto;
        }

        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            Invoice failed = persistRejectedOrFailedRecord(batch, safeOriginalName, "OVERSIZED", file.getSize(),
                    "File exceeds maximum allowed size of 10 MB.");
            dto.setInvoiceId(failed.getId());
            dto.setAccepted(false);
            dto.setProcessingStatus(failed.getProcessingStatus());
            dto.setValidationOutcome(failed.getValidationOutcome());
            dto.setReviewStatus(failed.getReviewStatus());
            dto.setPaymentStatus(failed.getPaymentStatus());
            dto.setMessage(failed.getErrorMessage());
            return dto;
        }

        String ext = extractExtension(safeOriginalName);
        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase(Locale.ROOT) : "";
        boolean validExt = ALLOWED_EXTENSIONS.contains(ext);
        boolean validMime = contentType.isBlank() || ALLOWED_MIME_TYPES.contains(contentType);

        if (!validExt || !validMime) {
            Invoice failed = persistRejectedOrFailedRecord(batch, safeOriginalName, "UNSUPPORTED", file.getSize(),
                    "Unsupported file type. Allowed formats: PDF, PNG, JPG, JPEG.");
            dto.setInvoiceId(failed.getId());
            dto.setAccepted(false);
            dto.setProcessingStatus(failed.getProcessingStatus());
            dto.setValidationOutcome(failed.getValidationOutcome());
            dto.setReviewStatus(failed.getReviewStatus());
            dto.setPaymentStatus(failed.getPaymentStatus());
            dto.setMessage(failed.getErrorMessage());
            return dto;
        }

        String sha256;
        try {
            sha256 = computeSha256(file);
        } catch (IOException ex) {
            Invoice failed = persistRejectedOrFailedRecord(batch, safeOriginalName, "READ_ERROR", file.getSize(),
                    "Uploaded file stream could not be read.");
            dto.setInvoiceId(failed.getId());
            dto.setAccepted(false);
            dto.setProcessingStatus(failed.getProcessingStatus());
            dto.setValidationOutcome(failed.getValidationOutcome());
            dto.setReviewStatus(failed.getReviewStatus());
            dto.setPaymentStatus(failed.getPaymentStatus());
            dto.setMessage(failed.getErrorMessage());
            return dto;
        }

        dto.setFileSha256(sha256);

        // Prevent accidental repeated submission of the identical file within the same batch
        Optional existingSameFile = invoiceRepository.findFirstByBatchIdAndFileSha256(batch.getId(), sha256);
        if (seenHashesInThisRequest.contains(sha256) || existingSameFile.isPresent()) {
            Invoice existing = (Invoice) existingSameFile.orElse(null);
            dto.setInvoiceId(existing != null ? existing.getId() : null);
            dto.setAccepted(false);
            dto.setDuplicateInBatch(true);
            dto.setProcessingStatus(existing != null ? existing.getProcessingStatus() : "SKIPPED_DUPLICATE");
            dto.setValidationOutcome(existing != null ? existing.getValidationOutcome() : "PENDING");
            dto.setReviewStatus(existing != null ? existing.getReviewStatus() : "NOT_REVIEWED");
            dto.setPaymentStatus("EXTERNAL_NOT_CONNECTED");
            dto.setMessage("Duplicate file ignored: identical file content is already in this batch.");
            return dto;
        }

        seenHashesInThisRequest.add(sha256);

        String generatedFilename = UUID.randomUUID().toString() + "." + ext;
        Path batchFolder = uploadRootDir.resolve("batch-" + batch.getId()).normalize();
        if (!batchFolder.startsWith(uploadRootDir)) {
            throw new IllegalArgumentException("Invalid storage path.");
        }
        Path targetFile = batchFolder.resolve(generatedFilename).normalize();
        if (!targetFile.startsWith(batchFolder)) {
            throw new IllegalArgumentException("Invalid generated target path.");
        }

        try {
            Files.createDirectories(batchFolder);
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            Invoice failed = persistRejectedOrFailedRecord(batch, safeOriginalName, sha256, file.getSize(),
                    "Failed to store uploaded file safely on server.");
            dto.setInvoiceId(failed.getId());
            dto.setAccepted(false);
            dto.setProcessingStatus(failed.getProcessingStatus());
            dto.setValidationOutcome(failed.getValidationOutcome());
            dto.setReviewStatus(failed.getReviewStatus());
            dto.setPaymentStatus(failed.getPaymentStatus());
            dto.setMessage(failed.getErrorMessage());
            return dto;
        }

        Invoice invoice = new Invoice();
        invoice.setBatch(batch);
        invoice.setOriginalFilename(safeOriginalName);
        invoice.setStoredFilename("batch-" + batch.getId() + "/" + generatedFilename);
        invoice.setFileSha256(sha256);
        invoice.setFileSizeBytes(file.getSize());
        invoice.setProcessingStatus("QUEUED");
        invoice.setValidationOutcome("PENDING");
        invoice.setReviewStatus("NOT_REVIEWED");
        invoice.setPaymentStatus("EXTERNAL_NOT_CONNECTED");
        Invoice saved = invoiceRepository.save(invoice);

        queuedIdsToProcess.add(saved.getId());

        dto.setInvoiceId(saved.getId());
        dto.setAccepted(true);
        dto.setDuplicateInBatch(false);
        dto.setProcessingStatus(saved.getProcessingStatus());
        dto.setValidationOutcome(saved.getValidationOutcome());
        dto.setReviewStatus(saved.getReviewStatus());
        dto.setPaymentStatus(saved.getPaymentStatus());
        dto.setMessage("File uploaded and queued for processing.");
        return dto;
    }

    private Invoice persistRejectedOrFailedRecord(
            UploadBatch batch,
            String originalFilename,
            String sha256Placeholder,
            long sizeBytes,
            String errorMessage
    ) {
        String paddedHash = String.format("%-64s", sha256Placeholder).replace(' ', '0');
        if (paddedHash.length() > 64) {
            paddedHash = paddedHash.substring(0, 64);
        }
        Invoice failed = new Invoice();
        failed.setBatch(batch);
        failed.setOriginalFilename(originalFilename);
        failed.setStoredFilename("REJECTED_BEFORE_STORAGE");
        failed.setFileSha256(paddedHash);
        failed.setFileSizeBytes(Math.max(sizeBytes, 0L));
        failed.setProcessingStatus("FAILED");
        failed.setValidationOutcome("PENDING");
        failed.setReviewStatus("NOT_REVIEWED");
        failed.setPaymentStatus("EXTERNAL_NOT_CONNECTED");
        failed.setErrorMessage(errorMessage);
        return invoiceRepository.save(failed);
    }

    /**
     * Background worker stage for Step 5:
     * Transitions QUEUED -> PROCESSING -> STORED_FOR_EXTRACTION after verifying the stored file exists and is readable.
     * Does NOT claim extraction or validation completed (those are implemented in Steps 6-8).
     */
    public void stageQueuedInvoice(Long invoiceId) {
        Long batchId = (Long) transactionTemplate.execute(status -> {
            Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
            if (inv == null || !"QUEUED".equals(inv.getProcessingStatus())) {
                return null;
            }
            inv.setProcessingStatus("PROCESSING");
            invoiceRepository.save(inv);
            return inv.getBatch() != null ? inv.getBatch().getId() : null;
        });

        if (batchId == null) {
            return;
        }

        transactionTemplate.executeWithoutResult(status -> {
            Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
            if (inv == null) {
                return;
            }
            try {
                if ("REJECTED_BEFORE_STORAGE".equals(inv.getStoredFilename())) {
                    inv.setProcessingStatus("FAILED");
                    if (inv.getErrorMessage() == null || inv.getErrorMessage().isBlank()) {
                        inv.setErrorMessage("Cannot process file that failed initial upload validation.");
                    }
                } else {
                    Path storedPath = uploadRootDir.resolve(inv.getStoredFilename()).normalize();
                    if (!storedPath.startsWith(uploadRootDir) || !Files.exists(storedPath) || Files.size(storedPath) <= 0) {
                        inv.setProcessingStatus("FAILED");
                        inv.setErrorMessage("Stored file is missing or unreadable on disk.");
                    } else {
                        inv.setProcessingStatus("STORED_FOR_EXTRACTION");
                        inv.setErrorMessage(null);
                    }
                }
            } catch (Exception ex) {
                inv.setProcessingStatus("FAILED");
                inv.setErrorMessage("Unexpected storage verification error.");
            }
            invoiceRepository.save(inv);
        });

        refreshBatchCounters(batchId);
    }

    public FileUploadResultDto retryInvoice(Long invoiceId) {
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        if (!"FAILED".equals(inv.getProcessingStatus())) {
            throw new IllegalStateException("Only invoices with FAILED status can be retried. Current status: " + inv.getProcessingStatus());
        }
        if ("REJECTED_BEFORE_STORAGE".equals(inv.getStoredFilename())) {
            throw new IllegalStateException("File failed initial upload validation (empty, oversized, or unsupported format) and must be re-uploaded.");
        }

        inv.setProcessingStatus("QUEUED");
        inv.setErrorMessage(null);
        Invoice saved = invoiceRepository.save(inv);

        Long batchId = saved.getBatch() != null ? saved.getBatch().getId() : null;
        if (batchId != null) {
            refreshBatchCounters(batchId);
        }

        workerPool.submit(() -> stageQueuedInvoice(saved.getId()));

        FileUploadResultDto dto = new FileUploadResultDto();
        dto.setInvoiceId(saved.getId());
        dto.setOriginalFilename(saved.getOriginalFilename());
        dto.setFileSizeBytes(saved.getFileSizeBytes());
        dto.setFileSha256(saved.getFileSha256());
        dto.setProcessingStatus(saved.getProcessingStatus());
        dto.setValidationOutcome(saved.getValidationOutcome());
        dto.setReviewStatus(saved.getReviewStatus());
        dto.setPaymentStatus(saved.getPaymentStatus());
        dto.setAccepted(true);
        dto.setMessage("Invoice re-queued for processing.");
        return dto;
    }

    public BatchStatusResponseDto getBatchStatus(Long batchId) {
        UploadBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Batch not found: " + batchId));

        List invoices = invoiceRepository.findByBatchIdOrderByIdAsc(batchId);
        int queued = 0;
        int processing = 0;
        int staged = 0;
        int failed = 0;
        List fileDtos = new ArrayList();

        for (Object obj : invoices) {
            Invoice inv = (Invoice) obj;
            String st = inv.getProcessingStatus();
            if ("QUEUED".equals(st)) queued++;
            else if ("PROCESSING".equals(st)) processing++;
            else if ("STORED_FOR_EXTRACTION".equals(st)) staged++;
            else if ("FAILED".equals(st)) failed++;

            FileUploadResultDto f = new FileUploadResultDto();
            f.setInvoiceId(inv.getId());
            f.setOriginalFilename(inv.getOriginalFilename());
            f.setFileSizeBytes(inv.getFileSizeBytes());
            f.setFileSha256(inv.getFileSha256());
            f.setProcessingStatus(inv.getProcessingStatus());
            f.setValidationOutcome(inv.getValidationOutcome());
            f.setReviewStatus(inv.getReviewStatus());
            f.setPaymentStatus(inv.getPaymentStatus());
            f.setAccepted(!"FAILED".equals(st));
            f.setMessage(inv.getErrorMessage() != null ? inv.getErrorMessage() : "Status: " + st);
            fileDtos.add(f);
        }

        int total = invoices.size();
        int remaining = queued + processing;

        BatchStatusResponseDto dto = new BatchStatusResponseDto();
        dto.setBatchId(batch.getId());
        dto.setBatchName(batch.getBatchName());
        dto.setStatus(batch.getStatus());
        dto.setSelectedCount(total);
        dto.setUploadedCount(total - failed);
        dto.setQueuedCount(queued);
        dto.setProcessingCount(processing);
        dto.setStoredForExtractionCount(staged);
        dto.setFailedCount(failed);
        dto.setRemainingCount(remaining);
        dto.setCreatedAt(batch.getCreatedAt());
        dto.setUpdatedAt(batch.getUpdatedAt());
        dto.setFiles(fileDtos);
        return dto;
    }

    public synchronized void refreshBatchCounters(Long batchId) {
        transactionTemplate.executeWithoutResult(status -> {
            UploadBatch batch = batchRepository.findById(batchId).orElse(null);
            if (batch == null) return;

            List invoices = invoiceRepository.findByBatchIdOrderByIdAsc(batchId);
            int total = invoices.size();
            int queued = 0;
            int processing = 0;
            int staged = 0;
            int failed = 0;

            for (Object obj : invoices) {
                Invoice inv = (Invoice) obj;
                String st = inv.getProcessingStatus();
                if ("QUEUED".equals(st)) queued++;
                else if ("PROCESSING".equals(st)) processing++;
                else if ("STORED_FOR_EXTRACTION".equals(st)) staged++;
                else if ("FAILED".equals(st)) failed++;
            }

            batch.setTotalFiles(total);
            batch.setUploadedFiles(total - failed);
            batch.setProcessedFiles(staged);
            batch.setFailedFiles(failed);
            batch.setStatus((queued + processing) == 0 && total > 0 ? "STAGED_FOR_EXTRACTION" : "IN_PROGRESS");
            batchRepository.save(batch);
        });
    }

    private String sanitizeOriginalFilename(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "unnamed_file";
        }
        String baseName = Paths.get(rawName).getFileName().toString();
        String cleaned = baseName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (cleaned.length() > 200) {
            cleaned = cleaned.substring(cleaned.length() - 200);
        }
        return cleaned.isBlank() ? "unnamed_file" : cleaned;
    }

    private String extractExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String computeSha256(MultipartFile file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream is = file.getInputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            byte[] hashBytes = digest.digest();
            StringBuilder sb = new StringBuilder(hashBytes.length * 2);
            for (byte b : hashBytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}