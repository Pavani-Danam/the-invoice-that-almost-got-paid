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

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class InvoiceUploadIntegrationTest {

    static Path tempUploadDir;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) throws Exception {
        tempUploadDir = Files.createTempDirectory("smartdocs-step6-uploads");
        registry.add("app.storage.upload-dir", () -> tempUploadDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Test
    void test1_digitalPdfReadableTextExtracted() throws Exception {
        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of("INVOICE INV-2026-1001", "Vendor: Northstar Office Supply", "Total: USD 1480.00")
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "northstar_1001.pdf", "application/pdf", pdfBytes);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice extracted = waitForTerminalStatus(invoiceId, 5000);
        assertEquals("TEXT_EXTRACTED", extracted.getProcessingStatus());
        assertEquals("PDF_TEXT", extracted.getExtractionSource());
        assertTrue(extracted.getRawExtractedText().contains("[Page 1 of 1 | Source: PDF_TEXT]"));
        assertTrue(extracted.getRawExtractedText().contains("INV-2026-1001"));
        assertTrue(extracted.getRawExtractedText().contains("1480.00"));
        assertEquals("PENDING", extracted.getValidationOutcome());
    }

    @Test
    void test2_scannedInvoiceImageExtractedViaOcr() throws Exception {
        byte[] scanPng = createScannedInvoicePng(List.of(
                "INVOICE NUMBER: SCN-8821",
                "VENDOR: DECCAN LOGISTICS",
                "TOTAL DUE: INR 48200.00"
        ));
        MockMultipartFile pngFile = new MockMultipartFile("file", "scanned_receipt_8821.png", "image/png", scanPng);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pngFile))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice extracted = waitForTerminalStatus(invoiceId, 15000);
        assertEquals("TEXT_EXTRACTED", extracted.getProcessingStatus());
        assertEquals("TESSERACT_OCR", extracted.getExtractionSource());
        assertTrue(extracted.getRawExtractedText().contains("[Page 1 of 1 | Source: TESSERACT_OCR]"));
        assertTrue(extracted.getRawExtractedText().toUpperCase().contains("8821"));
    }

    @Test
    void test3_multiPagePdfPreservesPageOrder() throws Exception {
        byte[] multiPagePdf = createDigitalPdf(List.of(
                List.of("PAGE ONE HEADER", "Invoice MP-500", "Subtotal: 1000.00"),
                List.of("PAGE TWO SUMMARY", "Tax: 180.00", "Grand Total: 1180.00")
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "multipage_mp500.pdf", "application/pdf", multiPagePdf);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice extracted = waitForTerminalStatus(invoiceId, 5000);
        assertEquals("TEXT_EXTRACTED", extracted.getProcessingStatus());
        String text = extracted.getRawExtractedText();
        int page1Idx = text.indexOf("[Page 1 of 2");
        int page2Idx = text.indexOf("[Page 2 of 2");
        assertTrue(page1Idx >= 0 && page2Idx > page1Idx);
        assertTrue(text.contains("PAGE ONE HEADER"));
        assertTrue(text.contains("PAGE TWO SUMMARY"));
    }

    @Test
    void test4_emptyAndCorruptedDocumentsFailCleanly() throws Exception {
        Long batchId = createBatch("Empty-And-Corrupt-Test");

        MockMultipartFile emptyPdf = new MockMultipartFile("files", "empty.pdf", "application/pdf", new byte[0]);
        MockMultipartFile corruptPdf = new MockMultipartFile(
                "files", "corrupt_header.pdf", "application/pdf", "NOT_A_REAL_PDF_BINARY_STREAM".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(emptyPdf).file(corruptPdf))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode files = objectMapper.readTree(res.getResponse().getContentAsString()).get("files");
        Long emptyId = files.get(0).get("invoiceId").asLong();
        Long corruptId = files.get(1).get("invoiceId").asLong();

        Invoice emptyInv = waitForTerminalStatus(emptyId, 5000);
        Invoice corruptInv = waitForTerminalStatus(corruptId, 5000);

        assertEquals("FAILED", emptyInv.getProcessingStatus());
        assertTrue(emptyInv.getErrorMessage().contains("Empty file"));

        assertEquals("FAILED", corruptInv.getProcessingStatus());
        assertTrue(corruptInv.getErrorMessage().contains("corrupted or malformed"));
    }

    @Test
    void test5_unsupportedFileTypeRejected() throws Exception {
        Long batchId = createBatch("Unsupported-Type-Test");
        MockMultipartFile txt = new MockMultipartFile("files", "notes.txt", "text/plain", "random text".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files").file(txt))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode fileNode = objectMapper.readTree(res.getResponse().getContentAsString()).get("files").get(0);
        assertFalse(fileNode.get("accepted").asBoolean());
        assertEquals("FAILED", fileNode.get("processingStatus").asText());
        assertTrue(fileNode.get("message").asText().contains("Unsupported file type"));
    }

    @Test
    void test6_mixedBatchReadableAndUnreadableIsolatesFailures() throws Exception {
        Long batchId = createBatch("Mixed-Readable-Unreadable-Test");

        byte[] validPdfBytes = createDigitalPdf(List.of(List.of("INVOICE OK-777", "Amount: 550.00")));
        MockMultipartFile goodPdf = new MockMultipartFile("files", "good_777.pdf", "application/pdf", validPdfBytes);
        MockMultipartFile corruptPdf = new MockMultipartFile(
                "files", "broken_scan.pdf", "application/pdf", "CORRUPTED_BYTES".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(goodPdf).file(corruptPdf))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode files = objectMapper.readTree(res.getResponse().getContentAsString()).get("files");
        Long goodId = files.get(0).get("invoiceId").asLong();
        Long badId = files.get(1).get("invoiceId").asLong();

        Invoice goodInv = waitForTerminalStatus(goodId, 5000);
        Invoice badInv = waitForTerminalStatus(badId, 5000);

        assertEquals("TEXT_EXTRACTED", goodInv.getProcessingStatus());
        assertTrue(goodInv.getRawExtractedText().contains("OK-777"));
        assertEquals("FAILED", badInv.getProcessingStatus());
    }

    @Test
    void test7_retryFailedStoredInvoiceReRunsExtraction() throws Exception {
        Long batchId = createBatch("Retry-Extraction-Test");
        byte[] validPdfBytes = createDigitalPdf(List.of(List.of("INVOICE RETRY-909", "Total: 909.00")));
        MockMultipartFile pdf = new MockMultipartFile("files", "retry_909.pdf", "application/pdf", validPdfBytes);

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        waitForTerminalStatus(invoiceId, 5000);

        // Simulate transient failure and retry
        Invoice inv = invoiceRepository.findById(invoiceId).orElseThrow();
        inv.setProcessingStatus("FAILED");
        inv.setRawExtractedText(null);
        inv.setErrorMessage("Simulated transient OCR failure");
        invoiceRepository.save(inv);

        mockMvc.perform(post("/api/invoices/" + invoiceId + "/retry"))
                .andExpect(status().isAccepted());

        Invoice afterRetry = waitForTerminalStatus(invoiceId, 5000);
        assertEquals("TEXT_EXTRACTED", afterRetry.getProcessingStatus());
        assertTrue(afterRetry.getRawExtractedText().contains("RETRY-909"));
        assertNull(afterRetry.getErrorMessage());
    }

    private Invoice waitForTerminalStatus(Long invoiceId, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Invoice inv = invoiceRepository.findById(invoiceId).orElseThrow();
            String st = inv.getProcessingStatus();
            if ("TEXT_EXTRACTED".equals(st) || "FAILED".equals(st)) {
                return inv;
            }
            Thread.sleep(100);
        }
        return invoiceRepository.findById(invoiceId).orElseThrow();
    }

    private Long createBatch(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/batches")
                        .contentType("application/json")
                        .content("{\"batchName\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("batchId").asLong();
    }

    private byte[] createDigitalPdf(List pagesLines) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (Object pageLinesObj : pagesLines) {
                List lines = (List) pageLinesObj;
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 14);
                    cs.newLineAtOffset(50, 720);
                    for (Object lineObj : lines) {
                        cs.showText(lineObj.toString());
                        cs.newLineAtOffset(0, -24);
                    }
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private byte[] createScannedInvoicePng(List lines) throws Exception {
        BufferedImage img = new BufferedImage(1000, 420, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 1000, 420);
        g.setColor(Color.BLACK);
        g.setFont(new Font("SansSerif", Font.BOLD, 34));
        int y = 90;
        for (Object lineObj : lines) {
            g.drawString(lineObj.toString(), 60, y);
            y += 75;
        }
        g.dispose();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        }
    }
}