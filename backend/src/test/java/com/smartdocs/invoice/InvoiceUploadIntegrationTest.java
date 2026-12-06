package com.smartdocs.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.entity.InvoiceLineItem;
import com.smartdocs.invoice.repository.InvoiceLineItemRepository;
import com.smartdocs.invoice.repository.InvoiceRepository;
import com.smartdocs.invoice.service.StructuredInvoiceExtractionService;
import com.sun.net.httpserver.HttpServer;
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
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class InvoiceUploadIntegrationTest {

    static Path tempUploadDir;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) throws Exception {
        tempUploadDir = Files.createTempDirectory("smartdocs-step7-uploads");
        registry.add("app.storage.upload-dir", () -> tempUploadDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Autowired
    private InvoiceLineItemRepository lineItemRepository;

    @Test
    void test1_normalInvoiceWithAllMainFieldsExtracted() throws Exception {
        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Northstar Office Supply Co.",
                        "Invoice Number: NS-2026-8841",
                        "Invoice Date: 2026-11-28",
                        "Due Date: 2026-12-28",
                        "Currency: USD",
                        "PO Number: PO-77410",
                        "Bill To: SmartDocs Accounts Payable, Austin TX",
                        "Ship To: SmartDocs Warehouse 4, Austin TX",
                        "1. Ergonomic Desk Chair | Qty: 4 | Unit Price: 250.00 | Amount: 1000.00",
                        "2. Standing Desk Converter | Qty: 2 | Unit Price: 200.00 | Amount: 400.00",
                        "Subtotal: USD 1400.00",
                        "Tax (10%): USD 140.00",
                        "Discount: USD 60.00",
                        "Grand Total: USD 1480.00"
                )
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "northstar_full_8841.pdf", "application/pdf", pdfBytes);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice saved = waitForTerminalStatus(invoiceId, 6000);
        assertEquals("FIELDS_EXTRACTED", saved.getProcessingStatus());
        assertEquals("PENDING", saved.getValidationOutcome());
        assertEquals("NOT_REVIEWED", saved.getReviewStatus());
        assertEquals("Northstar Office Supply Co.", saved.getVendorName());
        assertEquals("NS-2026-8841", saved.getInvoiceNumber());
        assertEquals(LocalDate.of(2026, 11, 28), saved.getInvoiceDate());
        assertEquals(LocalDate.of(2026, 12, 28), saved.getDueDate());
        assertEquals("USD", saved.getCurrency());
        assertEquals("PO-77410", saved.getPoNumber());
        assertEquals("SmartDocs Accounts Payable, Austin TX", saved.getBillTo());
        assertEquals("SmartDocs Warehouse 4, Austin TX", saved.getShipTo());
        assertEquals(new BigDecimal("1400.00"), saved.getSubtotal());
        assertEquals(new BigDecimal("140.00"), saved.getTaxAmount());
        assertEquals(new BigDecimal("10.000"), saved.getTaxRate());
        assertEquals(new BigDecimal("60.00"), saved.getDiscountAmount());
        assertEquals(new BigDecimal("1480.00"), saved.getTotalAmount());
    }

    @Test
    void test2_invoiceWithMissingFieldsPreservesNullsWithoutInventing() throws Exception {
        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Vanguard Infotech India",
                        "Invoice Date: 2026-11-30",
                        "Total Due: INR 48200.00"
                )
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "vanguard_missing_fields.pdf", "application/pdf", pdfBytes);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice saved = waitForTerminalStatus(invoiceId, 6000);
        assertEquals("FIELDS_EXTRACTED", saved.getProcessingStatus());
        assertEquals("Vanguard Infotech India", saved.getVendorName());
        assertNull(saved.getInvoiceNumber());
        assertNull(saved.getDueDate());
        assertNull(saved.getPoNumber());
        assertEquals("INR", saved.getCurrency());
        assertEquals(new BigDecimal("48200.00"), saved.getTotalAmount());

        MvcResult detailRes = mockMvc.perform(get("/api/invoices/" + invoiceId + "/extracted"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode detailJson = objectMapper.readTree(detailRes.getResponse().getContentAsString());
        assertTrue(detailJson.get("missingFields").toString().contains("invoice_number"));
        assertTrue(detailJson.get("missingFields").toString().contains("po_number"));
    }

    @Test
    void test3_invoiceWithMultipleLineItemsPersistsInOrder() throws Exception {
        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Deccan Cloud Solutions Pvt. Ltd.",
                        "Invoice Number: DCS-26-119",
                        "Invoice Date: 2026-12-02",
                        "Currency: INR",
                        "1. Managed Kubernetes Cluster | Qty: 2 | Unit Price: 25000.00 | Amount: 50000.00",
                        "2. Dedicated NVMe Storage | Qty: 5 | Unit Price: 4000.00 | Amount: 20000.00",
                        "3. Automated Backup Vault | Qty: 1 | Unit Price: 15000.00 | Amount: 15000.00",
                        "Subtotal: INR 85000.00",
                        "Total Due: INR 85000.00"
                )
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "deccan_multiline_119.pdf", "application/pdf", pdfBytes);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice saved = waitForTerminalStatus(invoiceId, 6000);
        assertEquals("FIELDS_EXTRACTED", saved.getProcessingStatus());

        List items = lineItemRepository.findByInvoiceIdOrderByLineNumberAsc(invoiceId);
        assertEquals(3, items.size());
        assertEquals("Managed Kubernetes Cluster", ((InvoiceLineItem) items.get(0)).getDescription());
        assertEquals(new BigDecimal("50000.00"), ((InvoiceLineItem) items.get(0)).getLineAmount());
        assertEquals("Dedicated NVMe Storage", ((InvoiceLineItem) items.get(1)).getDescription());
        assertEquals("Automated Backup Vault", ((InvoiceLineItem) items.get(2)).getDescription());
    }

    @Test
    void test4_multiPageInvoiceExtractsAcrossPages() throws Exception {
        byte[] multiPagePdf = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Apex Freight & Logistics",
                        "Invoice Number: AF-442",
                        "Invoice Date: 2026-12-01",
                        "Currency: USD",
                        "1. Cold-Chain Freight Leg A | Qty: 1 | Unit Price: 2000.00 | Amount: 2000.00"
                ),
                List.of(
                        "2. Port Customs Clearance | Qty: 1 | Unit Price: 1250.00 | Amount: 1250.00",
                        "Subtotal: USD 3250.00",
                        "Grand Total: USD 3250.00"
                )
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "apex_multipage_442.pdf", "application/pdf", multiPagePdf);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        Invoice saved = waitForTerminalStatus(invoiceId, 6000);
        assertEquals("FIELDS_EXTRACTED", saved.getProcessingStatus());
        assertEquals("Apex Freight & Logistics", saved.getVendorName());
        assertEquals("AF-442", saved.getInvoiceNumber());
        assertEquals(new BigDecimal("3250.00"), saved.getTotalAmount());
        assertEquals(2, lineItemRepository.findByInvoiceIdOrderByLineNumberAsc(invoiceId).size());
    }

    @Test
    void test5_ambiguousAndConflictingValuesFlagged() throws Exception {
        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Meridian Global Traders",
                        "Invoice Number: MGT-101",
                        "Invoice Number: MGT-999",
                        "Invoice Date: 2026-12-03",
                        "Currency: USD",
                        "Subtotal: USD 500.00",
                        "Total Due: INR 42000.00"
                )
        ));
        MockMultipartFile pdf = new MockMultipartFile("file", "meridian_conflicting.pdf", "application/pdf", pdfBytes);

        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();

        Long invoiceId = objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();

        waitForTerminalStatus(invoiceId, 6000);

        MvcResult detailRes = mockMvc.perform(get("/api/invoices/" + invoiceId + "/extracted"))
                .andExpect(status().isOk())
                .andReturn();
        String conflicts = objectMapper.readTree(detailRes.getResponse().getContentAsString())
                .get("uncertainOrConflictingFields").toString();
        assertTrue(conflicts.contains("Conflicting invoice numbers"));
        assertTrue(conflicts.contains("Multiple currencies detected"));
    }

    @Test
    void test6_mixedBatchIsolatesFailedExtractionWhileContinuingOthers() throws Exception {
        Long batchId = createBatch("Step7-Mixed-Batch");

        byte[] goodPdfBytes = createDigitalPdf(List.of(
                List.of("Vendor: Horizon Packaging", "Invoice Number: HP-303", "Currency: USD", "Grand Total: USD 720.00")
        ));
        MockMultipartFile goodPdf = new MockMultipartFile("files", "horizon_303.pdf", "application/pdf", goodPdfBytes);
        MockMultipartFile corruptPdf = new MockMultipartFile(
                "files", "broken_invoice.pdf", "application/pdf", "CORRUPTED_STREAM".getBytes(StandardCharsets.UTF_8));

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files")
                        .file(goodPdf).file(corruptPdf))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode files = objectMapper.readTree(res.getResponse().getContentAsString()).get("files");
        Invoice goodInv = waitForTerminalStatus(files.get(0).get("invoiceId").asLong(), 6000);
        Invoice badInv = waitForTerminalStatus(files.get(1).get("invoiceId").asLong(), 6000);

        assertEquals("FIELDS_EXTRACTED", goodInv.getProcessingStatus());
        assertEquals("HP-303", goodInv.getInvoiceNumber());
        assertEquals("FAILED", badInv.getProcessingStatus());
    }

    @Test
    void test7_geminiSuccessRateLimitAndInvalidResponseFallbackHandled() throws Exception {
        AtomicInteger scenario = new AtomicInteger(1);
        HttpServer mockGeminiServer = HttpServer.create(new InetSocketAddress(0), 0);
        mockGeminiServer.createContext("/v1beta/models/gemini-test:generateContent", exchange -> {
            int mode = scenario.get();
            byte[] respBytes;
            int statusCode;
            if (mode == 1) {
                // Valid structured Gemini JSON response
                statusCode = 200;
                String geminiPayload = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"vendor_name\\\":\\\"Gemini Verified Vendor\\\",\\\"invoice_number\\\":\\\"GEM-2026-01\\\",\\\"invoice_date\\\":\\\"2026-12-05\\\",\\\"due_date\\\":null,\\\"currency\\\":\\\"USD\\\",\\\"po_number\\\":\\\"PO-GEM-9\\\",\\\"bill_to\\\":null,\\\"ship_to\\\":null,\\\"subtotal\\\":100.00,\\\"tax_amount\\\":18.00,\\\"tax_rate\\\":18.0,\\\"discount_amount\\\":0.00,\\\"total_amount\\\":118.00,\\\"line_items\\\":[{\\\"line_number\\\":1,\\\"description\\\":\\\"API Service\\\",\\\"quantity\\\":1,\\\"unit_price\\\":100.00,\\\"line_amount\\\":100.00}],\\\"uncertain_or_conflicting_fields\\\":[]}\"}]}}]}";
                respBytes = geminiPayload.getBytes(StandardCharsets.UTF_8);
            } else if (mode == 2) {
                // Simulated HTTP 429 rate limit
                statusCode = 429;
                respBytes = "{\"error\":{\"message\":\"Rate limit exceeded\"}}".getBytes(StandardCharsets.UTF_8);
            } else {
                // Simulated malformed JSON text from model
                statusCode = 200;
                respBytes = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"NOT_VALID_JSON{{{\"}]}}]}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, respBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(respBytes);
            }
        });
        mockGeminiServer.start();

        try {
            String baseUrl = "http://localhost:" + mockGeminiServer.getAddress().getPort() + "/v1beta";
            StructuredInvoiceExtractionService svc = new StructuredInvoiceExtractionService(
                    objectMapper, "TEST_DUMMY_KEY_NOT_REAL", "gemini-test", baseUrl, 5
            );

            String sampleText = "Vendor: Fallback Vendor\nInvoice Number: FB-500\nCurrency: USD\nGrand Total: USD 118.00";

            // Mode 1: Real HTTP client parses structured Gemini JSON response
            scenario.set(1);
            StructuredInvoiceExtractionService.StructuredExtractionResult okRes = svc.extractFields(sampleText, "PDF_TEXT");
            assertTrue(okRes.isSuccess());
            assertEquals("GEMINI_API", okRes.getExtractionSource());
            assertEquals("Gemini Verified Vendor", okRes.getVendorName());
            assertEquals("GEM-2026-01", okRes.getInvoiceNumber());
            assertEquals(new BigDecimal("118.00"), okRes.getTotalAmount());

            // Mode 2: HTTP 429 Rate Limit triggers automatic fallback without crashing
            scenario.set(2);
            StructuredInvoiceExtractionService.StructuredExtractionResult rateLimitedRes = svc.extractFields(sampleText, "PDF_TEXT");
            assertTrue(rateLimitedRes.isSuccess());
            assertEquals("RULE_FALLBACK", rateLimitedRes.getExtractionSource());
            assertTrue(rateLimitedRes.getStatusNote().contains("429"));
            assertEquals("FB-500", rateLimitedRes.getInvoiceNumber());

            // Mode 3: Malformed JSON response triggers automatic fallback without crashing
            scenario.set(3);
            StructuredInvoiceExtractionService.StructuredExtractionResult malformedRes = svc.extractFields(sampleText, "PDF_TEXT");
            assertTrue(malformedRes.isSuccess());
            assertEquals("RULE_FALLBACK", malformedRes.getExtractionSource());
            assertEquals("FB-500", malformedRes.getInvoiceNumber());
        } finally {
            mockGeminiServer.stop(0);
        }
    }

    private Invoice waitForTerminalStatus(Long invoiceId, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Invoice inv = invoiceRepository.findById(invoiceId).orElseThrow();
            String st = inv.getProcessingStatus();
            if ("FIELDS_EXTRACTED".equals(st) || "FAILED".equals(st)) {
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
                    cs.setFont(font, 12);
                    cs.newLineAtOffset(45, 730);
                    for (Object lineObj : lines) {
                        cs.showText(lineObj.toString());
                        cs.newLineAtOffset(0, -22);
                    }
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }
}