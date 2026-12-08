package com.smartdocs.invoice.controller;

import com.smartdocs.invoice.dto.BatchStatusResponseDto;
import com.smartdocs.invoice.entity.UploadBatch;
import com.smartdocs.invoice.service.InvoiceUploadService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/batches")
@CrossOrigin(origins = "${app.cors.allowed-origins}")
public class BatchUploadController {

    private final InvoiceUploadService uploadService;

    public BatchUploadController(InvoiceUploadService uploadService) {
        this.uploadService = uploadService;
    }

    @PostMapping
    public ResponseEntity createBatch(@RequestBody(required = false) Map payload) {
        String batchName = payload != null && payload.get("batchName") != null
                ? payload.get("batchName").toString()
                : null;
        UploadBatch created = uploadService.createBatch(batchName);

        Map body = new LinkedHashMap();
        body.put("batchId", created.getId());
        body.put("batchName", created.getBatchName());
        body.put("status", created.getStatus());
        body.put("createdAt", created.getCreatedAt());
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PostMapping(value = "/{batchId}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity uploadFilesToBatch(
            @PathVariable Long batchId,
            @RequestParam("files") MultipartFile[] files
    ) {
        List fileList = files == null ? List.of() : Arrays.asList(files);
        BatchStatusResponseDto response = uploadService.uploadFilesToBatch(batchId, fileList);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping("/{batchId}")
    public ResponseEntity getBatchStatus(@PathVariable Long batchId) {
        return ResponseEntity.ok(uploadService.getBatchStatus(batchId));
    }
}
