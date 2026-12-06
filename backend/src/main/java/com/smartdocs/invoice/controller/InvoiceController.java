package com.smartdocs.invoice.controller;

import com.smartdocs.invoice.dto.BatchStatusResponseDto;
import com.smartdocs.invoice.dto.FileUploadResultDto;
import com.smartdocs.invoice.entity.UploadBatch;
import com.smartdocs.invoice.service.InvoiceUploadService;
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

    public InvoiceController(InvoiceUploadService uploadService) {
        this.uploadService = uploadService;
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

    @PostMapping("/{id}/retry")
    public ResponseEntity retryInvoice(@PathVariable Long id) {
        FileUploadResultDto result = uploadService.retryInvoice(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }
}