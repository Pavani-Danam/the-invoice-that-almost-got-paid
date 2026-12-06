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

@RestController
@RequestMapping("/api/invoices")
@CrossOrigin(origins = "http://localhost:5173")
public class InvoiceController {

    private final InvoiceUploadService uploadService;

    public InvoiceController(InvoiceUploadService uploadService) {
        this.uploadService = uploadService;
    }

    /**
     * Convenience single-invoice upload endpoint: automatically creates a batch of 1 and enqueues the file.
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity uploadSingleInvoice(@RequestParam("file") MultipartFile file) {
        UploadBatch batch = uploadService.createBatch("Single-Upload");
        BatchStatusResponseDto response = uploadService.uploadFilesToBatch(batch.getId(), List.of(file));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @PostMapping("/{id}/retry")
    public ResponseEntity retryInvoice(@PathVariable Long id) {
        FileUploadResultDto result = uploadService.retryInvoice(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }
}