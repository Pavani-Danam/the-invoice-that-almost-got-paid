package com.smartdocs.invoice.controller;

import com.smartdocs.invoice.dto.BatchStatusResponseDto;
import com.smartdocs.invoice.dto.FileUploadResultDto;
import com.smartdocs.invoice.entity.UploadBatch;
import com.smartdocs.invoice.service.InvoiceUploadService;
import com.smartdocs.invoice.service.InvoiceValidationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/invoices")
@CrossOrigin(origins = "${app.cors.allowed-origins}")
public class InvoiceController {

    private final InvoiceUploadService uploadService;
    private final InvoiceValidationService validationService;
    private final String reviewAccessToken;

    public InvoiceController(
            InvoiceUploadService uploadService,
            InvoiceValidationService validationService,
            @Value("${app.review.access-token:}") String reviewAccessToken
    ) {
        this.uploadService = uploadService;
        this.validationService = validationService;
        this.reviewAccessToken = reviewAccessToken == null ? "" : reviewAccessToken.trim();
    }

    private ResponseEntity checkReviewAuth(String providedToken) {
        if (!reviewAccessToken.isEmpty() && !reviewAccessToken.equals(providedToken == null ? "" : providedToken.trim())) {
            Map err = new LinkedHashMap();
            err.put("error", "Unauthorized review action.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(err);
        }
        return null;
    }

    @GetMapping
    public ResponseEntity listInvoices(@RequestParam(value = "batchId", required = false) Long batchId) {
        return ResponseEntity.ok(uploadService.getAllInvoices(batchId));
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity uploadSingleInvoice(@RequestParam("file") MultipartFile file) {
        UploadBatch batch = uploadService.createBatch("Single-Upload");
        BatchStatusResponseDto response = uploadService.uploadFilesToBatch(batch.getId(), List.of(file));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping("/{id}/text")
    public ResponseEntity getExtractedText(@PathVariable Long id) {
        Map details = uploadService.getInvoiceExtractionDetails(id);
        return ResponseEntity.ok(details);
    }

    @GetMapping("/{id}/extracted")
    public ResponseEntity getExtractedStructuredInvoice(@PathVariable Long id) {
        Map details = uploadService.getInvoiceExtractionDetails(id);
        return ResponseEntity.ok(details);
    }

    @PutMapping("/{id}")
    public ResponseEntity updateInvoiceFields(
            @PathVariable Long id,
            @RequestHeader(value = "X-Reviewer-Token", required = false) String token,
            @RequestBody Map payload
    ) {
        ResponseEntity authErr = checkReviewAuth(token);
        if (authErr != null) return authErr;
        try {
            return ResponseEntity.ok(uploadService.updateInvoiceFieldsAndRevalidate(id, payload));
        } catch (IllegalArgumentException ex) {
            Map err = new LinkedHashMap();
            err.put("error", ex.getMessage());
            return ResponseEntity.badRequest().body(err);
        }
    }

    @PostMapping("/{id}/review")
    public ResponseEntity recordReviewDecision(
            @PathVariable Long id,
            @RequestHeader(value = "X-Reviewer-Token", required = false) String token,
            @RequestBody Map payload
    ) {
        ResponseEntity authErr = checkReviewAuth(token);
        if (authErr != null) return authErr;
        try {
            return ResponseEntity.ok(uploadService.recordReviewDecision(id, payload));
        } catch (IllegalArgumentException ex) {
            Map err = new LinkedHashMap();
            err.put("error", ex.getMessage());
            return ResponseEntity.badRequest().body(err);
        }
    }
@PatchMapping("/{id}/payment-status")
public ResponseEntity updatePaymentStatus(
        @PathVariable Long id,
        @RequestHeader(value = "X-Reviewer-Token", required = false) String token,
        @RequestBody Map payload
) {
    ResponseEntity authErr = checkReviewAuth(token);
    if (authErr != null) return authErr;
    try {
        return ResponseEntity.ok(uploadService.updatePaymentStatus(id, payload));
    } catch (IllegalArgumentException ex) {
        Map err = new LinkedHashMap();
        err.put("error", ex.getMessage());
        return ResponseEntity.badRequest().body(err);
    }
}

@DeleteMapping("/{id}")
public ResponseEntity deleteInvoice(
        @PathVariable Long id,
        @RequestHeader(value = "X-Reviewer-Token", required = false) String token
) {
    ResponseEntity authErr = checkReviewAuth(token);
    if (authErr != null) return authErr;
    try {
        uploadService.deleteInvoice(id);
        Map body = new LinkedHashMap();
        body.put("deleted", true);
        body.put("invoiceId", id);
        return ResponseEntity.ok(body);
    } catch (IllegalArgumentException ex) {
        Map err = new LinkedHashMap();
        err.put("error", ex.getMessage());
        return ResponseEntity.status(org.springframework.http.HttpStatus.NOT_FOUND).body(err);
    }
}

    


    @GetMapping("/{id}/validation")
    public ResponseEntity getValidationFindings(@PathVariable Long id) {
        return ResponseEntity.ok(validationService.getValidationSummary(id));
    }

    @PostMapping("/{id}/revalidate")
    public ResponseEntity revalidateInvoice(@PathVariable Long id) {
        return ResponseEntity.ok(uploadService.revalidateInvoice(id));
    }

    @PostMapping("/{id}/retry")
    public ResponseEntity retryInvoice(@PathVariable Long id) {
        FileUploadResultDto result = uploadService.retryInvoice(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }
}
