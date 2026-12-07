package com.smartdocs.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.repository.InvoiceRepository;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class BulkUploadPerformanceRecoveryTest {

    static Path tempUploadDir;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) throws Exception {
        tempUploadDir = Files.createTempDirectory("smartdocs-step17-uploads");
        registry.add("app.storage.upload-dir", () -> tempUploadDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Test
    void testSmallBatchFaultIsolationAndSingleInvoiceRetry() throws Exception {
        long startNs = System.nanoTime();
        Long batchId = createBatch("Step17-Small-11Files");
        String today = LocalDate.now().toString();

        List<MockMultipartFile> files = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            String code = "S17-" + i + "-" + UUID.randomUUID().toString().substring(0, 6);
            byte[] pdf = createSimpleInvoicePdf("Fictional Vendor " + i, "INV-" + code, today, "150.00");
            files.add(new MockMultipartFile("files", "fictional_small_" + i + ".pdf", "application/pdf", pdf));
        }
        MockMultipartFile badFile = new MockMultipartFile(
                "files",
                "fictional_corrupt.pdf",
                "application/pdf",
                "NOT_A_VALID_PDF_STREAM".getBytes(StandardCharsets.UTF_8)
        );
        files.add(badFile);

        JsonNode uploadJson = uploadChunk(batchId, files);
        JsonNode fileNodes = uploadJson.get("files");
        assertEquals(11, fileNodes.size());

        Long failedId = null;
        List<Long> validIds = new ArrayList<>();
        for (JsonNode fn : fileNodes) {
            Long id = fn.get("invoiceId").asLong();
            if ("fictional_corrupt.pdf".equals(fn.get("originalFilename").asText())) {
                failedId = id;
            } else {
                validIds.add(id);
            }
        }
        assertNotNull(failedId);
        assertEquals(10, validIds.size());

        for (Long id : validIds) {
            Invoice inv = waitForTerminal(id, 15000);
            assertEquals("COMPLETED", inv.getProcessingStatus());
            assertEquals("EXTERNAL_NOT_CONNECTED", inv.getPaymentStatus());
        }
        Invoice failedBefore = waitForTerminal(failedId, 15000);
        assertEquals("FAILED", failedBefore.getProcessingStatus());

        // Replace corrupt stored file with valid PDF bytes so single-file retry can succeed
        Path storedPath = tempUploadDir.resolve(failedBefore.getStoredFilename()).normalize();
        Files.createDirectories(storedPath.getParent());
        Files.write(storedPath, createSimpleInvoicePdf("Recovered Vendor", "INV-REC-17", today, "220.00"));

        mockMvc.perform(post("/api/invoices/" + failedId + "/retry"))
                .andExpect(status().isAccepted());

        Invoice failedAfter = waitForTerminal(failedId, 15000);
        assertEquals("COMPLETED", failedAfter.getProcessingStatus());

        double elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
        System.out.println("STEP17_METRIC small_batch_11_files elapsed_sec=" + String.format("%.2f", elapsedSec));
    }

    @Test
    void testMediumBatch60FilesInChunks() throws Exception {
        long startNs = System.nanoTime();
        Long batchId = createBatch("Step17-Medium-60Files");
        String today = LocalDate.now().toString();
        String runTag = UUID.randomUUID().toString().substring(0, 6);

        List<Long> allIds = new ArrayList<>();
        int chunkSize = 25;
        for (int start = 1; start <= 60; start += chunkSize) {
            int end = Math.min(60, start + chunkSize - 1);
            List<MockMultipartFile> chunk = new ArrayList<>();
            for (int i = start; i <= end; i++) {
                byte[] pdf = createSimpleInvoicePdf("Mock Supply Co " + i, "M60-" + runTag + "-" + i, today, "500.00");
                chunk.add(new MockMultipartFile("files", "mock60_" + i + ".pdf", "application/pdf", pdf));
            }
            JsonNode res = uploadChunk(batchId, chunk);
            for (JsonNode fn : res.get("files")) {
                allIds.add(fn.get("invoiceId").asLong());
            }
        }
        assertEquals(60, allIds.size());

        int completed = 0;
        int failed = 0;
        for (Long id : allIds) {
            Invoice inv = waitForTerminal(id, 30000);
            if ("COMPLETED".equals(inv.getProcessingStatus())) completed++;
            else if ("FAILED".equals(inv.getProcessingStatus())) failed++;
        }

        double elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
        System.out.println("STEP17_METRIC medium_batch_60_files total=60 completed=" + completed + " failed=" + failed + " elapsed_sec=" + String.format("%.2f", elapsedSec));
        assertEquals(60, completed + failed);
    }

    @Test
    void testLargeBatch240FilesInChunks() throws Exception {
        long startNs = System.nanoTime();
        Long batchId = createBatch("Step17-Large-240Files");
        String today = LocalDate.now().toString();
        String runTag = UUID.randomUUID().toString().substring(0, 6);

        List<Long> allIds = new ArrayList<>();
        int chunkSize = 25;
        for (int start = 1; start <= 240; start += chunkSize) {
            int end = Math.min(240, start + chunkSize - 1);
            List<MockMultipartFile> chunk = new ArrayList<>();
            for (int i = start; i <= end; i++) {
                byte[] pdf = createSimpleInvoicePdf("Test Corp " + i, "L240-" + runTag + "-" + i, today, "750.00");
                chunk.add(new MockMultipartFile("files", "test240_" + i + ".pdf", "application/pdf", pdf));
            }
            JsonNode res = uploadChunk(batchId, chunk);
            for (JsonNode fn : res.get("files")) {
                allIds.add(fn.get("invoiceId").asLong());
            }
        }
        assertEquals(240, allIds.size());

        int completed = 0;
        int failed = 0;
        int unfinished = 0;
        for (Long id : allIds) {
            Invoice inv = waitForTerminal(id, 60000);
            if ("COMPLETED".equals(inv.getProcessingStatus())) completed++;
            else if ("FAILED".equals(inv.getProcessingStatus())) failed++;
            else unfinished++;
        }

        double elapsedSec = (System.nanoTime() - startNs) / 1_000_000_000.0;
        System.out.println("STEP17_METRIC large_batch_240_files total=240 completed=" + completed + " failed=" + failed + " unfinished=" + unfinished + " elapsed_sec=" + String.format("%.2f", elapsedSec));
        assertEquals(0, unfinished);
        assertEquals(240, completed + failed);
    }

    private JsonNode uploadChunk(Long batchId, List<MockMultipartFile> chunk) throws Exception {
        var builder = multipart("/api/batches/" + batchId + "/files");
        for (MockMultipartFile f : chunk) {
            builder.file(f);
        }
        MvcResult mvcResult = mockMvc.perform(builder)
                .andExpect(status().isAccepted())
                .andReturn();
        return objectMapper.readTree(mvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private Long createBatch(String name) throws Exception {
        MvcResult mvcResult = mockMvc.perform(post("/api/batches")
                        .contentType("application/json")
                        .content("{\"batchName\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(mvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("batchId").asLong();
    }

    private Invoice waitForTerminal(Long invoiceId, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Invoice inv = invoiceRepository.findById(invoiceId).orElseThrow();
            String st = inv.getProcessingStatus();
            if ("COMPLETED".equals(st) || "FAILED".equals(st)) {
                return inv;
            }
            Thread.sleep(100);
        }
        return invoiceRepository.findById(invoiceId).orElseThrow();
    }

    private byte[] createSimpleInvoicePdf(String vendor, String invNum, String dateStr, String total) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(font, 11);
                cs.newLineAtOffset(45, 730);
                cs.showText("Vendor: " + vendor);
                cs.newLineAtOffset(0, -18);
                cs.showText("Invoice Number: " + invNum);
                cs.newLineAtOffset(0, -18);
                cs.showText("Invoice Date: " + dateStr);
                cs.newLineAtOffset(0, -18);
                cs.showText("Currency: USD");
                cs.newLineAtOffset(0, -18);
                cs.showText("Grand Total: USD " + total);
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }
}