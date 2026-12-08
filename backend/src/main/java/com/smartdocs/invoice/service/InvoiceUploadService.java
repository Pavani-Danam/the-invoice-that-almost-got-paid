package com.smartdocs.invoice.service;

import com.smartdocs.invoice.dto.BatchStatusResponseDto;
import com.smartdocs.invoice.dto.FileUploadResultDto;
import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.entity.ReviewDecision;
import com.smartdocs.invoice.entity.InvoiceLineItem;
import com.smartdocs.invoice.entity.UploadBatch;
import com.smartdocs.invoice.entity.ValidationIssue;
import com.smartdocs.invoice.repository.InvoiceLineItemRepository;
import com.smartdocs.invoice.repository.InvoiceRepository;
import com.smartdocs.invoice.repository.ReviewDecisionRepository;
import com.smartdocs.invoice.repository.UploadBatchRepository;
import com.smartdocs.invoice.repository.ValidationIssueRepository;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class InvoiceUploadService {

    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "png", "jpg", "jpeg");
    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "application/pdf",
            "image/png",
            "image/jpeg",
            "image/jpg"
    );
    private static final Object DUPLICATE_CHECK_LOCK = new Object();

    private final UploadBatchRepository batchRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceLineItemRepository lineItemRepository;
    private final ValidationIssueRepository validationIssueRepository;
    private final ReviewDecisionRepository reviewDecisionRepository;
    private final DocumentTextExtractionService textExtractionService;
    private final StructuredInvoiceExtractionService structuredExtractionService;
    private final InvoiceValidationService validationService;
    private final TransactionTemplate transactionTemplate;
    private final Path uploadRootDir;
    private final ExecutorService workerPool;
    private final Map<Long, Map<String, Object>> extractionNotesByInvoiceId = new ConcurrentHashMap<>();

    public InvoiceUploadService(
            UploadBatchRepository batchRepository,
            InvoiceRepository invoiceRepository,
            InvoiceLineItemRepository lineItemRepository,
            ValidationIssueRepository validationIssueRepository,
            ReviewDecisionRepository reviewDecisionRepository,
            DocumentTextExtractionService textExtractionService,
            StructuredInvoiceExtractionService structuredExtractionService,
            InvoiceValidationService validationService,
            TransactionTemplate transactionTemplate,
            @Value("${app.storage.upload-dir:uploads}") String uploadDir
    ) {
        this.batchRepository = batchRepository;
        this.invoiceRepository = invoiceRepository;
        this.lineItemRepository = lineItemRepository;
        this.validationIssueRepository = validationIssueRepository;
        this.reviewDecisionRepository = reviewDecisionRepository;
        this.textExtractionService = textExtractionService;
        this.structuredExtractionService = structuredExtractionService;
        this.validationService = validationService;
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

    public BatchStatusResponseDto uploadFilesToBatch(Long batchId, List<MultipartFile> files) {
        UploadBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Batch not found: " + batchId));

        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("At least one invoice file must be provided.");
        }

        List<FileUploadResultDto> results = new ArrayList<>();
        List<Long> queuedIdsToProcess = new ArrayList<>();
        Set<String> seenHashesInThisRequest = new HashSet<>();

        synchronized (DUPLICATE_CHECK_LOCK) {
            for (MultipartFile file : files) {
                FileUploadResultDto itemResult = handleSingleIncomingFile(batch, file, seenHashesInThisRequest, queuedIdsToProcess);
                results.add(itemResult);
            }
            refreshBatchCounters(batchId);
        }

        for (Long invoiceId : queuedIdsToProcess) {
            workerPool.submit(() -> processQueuedInvoice(invoiceId));
        }

        BatchStatusResponseDto response = getBatchStatus(batchId);
        response.setFiles(results);
        return response;
    }

    private FileUploadResultDto handleSingleIncomingFile(
            UploadBatch batch,
            MultipartFile file,
            Set<String> seenHashesInThisRequest,
            List<Long> queuedIdsToProcess
    ) {
        FileUploadResultDto dto = new FileUploadResultDto();
        String safeOriginalName = sanitizeOriginalFilename(file != null ? file.getOriginalFilename() : null);
        dto.setOriginalFilename(safeOriginalName);
        dto.setFileSizeBytes(file != null ? file.getSize() : 0L);

        if (file == null || file.isEmpty() || file.getSize() <= 0) {
            Invoice invalidSaved = persistDocumentInDb(batch, safeOriginalName, "EMPTY_FILE", 0L,
                    "INVALID_DOCUMENT", "Invalid document \u2014 this file is not an invoice.");
            return mapInvoiceToResultDto(invalidSaved, true, false, invalidSaved.getErrorMessage());
        }

        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            dto.setAccepted(false);
            dto.setDuplicateInBatch(false);
            dto.setProcessingStatus("FAILED");
            dto.setValidationOutcome("INVALID_DOCUMENT");
            dto.setValidationOutcomeLabel(InvoiceValidationService.toHumanOutcomeLabel("INVALID_DOCUMENT"));
            dto.setReviewStatus("NOT_REVIEWED");
            dto.setPaymentStatus("NOT_PAID");
            dto.setMessage("File exceeds maximum allowed size of 10 MB.");
            return dto;
        }

        String ext = extractExtension(safeOriginalName);
        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase(Locale.ROOT) : "";
        boolean validExt = ALLOWED_EXTENSIONS.contains(ext);
        boolean validMime = contentType.isBlank() || ALLOWED_MIME_TYPES.contains(contentType);

        if (!validExt || !validMime) {
            Invoice invalidSaved = persistDocumentInDb(batch, safeOriginalName, "UNSUPPORTED_TYPE", file.getSize(),
                    "INVALID_DOCUMENT", "Invalid document \u2014 this file is not an invoice.");
            return mapInvoiceToResultDto(invalidSaved, true, false, invalidSaved.getErrorMessage());
        }

        String sha256;
        try {
            sha256 = computeSha256(file);
        } catch (IOException ex) {
            dto.setAccepted(false);
            dto.setDuplicateInBatch(false);
            dto.setProcessingStatus("FAILED");
            dto.setValidationOutcome("INVALID_DOCUMENT");
            dto.setValidationOutcomeLabel(InvoiceValidationService.toHumanOutcomeLabel("INVALID_DOCUMENT"));
            dto.setReviewStatus("NOT_REVIEWED");
            dto.setPaymentStatus("NOT_PAID");
            dto.setMessage("Uploaded file could not be read.");
            return dto;
        }

        dto.setFileSha256(sha256);

        // Reject duplicates so they are never saved into the database
        Invoice existing = transactionTemplate.execute(status -> {
            List<Invoice> matchingHashInvoices = invoiceRepository.findAllByFileSha256OrderByIdAsc(sha256);
            return matchingHashInvoices.isEmpty() ? null : matchingHashInvoices.get(0);
        });

        if (seenHashesInThisRequest.contains(sha256) || existing != null) {
            dto.setInvoiceId(existing != null ? existing.getId() : null);
            dto.setAccepted(false);
            dto.setDuplicateInBatch(true);
            dto.setProcessingStatus("DUPLICATE_REJECTED");
            dto.setExtractionSource(existing != null ? existing.getExtractionSource() : null);
            dto.setExtractedCharacterCount(existing != null && existing.getRawExtractedText() != null ? existing.getRawExtractedText().length() : 0);
            dto.setValidationOutcome(existing != null ? existing.getValidationOutcome() : "DUPLICATE");
            dto.setValidationOutcomeLabel("Duplicate invoice rejected");
            dto.setReviewStatus(existing != null ? existing.getReviewStatus() : "NOT_REVIEWED");
            dto.setPaymentStatus(existing != null ? existing.getPaymentStatus() : "NOT_PAID");
            String origLabel = existing != null
                    ? "Original invoice #" + existing.getId() + " (" + existing.getOriginalFilename() + ")"
                    : "earlier in this upload batch";
            dto.setMessage("Duplicate Invoice Not Accepted: This bill already exists in the database (" + origLabel + ").");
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
            dto.setAccepted(false);
            dto.setDuplicateInBatch(false);
            dto.setProcessingStatus("FAILED");
            dto.setValidationOutcome("INVALID_DOCUMENT");
            dto.setValidationOutcomeLabel(InvoiceValidationService.toHumanOutcomeLabel("INVALID_DOCUMENT"));
            dto.setReviewStatus("NOT_REVIEWED");
            dto.setPaymentStatus("NOT_PAID");
            dto.setMessage("Failed to store uploaded file.");
            return dto;
        }

        Invoice saved = transactionTemplate.execute(status -> {
            List<Invoice> recheck = invoiceRepository.findAllByFileSha256OrderByIdAsc(sha256);
            if (!recheck.isEmpty()) {
                return null;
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
            invoice.setPaymentStatus("NOT_PAID");
            return invoiceRepository.save(invoice);
        });

        if (saved == null) {
            Invoice existingAfterRace = invoiceRepository.findAllByFileSha256OrderByIdAsc(sha256).stream().findFirst().orElse(null);
            dto.setInvoiceId(existingAfterRace != null ? existingAfterRace.getId() : null);
            dto.setAccepted(false);
            dto.setDuplicateInBatch(true);
            dto.setProcessingStatus("DUPLICATE_REJECTED");
            dto.setValidationOutcomeLabel("Duplicate invoice rejected");
            dto.setMessage("Duplicate Invoice Not Accepted: This bill already exists in the database.");
            return dto;
        }

        queuedIdsToProcess.add(saved.getId());
        return mapInvoiceToResultDto(saved, true, false, "File uploaded and queued for extraction and validation.");
    }

    private Invoice persistDocumentInDb(
            UploadBatch batch,
            String originalFilename,
            String sha256Placeholder,
            long sizeBytes,
            String outcome,
            String message
    ) {
        String paddedHash = String.format("%-64s", sha256Placeholder).replace(' ', '0');
        if (paddedHash.length() > 64) {
            paddedHash = paddedHash.substring(0, 64);
        }
        Invoice rec = new Invoice();
        rec.setBatch(batch);
        rec.setOriginalFilename(originalFilename);
        rec.setStoredFilename("STORED_METADATA_ONLY");
        rec.setFileSha256(paddedHash);
        rec.setFileSizeBytes(Math.max(sizeBytes, 0L));
        rec.setProcessingStatus("COMPLETED");
        rec.setValidationOutcome(outcome);
        rec.setReviewStatus("NOT_REVIEWED");
        rec.setPaymentStatus("NOT_PAID");
        rec.setErrorMessage(message);
        return invoiceRepository.save(rec);
    }

    public void processQueuedInvoice(Long invoiceId) {
        Long batchId = null;
        try {
            Map<String, Object> claimInfo = transactionTemplate.execute(status -> {
                Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
                if (inv == null || !"QUEUED".equals(inv.getProcessingStatus())) {
                    return null;
                }
                inv.setProcessingStatus("PROCESSING");
                invoiceRepository.save(inv);

                Map<String, Object> info = new HashMap<>();
                info.put("batchId", inv.getBatch() != null ? inv.getBatch().getId() : null);
                info.put("storedFilename", inv.getStoredFilename());
                info.put("originalFilename", inv.getOriginalFilename());
                return info;
            });

            if (claimInfo == null) {
                return;
            }

            batchId = (Long) claimInfo.get("batchId");
            if (batchId != null) {
                try { refreshBatchCounters(batchId); } catch (Exception ignored) {}
            }

            String storedFilename = (String) claimInfo.get("storedFilename");
            String originalFilename = (String) claimInfo.get("originalFilename");

            DocumentTextExtractionService.ExtractionOutcome textOutcome;
            Path storedPath = uploadRootDir.resolve(storedFilename).normalize();
            if (!storedPath.startsWith(uploadRootDir)) {
                textOutcome = DocumentTextExtractionService.ExtractionOutcome.fail("No readable text found.");
            } else {
                textOutcome = textExtractionService.extractText(storedPath, originalFilename);
            }

            if (!textOutcome.isSuccess()) {
                final Long bId = batchId;
                transactionTemplate.executeWithoutResult(status -> {
                    Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
                    if (inv == null) return;
                    inv.setRawExtractedText("");
                    inv.setExtractionSource(null);
                    inv.setProcessingStatus("COMPLETED");
                    inv.setValidationOutcome("INVALID_DOCUMENT");
                    inv.setErrorMessage("Invalid document \u2014 this file is not an invoice.");
                    invoiceRepository.save(inv);
                });
                if (bId != null) {
                    try { refreshBatchCounters(bId); } catch (Exception ignored) {}
                }
                return;
            }

            StructuredInvoiceExtractionService.StructuredExtractionResult fieldResult =
                    structuredExtractionService.extractFieldsWithImage(textOutcome.getExtractedText(), textOutcome.getExtractionSource(), storedPath);

            @SuppressWarnings("unchecked")
            List<String> uncertainNotes = new ArrayList<String>(fieldResult.getUncertainOrConflictingFields());

            Boolean fieldsSaved = transactionTemplate.execute(status -> {
                Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
                if (inv == null) return false;

                inv.setRawExtractedText(textOutcome.getExtractedText());
                inv.setExtractionSource(fieldResult.getExtractionSource());
                inv.setVendorName(fieldResult.getVendorName());
                inv.setInvoiceNumber(fieldResult.getInvoiceNumber());
                inv.setInvoiceDate(fieldResult.getInvoiceDate());
                inv.setDueDate(fieldResult.getDueDate());
                inv.setCurrency(fieldResult.getCurrency());
                inv.setPoNumber(fieldResult.getPoNumber());
                inv.setBillTo(fieldResult.getBillTo());
                inv.setShipTo(fieldResult.getShipTo());
                inv.setSubtotal(fieldResult.getSubtotal());
                inv.setTaxAmount(fieldResult.getTaxAmount());
                inv.setTaxRate(fieldResult.getTaxRate());
                inv.setDiscountAmount(fieldResult.getDiscountAmount());
                inv.setTotalAmount(fieldResult.getTotalAmount());
                inv.setProcessingStatus("COMPLETED");
                inv.setReviewStatus("NOT_REVIEWED");
                inv.setErrorMessage(null);
                Invoice savedInv = invoiceRepository.save(inv);

                lineItemRepository.deleteByInvoiceId(savedInv.getId());
                for (Object liObj : fieldResult.getLineItems()) {
                    StructuredInvoiceExtractionService.ExtractedLineItem srcItem =
                            (StructuredInvoiceExtractionService.ExtractedLineItem) liObj;
                    InvoiceLineItem entityItem = new InvoiceLineItem();
                    entityItem.setInvoice(savedInv);
                    entityItem.setLineNumber(srcItem.getLineNumber());
                    entityItem.setDescription(srcItem.getDescription());
                    entityItem.setQuantity(srcItem.getQuantity());
                    entityItem.setUnitPrice(srcItem.getUnitPrice());
                    entityItem.setLineAmount(srcItem.getLineAmount());
                    lineItemRepository.save(entityItem);
                }

                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("documentExtractionSource", textOutcome.getExtractionSource());
                meta.put("fieldExtractionSource", fieldResult.getExtractionSource());
                meta.put("statusNote", fieldResult.getStatusNote());
                meta.put("missingFields", fieldResult.getMissingFields());
                meta.put("uncertainOrConflictingFields", uncertainNotes);
                extractionNotesByInvoiceId.put(savedInv.getId(), meta);
                return true;
            });

            if (Boolean.TRUE.equals(fieldsSaved)) {
                try {
                    validationService.validateAndPersist(invoiceId, uncertainNotes);
                } catch (Exception valEx) {
                    transactionTemplate.executeWithoutResult(status -> {
                        Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
                        if (inv != null) {
                            inv.setProcessingStatus("COMPLETED");
                            inv.setValidationOutcome("NEEDS_HUMAN_REVIEW");
                            invoiceRepository.save(inv);
                        }
                    });
                }
            }

            if (batchId != null) {
                try { refreshBatchCounters(batchId); } catch (Exception ignored) {}
            }
        } catch (Throwable ex) {
            ex.printStackTrace();
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
                    if (inv == null) return;
                    inv.setProcessingStatus("COMPLETED");
                    inv.setValidationOutcome("NEEDS_HUMAN_REVIEW");
                    invoiceRepository.save(inv);
                });
            } catch (Exception ignored) {}
            if (batchId != null) {
                try { refreshBatchCounters(batchId); } catch (Exception ignored) {}
            }
        }
    }

    public FileUploadResultDto retryInvoice(Long invoiceId) {
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        if (!"FAILED".equals(inv.getProcessingStatus())) {
            throw new IllegalStateException("Only invoices with FAILED status can be retried. Current status: " + inv.getProcessingStatus());
        }

        inv.setProcessingStatus("QUEUED");
        inv.setValidationOutcome("PENDING");
        inv.setErrorMessage(null);
        inv.setRawExtractedText(null);
        inv.setExtractionSource(null);
        Invoice saved = invoiceRepository.save(inv);

        Long batchId = saved.getBatch() != null ? saved.getBatch().getId() : null;
        if (batchId != null) {
            refreshBatchCounters(batchId);
        }

        workerPool.submit(() -> processQueuedInvoice(saved.getId()));
        return mapInvoiceToResultDto(saved, true, false, "Invoice re-queued for extraction and validation.");
    }

    public Map<String, Object> updateInvoiceFieldsAndRevalidate(Long invoiceId, Map<String, Object> payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Request body is required.");
        }
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        if (payload.containsKey("vendorName")) {
            String v = payload.get("vendorName") != null ? payload.get("vendorName").toString().trim() : null;
            inv.setVendorName(v == null || v.isEmpty() ? null : v);
        }
        if (payload.containsKey("invoiceNumber")) {
            String n = payload.get("invoiceNumber") != null ? payload.get("invoiceNumber").toString().trim() : null;
            inv.setInvoiceNumber(n == null || n.isEmpty() ? null : n);
        }
        if (payload.containsKey("invoiceDate")) {
            String d = payload.get("invoiceDate") != null ? payload.get("invoiceDate").toString().trim() : "";
            inv.setInvoiceDate(d.isEmpty() ? null : LocalDate.parse(d));
        }
        if (payload.containsKey("dueDate")) {
            String dd = payload.get("dueDate") != null ? payload.get("dueDate").toString().trim() : "";
            inv.setDueDate(dd.isEmpty() ? null : LocalDate.parse(dd));
        }
        if (payload.containsKey("currency")) {
            String c = payload.get("currency") != null ? payload.get("currency").toString().trim().toUpperCase() : null;
            inv.setCurrency(c == null || c.isEmpty() ? null : c);
        }
        if (payload.containsKey("poNumber")) {
            String po = payload.get("poNumber") != null ? payload.get("poNumber").toString().trim() : null;
            inv.setPoNumber(po == null || po.isEmpty() ? null : po);
        }

        BigDecimal subtotal = parseNullableDecimal(payload.get("subtotal"), "subtotal");
        BigDecimal taxAmount = parseNullableDecimal(payload.get("taxAmount"), "taxAmount");
        BigDecimal discountAmount = parseNullableDecimal(payload.get("discountAmount"), "discountAmount");
        BigDecimal totalAmount = parseNullableDecimal(payload.get("totalAmount"), "totalAmount");

        List incomingItems = null;
        if (payload.get("lineItems") instanceof List) {
            incomingItems = (List) payload.get("lineItems");
        }

        if (incomingItems != null) {
            lineItemRepository.deleteByInvoiceId(invoiceId);
            BigDecimal computedLineSum = BigDecimal.ZERO;
            boolean anyLineAmount = false;
            int lineIdx = 1;
            for (Object rawObj : incomingItems) {
                if (rawObj == null) continue;
                Map rawItem = (Map) rawObj;
                String desc = rawItem.get("description") != null ? rawItem.get("description").toString().trim() : "";
                BigDecimal qty = parseNullableDecimal(rawItem.get("quantity"), "lineItems[" + lineIdx + "].quantity");
                BigDecimal unitPrice = parseNullableDecimal(rawItem.get("unitPrice"), "lineItems[" + lineIdx + "].unitPrice");
                BigDecimal lineAmount = parseNullableDecimal(rawItem.get("lineAmount"), "lineItems[" + lineIdx + "].lineAmount");

                if (lineAmount == null && qty != null && unitPrice != null) {
                    lineAmount = qty.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
                }

                InvoiceLineItem li = new InvoiceLineItem();
                li.setInvoice(inv);
                li.setLineNumber(lineIdx++);
                li.setDescription(desc.isEmpty() ? null : desc);
                li.setQuantity(qty);
                li.setUnitPrice(unitPrice);
                li.setLineAmount(lineAmount);
                lineItemRepository.save(li);

                if (lineAmount != null) {
                    computedLineSum = computedLineSum.add(lineAmount);
                    anyLineAmount = true;
                }
            }
            if (payload.get("subtotal") == null && anyLineAmount) {
                subtotal = computedLineSum.setScale(2, RoundingMode.HALF_UP);
            }
        }

        if (payload.containsKey("subtotal")) {
            inv.setSubtotal(subtotal);
        } else if (subtotal != null) {
            inv.setSubtotal(subtotal);
        }
        if (payload.containsKey("taxAmount")) {
            inv.setTaxAmount(taxAmount);
        }
        if (payload.containsKey("discountAmount")) {
            inv.setDiscountAmount(discountAmount);
        }

        if (payload.get("totalAmount") == null && inv.getSubtotal() != null) {
            BigDecimal sub = inv.getSubtotal();
            BigDecimal tax = inv.getTaxAmount() != null ? inv.getTaxAmount() : BigDecimal.ZERO;
            BigDecimal disc = inv.getDiscountAmount() != null ? inv.getDiscountAmount() : BigDecimal.ZERO;
            inv.setTotalAmount(sub.add(tax).subtract(disc).setScale(2, RoundingMode.HALF_UP));
        } else if (payload.containsKey("totalAmount")) {
            inv.setTotalAmount(totalAmount);
        }

        inv.setProcessingStatus("COMPLETED");
        invoiceRepository.save(inv);

        validationService.validateAndPersist(invoiceId, List.of());
        if (inv.getBatch() != null) {
            refreshBatchCounters(inv.getBatch().getId());
        }
        return getInvoiceExtractionDetails(invoiceId);
    }

    public Map<String, Object> recordReviewDecision(Long invoiceId, Map<String, Object> payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Review payload is required.");
        }
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        String decision = payload.get("decision") != null ? payload.get("decision").toString().trim().toUpperCase() : "";
        String reviewerName = payload.get("reviewerName") != null ? payload.get("reviewerName").toString().trim() : "";
        String notes = payload.get("notes") != null ? payload.get("notes").toString().trim() : "";

        if (reviewerName.isEmpty()) {
            throw new IllegalArgumentException("Reviewer name is required before recording a review decision.");
        }
        if (!"CLEARED_FOR_HANDOFF".equals(decision) && !"HELD_FOR_REVIEW".equals(decision) && !"REJECTED".equals(decision)) {
            throw new IllegalArgumentException("Unsupported decision: " + decision);
        }
        if (("HELD_FOR_REVIEW".equals(decision) || "REJECTED".equals(decision)) && notes.isEmpty()) {
            throw new IllegalArgumentException("A review note is required when holding or rejecting an invoice.");
        }

        ReviewDecision rd = new ReviewDecision();
        rd.setInvoiceId(invoiceId);
        rd.setDecision(decision);
        rd.setReviewerName(reviewerName);
        rd.setNotes(notes.isEmpty() ? null : notes);
        reviewDecisionRepository.save(rd);

        inv.setReviewStatus(decision);
        invoiceRepository.save(inv);

        return getInvoiceExtractionDetails(invoiceId);
    }

    private BigDecimal parseNullableDecimal(Object raw, String field) {
        if (raw == null) return null;
        String s = raw.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric value for " + field + ": " + s);
        }
    }

    public InvoiceValidationService.ValidationSummary revalidateInvoice(Long invoiceId) {
        Map<String, Object> cachedMeta = extractionNotesByInvoiceId.getOrDefault(invoiceId, Collections.emptyMap());
        @SuppressWarnings("unchecked")
        List<String> uncertainNotes = (List<String>) cachedMeta.getOrDefault("uncertainOrConflictingFields", Collections.emptyList());
        InvoiceValidationService.ValidationSummary summary = validationService.validateAndPersist(invoiceId, uncertainNotes);

        Invoice inv = invoiceRepository.findById(invoiceId).orElse(null);
        if (inv != null && inv.getBatch() != null) {
            refreshBatchCounters(inv.getBatch().getId());
        }
        return summary;
    }

    public Map<String, Object> getInvoiceExtractionDetails(Long invoiceId) {
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));

        List<InvoiceLineItem> items = lineItemRepository.findByInvoiceIdOrderByLineNumberAsc(invoiceId);
        List itemMaps = new ArrayList<>();
        for (InvoiceLineItem li : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", li.getLineNumber());
            m.put("description", li.getDescription());
            m.put("quantity", li.getQuantity());
            m.put("unitPrice", li.getUnitPrice());
            m.put("lineAmount", li.getLineAmount());
            itemMaps.add(m);
        }

        List<ValidationIssue> persistedIssues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        List issueMaps = new ArrayList<>();
        for (ValidationIssue vi : persistedIssues) {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("id", vi.getId());
            im.put("ruleCode", vi.getRuleCode());
            im.put("severity", vi.getSeverity());
            im.put("fieldName", vi.getFieldName());
            im.put("whatWasFound", vi.getWhatWasFound());
            im.put("whyItMatters", vi.getWhyItMatters());
            im.put("humanReviewRequired", true);
            issueMaps.add(im);
        }

        Map<String, Object> cachedMeta = extractionNotesByInvoiceId.getOrDefault(invoiceId, Collections.emptyMap());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("invoiceId", inv.getId());
        body.put("batchId", inv.getBatch() != null ? inv.getBatch().getId() : null);
        body.put("originalFilename", inv.getOriginalFilename());
        body.put("fileSizeBytes", inv.getFileSizeBytes());
        body.put("processingStatus", inv.getProcessingStatus());
        body.put("extractionSource", inv.getExtractionSource());
        body.put("geminiConfigured", structuredExtractionService.isGeminiConfigured());
        body.put("statusNote", cachedMeta.get("statusNote"));
        body.put("validationOutcome", inv.getValidationOutcome());
        body.put("validationOutcomeLabel", InvoiceValidationService.toHumanOutcomeLabel(inv.getValidationOutcome()));
        body.put("reviewStatus", inv.getReviewStatus());
        body.put("paymentStatus", inv.getPaymentStatus());

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("vendorName", inv.getVendorName());
        fields.put("invoiceNumber", inv.getInvoiceNumber());
        fields.put("invoiceDate", inv.getInvoiceDate());
        fields.put("dueDate", inv.getDueDate());
        fields.put("currency", inv.getCurrency());
        fields.put("poNumber", inv.getPoNumber());
        fields.put("billTo", inv.getBillTo());
        fields.put("shipTo", inv.getShipTo());
        fields.put("subtotal", inv.getSubtotal());
        fields.put("taxAmount", inv.getTaxAmount());
        fields.put("taxRate", inv.getTaxRate());
        fields.put("discountAmount", inv.getDiscountAmount());
        fields.put("totalAmount", inv.getTotalAmount());
        body.put("extractedFields", fields);
        body.put("lineItems", itemMaps);
        body.put("validationIssues", issueMaps);
        body.put("missingFields", cachedMeta.getOrDefault("missingFields", Collections.emptyList()));
        body.put("uncertainOrConflictingFields", cachedMeta.getOrDefault("uncertainOrConflictingFields", Collections.emptyList()));
        body.put("rawExtractedText", inv.getRawExtractedText());
        body.put("extractedCharacterCount", inv.getRawExtractedText() != null ? inv.getRawExtractedText().length() : 0);
        body.put("errorMessage", inv.getErrorMessage());
        body.put("createdAt", inv.getCreatedAt());
        body.put("updatedAt", inv.getUpdatedAt());
        return body;
    }

    public List getAllInvoices(Long batchId) {
        List rawList = new ArrayList();
        if (batchId != null) {
            rawList.addAll(invoiceRepository.findByBatchIdOrderByIdAsc(batchId));
        } else {
            rawList.addAll(invoiceRepository.findAll());
            rawList.sort((a, b) -> {
                Long idA = ((Invoice) a).getId();
                Long idB = ((Invoice) b).getId();
                if (idA == null && idB == null) return 0;
                if (idA == null) return 1;
                if (idB == null) return -1;
                return idB.compareTo(idA);
            });
        }

        List result = new ArrayList();
        for (Object obj : rawList) {
            Invoice inv = (Invoice) obj;
            Map row = new LinkedHashMap();
            row.put("invoiceId", inv.getId());
            try {
                row.put("batchId", inv.getBatch() != null ? inv.getBatch().getId() : null);
                row.put("batchName", inv.getBatch() != null ? inv.getBatch().getBatchName() : null);
            } catch (Exception ignored) {
                row.put("batchId", null);
                row.put("batchName", null);
            }
            row.put("originalFilename", inv.getOriginalFilename());
            row.put("fileSizeBytes", inv.getFileSizeBytes());
            row.put("fileSha256", inv.getFileSha256());
            row.put("processingStatus", inv.getProcessingStatus());
            row.put("extractionSource", inv.getExtractionSource());
            row.put("validationOutcome", inv.getValidationOutcome());
            row.put("validationOutcomeLabel", InvoiceValidationService.toHumanOutcomeLabel(inv.getValidationOutcome()));
            row.put("reviewStatus", inv.getReviewStatus());
            row.put("paymentStatus", inv.getPaymentStatus());
            row.put("vendorName", inv.getVendorName());
            row.put("invoiceNumber", inv.getInvoiceNumber());
            row.put("invoiceDate", inv.getInvoiceDate() != null ? inv.getInvoiceDate().toString() : null);
            row.put("dueDate", inv.getDueDate() != null ? inv.getDueDate().toString() : null);
            row.put("currency", inv.getCurrency());
            row.put("poNumber", inv.getPoNumber());
            row.put("subtotal", inv.getSubtotal());
            row.put("taxAmount", inv.getTaxAmount());
            row.put("discountAmount", inv.getDiscountAmount());
            row.put("totalAmount", inv.getTotalAmount());
            row.put("errorMessage", inv.getErrorMessage());
            int issueCount = 0;
            try {
                if (inv.getId() != null) {
                    issueCount = validationIssueRepository.findByInvoiceIdOrderByIdAsc(inv.getId()).size();
                }
            } catch (Exception ignored) {
                issueCount = 0;
            }
            row.put("validationIssueCount", issueCount);
            row.put("createdAt", inv.getCreatedAt() != null ? inv.getCreatedAt().toString() : null);
            row.put("updatedAt", inv.getUpdatedAt() != null ? inv.getUpdatedAt().toString() : null);
            result.add(row);
        }
        return result;
    }

    public BatchStatusResponseDto getBatchStatus(Long batchId) {
        UploadBatch batch = batchRepository.findById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Batch not found: " + batchId));

        List<Invoice> invoices = invoiceRepository.findByBatchIdOrderByIdAsc(batchId);
        int queued = 0;
        int processing = 0;
        int textExtracted = 0;
        int fieldsExtracted = 0;
        int completed = 0;
        int needsReview = 0;
        int noIssues = 0;
        int failed = 0;
        List<FileUploadResultDto> fileDtos = new ArrayList<>();

        for (Invoice inv : invoices) {
            String st = inv.getProcessingStatus();
            if ("QUEUED".equals(st)) queued++;
            else if ("PROCESSING".equals(st)) processing++;
            else if ("TEXT_EXTRACTED".equals(st)) textExtracted++;
            else if ("FIELDS_EXTRACTED".equals(st)) fieldsExtracted++;
            else if ("COMPLETED".equals(st) || "STORED_FOR_EXTRACTION".equals(st)) completed++;
            else if ("FAILED".equals(st)) failed++;

            if ("NEEDS_HUMAN_REVIEW".equals(inv.getValidationOutcome())) needsReview++;
            else if ("NO_ISSUES_DETECTED".equals(inv.getValidationOutcome())) noIssues++;

            String msg = inv.getErrorMessage() != null
                    ? inv.getErrorMessage()
                    : InvoiceValidationService.toHumanOutcomeLabel(inv.getValidationOutcome());
            fileDtos.add(mapInvoiceToResultDto(inv, !"FAILED".equals(st), false, msg));
        }

        int total = invoices.size();
        int remaining = queued + processing + textExtracted + fieldsExtracted;

        BatchStatusResponseDto dto = new BatchStatusResponseDto();
        dto.setBatchId(batch.getId());
        dto.setBatchName(batch.getBatchName());
        dto.setStatus(batch.getStatus());
        dto.setSelectedCount(total);
        dto.setUploadedCount(total - failed);
        dto.setQueuedCount(queued);
        dto.setProcessingCount(processing);
        dto.setTextExtractedCount(textExtracted + fieldsExtracted + completed);
        dto.setFieldsExtractedCount(fieldsExtracted + completed);
        dto.setProcessedCount(completed);
        dto.setNeedsReviewCount(needsReview);
        dto.setNoIssuesCount(noIssues);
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

            List<Invoice> invoices = invoiceRepository.findByBatchIdOrderByIdAsc(batchId);
            int total = invoices.size();
            int inFlight = 0;
            int completed = 0;
            int failed = 0;

            for (Invoice inv : invoices) {
                String st = inv.getProcessingStatus();
                if ("QUEUED".equals(st) || "PROCESSING".equals(st) || "TEXT_EXTRACTED".equals(st) || "FIELDS_EXTRACTED".equals(st)) {
                    inFlight++;
                } else if ("COMPLETED".equals(st) || "STORED_FOR_EXTRACTION".equals(st)) {
                    completed++;
                } else if ("FAILED".equals(st)) {
                    failed++;
                }
            }

            batch.setTotalFiles(total);
            batch.setUploadedFiles(total - failed);
            batch.setProcessedFiles(completed);
            batch.setFailedFiles(failed);
            batch.setStatus(inFlight == 0 && total > 0 ? "COMPLETED" : "IN_PROGRESS");
            batchRepository.save(batch);
        });
    }

    public Map<String, Object> updatePaymentStatus(Long invoiceId, Map<String, Object> payload) {
        if (payload == null || payload.get("paymentStatus") == null) {
            throw new IllegalArgumentException("paymentStatus is required (NOT_PAID or PAID).");
        }
        String raw = payload.get("paymentStatus").toString().trim().toUpperCase(Locale.ROOT);
        if (!"NOT_PAID".equals(raw) && !"PAID".equals(raw)) {
            throw new IllegalArgumentException("Invalid paymentStatus: " + raw + ". Allowed values: NOT_PAID, PAID.");
        }
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));
        inv.setPaymentStatus(raw);
        invoiceRepository.save(inv);
        return getInvoiceExtractionDetails(invoiceId);
    }

    public void deleteInvoice(Long invoiceId) {
        if (invoiceId == null) {
            throw new IllegalArgumentException("Invoice ID is required.");
        }
        Invoice inv = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + invoiceId));
        Long batchId = inv.getBatch() != null ? inv.getBatch().getId() : null;

        transactionTemplate.executeWithoutResult(status -> {
            try {
                lineItemRepository.deleteByInvoiceId(invoiceId);
            } catch (Exception ignored) {
                lineItemRepository.findByInvoiceIdOrderByLineNumberAsc(invoiceId)
                        .forEach(lineItemRepository::delete);
            }
            try {
                validationIssueRepository.deleteByInvoiceId(invoiceId);
            } catch (Exception ignored) {
                validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId)
                        .forEach(validationIssueRepository::delete);
            }
            reviewDecisionRepository.findByInvoiceIdOrderByIdDesc(invoiceId)
                    .forEach(reviewDecisionRepository::delete);
            invoiceRepository.delete(inv);
        });

        extractionNotesByInvoiceId.remove(invoiceId);
        if (batchId != null) {
            refreshBatchCounters(batchId);
        }
    }

    private FileUploadResultDto mapInvoiceToResultDto(Invoice inv, boolean accepted, boolean duplicate, String message) {
        FileUploadResultDto f = new FileUploadResultDto();
        f.setInvoiceId(inv.getId());
        f.setOriginalFilename(inv.getOriginalFilename());
        f.setFileSizeBytes(inv.getFileSizeBytes());
        f.setFileSha256(inv.getFileSha256());
        f.setProcessingStatus(inv.getProcessingStatus());
        f.setExtractionSource(inv.getExtractionSource());
        f.setExtractedCharacterCount(inv.getRawExtractedText() != null ? inv.getRawExtractedText().length() : 0);
        f.setValidationOutcome(inv.getValidationOutcome());
        f.setValidationOutcomeLabel(InvoiceValidationService.toHumanOutcomeLabel(inv.getValidationOutcome()));
        f.setValidationIssueCount(inv.getId() != null ? validationIssueRepository.findByInvoiceIdOrderByIdAsc(inv.getId()).size() : 0);
        f.setReviewStatus(inv.getReviewStatus());
        f.setPaymentStatus(inv.getPaymentStatus());
        f.setAccepted(accepted);
        f.setDuplicateInBatch(duplicate);
        f.setMessage(message);
        return f;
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