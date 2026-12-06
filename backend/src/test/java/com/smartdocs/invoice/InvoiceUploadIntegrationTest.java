package com.smartdocs.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.repository.InvoiceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class InvoiceUploadIntegrationTest {

    static Path tempUploadDir;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) throws Exception {
        tempUploadDir = Files.createTempDirectory("smartdocs-test-uploads");
        registry.add("app.storage.upload-dir", () -> tempUploadDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Test
    void test1_validSingleInvoiceUpload() throws Exception {
        MockMultipartFile pdf = new MockMultipartFile(
                "file",
                "fictional_vendor_01.pdf",
                "application/pdf",
                "%PDF-1.4 fictional single invoice content".getBytes(StandardCharsets.UTF_8)
        );

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertNotNull(json.get("batchId"));
        assertEquals(1, json.get("files").size());
        assertTrue(json.get("files").get(0).get("accepted").asBoolean());
        assertEquals("PENDING", json.get("files").get(0).get("validationOutcome").asText());
        assertEquals("EXTERNAL_NOT_CONNECTED", json.get("files").get(0).get("paymentStatus").asText());
    }

    @Test
    void test2_multipleValidFilesInBatch() throws Exception {
        Long batchId = createBatch("Multi-Valid-Test");

        MockMultipartFile file1 = new MockMultipartFile(
                "files", "alpha_supply.pdf", "application/pdf", "%PDF-1.4 invoice A".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile file2 = new MockMultipartFile(
                "files", "beta_services.png", "image/png", new byte[]{1, 2, 3, 4, 5, 6});
        MockMultipartFile file3 = new MockMultipartFile(
                "files", "gamma_receipt.jpg", "image/jpeg", new byte[]{9, 8, 7, 6, 5, 4});

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(file1).file(file2).file(file3))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertEquals(3, json.get("selectedCount").asInt());
        assertEquals(3, json.get("uploadedCount").asInt());
        assertEquals(0, json.get("failedCount").asInt());

        // Poll batch endpoint briefly until background worker finishes staging
        Thread.sleep(300);
        MvcResult pollRes = mockMvc.perform(get("/api/batches/" + batchId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode pollJson = objectMapper.readTree(pollRes.getResponse().getContentAsString());
        assertEquals(3, pollJson.get("storedForExtractionCount").asInt());
        assertEquals(0, pollJson.get("remainingCount").asInt());
    }

    @Test
    void test3_unsupportedFileTypeRejected() throws Exception {
        Long batchId = createBatch("Unsupported-File-Test");

        MockMultipartFile badFile = new MockMultipartFile(
                "files", "malware_or_notes.txt", "text/plain", "not an invoice".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files").file(badFile))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode fileNode = objectMapper.readTree(res.getResponse().getContentAsString()).get("files").get(0);
        assertFalse(fileNode.get("accepted").asBoolean());
        assertEquals("FAILED", fileNode.get("processingStatus").asText());
        assertTrue(fileNode.get("message").asText().contains("Unsupported file type"));
    }

    @Test
    void test4_emptyAndOversizedFilesRejected() throws Exception {
        Long batchId = createBatch("Empty-And-Oversized-Test");

        MockMultipartFile emptyFile = new MockMultipartFile(
                "files", "empty_invoice.pdf", "application/pdf", new byte[0]);
        byte[] elevenMb = new byte[(10 * 1024 * 1024) + 100];
        MockMultipartFile oversizedFile = new MockMultipartFile(
                "files", "huge_scan.pdf", "application/pdf", elevenMb);

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(emptyFile).file(oversizedFile))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode files = objectMapper.readTree(res.getResponse().getContentAsString()).get("files");
        assertEquals("FAILED", files.get(0).get("processingStatus").asText());
        assertTrue(files.get(0).get("message").asText().contains("Empty file"));
        assertEquals("FAILED", files.get(1).get("processingStatus").asText());
        assertTrue(files.get(1).get("message").asText().contains("10 MB"));
    }

    @Test
    void test5_mixedBatchIsolatesFailureAndContinuesValidFiles() throws Exception {
        Long batchId = createBatch("Mixed-Batch-Isolation-Test");

        MockMultipartFile bad = new MockMultipartFile(
                "files", "bad_archive.zip", "application/zip", new byte[]{1, 2, 3});
        MockMultipartFile good = new MockMultipartFile(
                "files", "valid_freight.pdf", "application/pdf", "%PDF-1.4 valid freight".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(bad).file(good))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertEquals(2, json.get("selectedCount").asInt());
        assertEquals(1, json.get("failedCount").asInt());
        assertEquals(1, json.get("uploadedCount").asInt());
        assertFalse(json.get("files").get(0).get("accepted").asBoolean());
        assertTrue(json.get("files").get(1).get("accepted").asBoolean());
    }

    @Test
    void test6_repeatedIdenticalFileInSameBatchPrevented() throws Exception {
        Long batchId = createBatch("Duplicate-Prevention-Test");
        byte[] identicalBytes = "%PDF-1.4 identical invoice bytes".getBytes(StandardCharsets.UTF_8);

        MockMultipartFile first = new MockMultipartFile("files", "inv_copy1.pdf", "application/pdf", identicalBytes);
        MockMultipartFile second = new MockMultipartFile("files", "inv_copy2.pdf", "application/pdf", identicalBytes);

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(first).file(second))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode files = objectMapper.readTree(res.getResponse().getContentAsString()).get("files");
        assertTrue(files.get(0).get("accepted").asBoolean());
        assertFalse(files.get(1).get("accepted").asBoolean());
        assertTrue(files.get(1).get("duplicateInBatch").asBoolean());
        assertEquals(1, invoiceRepository.findByBatchIdOrderByIdAsc(batchId).size());
    }

    @Test
    void test7_retryFailedStoredInvoice() throws Exception {
        Long batchId = createBatch("Retry-Failed-Test");

        MockMultipartFile valid = new MockMultipartFile(
                "files", "retryable_invoice.pdf", "application/pdf", "%PDF-1.4 retry test".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files").file(valid))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Thread.sleep(250);

        // Simulate a transient processing failure on this stored invoice
        Invoice inv = invoiceRepository.findById(invoiceId).orElseThrow();
        inv.setProcessingStatus("FAILED");
        inv.setErrorMessage("Simulated transient worker failure");
        invoiceRepository.save(inv);

        // Trigger retry endpoint
        MvcResult retryRes = mockMvc.perform(post("/api/invoices/" + invoiceId + "/retry"))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode retryJson = objectMapper.readTree(retryRes.getResponse().getContentAsString());
        assertEquals("QUEUED", retryJson.get("processingStatus").asText());

        Thread.sleep(300);
        Invoice afterRetry = invoiceRepository.findById(invoiceId).orElseThrow();
        assertEquals("STORED_FOR_EXTRACTION", afterRetry.getProcessingStatus());
        assertNull(afterRetry.getErrorMessage());
        assertEquals(1, invoiceRepository.findByBatchIdOrderByIdAsc(batchId).size());
    }

    private Long createBatch(String name) throws Exception {
        String body = "{\"batchName\":\"" + name + "\"}";
        MvcResult res = mockMvc.perform(post("/api/batches")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("batchId").asLong();
    }
}