package com.smartdocs.invoice.controller;

import com.smartdocs.invoice.dto.BatchStatusResponseDto;
import com.smartdocs.invoice.dto.FileUploadResultDto;
import com.smartdocs.invoice.entity.UploadBatch;
import com.smartdocs.invoice.service.InvoiceUploadService;
import com.smartdocs.invoice.service.InvoiceValidationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/invoices")
@CrossOrigin(origins = "http://localhost:5173")
public class InvoiceController {

    private final InvoiceUploadService uploadService;
    private final InvoiceValidationService validationService;

    public InvoiceController(InvoiceUploadService uploadService, InvoiceValidationService validationService) {
        this.uploadService = uploadService;
        this.validationService = validationService;
    }

    @GetMapping
    public ResponseEntity listInvoices(@RequestParam(value = "batchId", required = false) Long batchId) {
        return ResponseEntity.ok(uploadService.getAllInvoices(batchId));
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<BatchStatusResponseDto> uploadSingleInvoice(@RequestParam("file") MultipartFile file) {
        UploadBatch batch = uploadService.createBatch("Single-Upload");
        BatchStatusResponseDto response = uploadService.uploadFilesToBatch(batch.getId(), List.of(file));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping("/{id}/text")
    public ResponseEntity getExtractedText(@PathVariable Long id) {
        Map<String, Object> details = uploadService.getInvoiceExtractionDetails(id);
        return ResponseEntity.ok(details);
    }

    @GetMapping("/{id}/extracted")
    public ResponseEntity getExtractedStructuredInvoice(@PathVariable Long id) {
        Map<String, Object> details = uploadService.getInvoiceExtractionDetails(id);
        return ResponseEntity.ok(details);
    }

    @GetMapping("/{id}/validation")
    public ResponseEntity<InvoiceValidationService.ValidationSummary> getValidationFindings(@PathVariable Long id) {
        return ResponseEntity.ok(validationService.getValidationSummary(id));
    }

    @PostMapping("/{id}/revalidate")
    public ResponseEntity<InvoiceValidationService.ValidationSummary> revalidateInvoice(@PathVariable Long id) {
        return ResponseEntity.ok(uploadService.revalidateInvoice(id));
    }

    @PostMapping("/{id}/retry")
    public ResponseEntity<FileUploadResultDto> retryInvoice(@PathVariable Long id) {
        FileUploadResultDto result = uploadService.retryInvoice(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }
}