package com.smartdocs.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartdocs.invoice.entity.Invoice;
import com.smartdocs.invoice.entity.ValidationIssue;
import com.smartdocs.invoice.repository.InvoiceRepository;
import com.smartdocs.invoice.repository.ValidationIssueRepository;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class InvoiceUploadIntegrationTest {

    static Path tempUploadDir;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) throws Exception {
        tempUploadDir = Files.createTempDirectory("smartdocs-step8-uploads");
        registry.add("app.storage.upload-dir", () -> tempUploadDir.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Autowired
    private ValidationIssueRepository validationIssueRepository;

    @Test
    void test01_validInvoiceWithMatchingArithmeticProducesNoIssuesDetected() throws Exception {
        String invNum = "VALID-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String today = LocalDate.now().toString();
        String due = LocalDate.now().plusDays(30).toString();

        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Northstar Office Supply Co.",
                        "Invoice Number: " + invNum,
                        "Invoice Date: " + today,
                        "Due Date: " + due,
                        "Currency: USD",
                        "PO Number: PO-9001",
                        "1. Ergonomic Desk Chair | Qty: 4 | Unit Price: 250.00 | Amount: 1000.00",
                        "2. Monitor Arm | Qty: 2 | Unit Price: 200.00 | Amount: 400.00",
                        "Subtotal: USD 1400.00",
                        "Tax (10%): USD 140.00",
                        "Discount: USD 60.00",
                        "Grand Total: USD 1480.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("valid_" + invNum + ".pdf", pdfBytes);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("COMPLETED", saved.getProcessingStatus());
        assertEquals("NO_ISSUES_DETECTED", saved.getValidationOutcome());
        assertEquals("NOT_REVIEWED", saved.getReviewStatus());
        assertEquals("EXTERNAL_NOT_CONNECTED", saved.getPaymentStatus());
        assertTrue(validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId).isEmpty());

        MvcResult valRes = mockMvc.perform(get("/api/invoices/" + invoiceId + "/validation"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(valRes.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("No issues detected \u2014 ready for human review", json.get("outcomeLabel").asText());
    }

    @Test
    void test02_incorrectLineItemCalculationFlagged() throws Exception {
        String invNum = "LINEERR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String today = LocalDate.now().toString();

        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Kaveri Industrial Tools",
                        "Invoice Number: " + invNum,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "1. Torque Wrench Set | Qty: 3 | Unit Price: 120.00 | Amount: 410.00",
                        "Subtotal: USD 410.00",
                        "Grand Total: USD 410.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("line_mismatch_" + invNum + ".pdf", pdfBytes);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("NEEDS_HUMAN_REVIEW", saved.getValidationOutcome());
        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        assertTrue(issues.stream().anyMatch(i -> "LINE_ITEM_MATH_MISMATCH".equals(i.getRuleCode())));
    }

    @Test
    void test03_subtotalAndGrandTotalMismatchFlagged() throws Exception {
        String invNum = "SUMERR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String today = LocalDate.now().toString();

        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: BluePeak Technology Systems",
                        "Invoice Number: " + invNum,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "1. Cloud Firewall License | Qty: 2 | Unit Price: 500.00 | Amount: 1000.00",
                        "Subtotal: USD 1150.00",
                        "Tax: USD 100.00",
                        "Grand Total: USD 1350.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("sum_mismatch_" + invNum + ".pdf", pdfBytes);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("NEEDS_HUMAN_REVIEW", saved.getValidationOutcome());
        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        assertTrue(issues.stream().anyMatch(i -> "SUBTOTAL_LINE_SUM_MISMATCH".equals(i.getRuleCode())));
        assertTrue(issues.stream().anyMatch(i -> "GRAND_TOTAL_MISMATCH".equals(i.getRuleCode())));
    }

    @Test
    void test04_missingRequiredFieldFlagged() throws Exception {
        String today = LocalDate.now().toString();
        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Vanguard Infotech India",
                        "Invoice Date: " + today,
                        "Currency: INR",
                        "Total Due: INR 48200.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("missing_inv_num_" + UUID.randomUUID().toString().substring(0, 6) + ".pdf", pdfBytes);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("NEEDS_HUMAN_REVIEW", saved.getValidationOutcome());
        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        assertTrue(issues.stream().anyMatch(i -> "MISSING_REQUIRED_FIELD".equals(i.getRuleCode()) && "invoice_number".equals(i.getFieldName())));
    }

    @Test
    void test05_zeroOrNegativeTotalFlagged() throws Exception {
        String invNum = "NEG-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String today = LocalDate.now().toString();

        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Metro Courier Services",
                        "Invoice Number: " + invNum,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "Grand Total: USD -250.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("negative_total_" + invNum + ".pdf", pdfBytes);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("NEEDS_HUMAN_REVIEW", saved.getValidationOutcome());
        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        assertTrue(issues.stream().anyMatch(i -> "ZERO_OR_NEGATIVE_TOTAL".equals(i.getRuleCode())));
    }

    @Test
    void test06_invalidOrUnusualDateFlagged() throws Exception {
        String invNum = "DATEERR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        LocalDate issueDate = LocalDate.now();
        LocalDate invertedDueDate = issueDate.minusDays(10);

        byte[] pdfBytes = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Apex Freight & Logistics",
                        "Invoice Number: " + invNum,
                        "Invoice Date: " + issueDate,
                        "Due Date: " + invertedDueDate,
                        "Currency: USD",
                        "Grand Total: USD 3250.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("date_err_" + invNum + ".pdf", pdfBytes);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("NEEDS_HUMAN_REVIEW", saved.getValidationOutcome());
        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        assertTrue(issues.stream().anyMatch(i -> "DUE_DATE_BEFORE_INVOICE_DATE".equals(i.getRuleCode())));
    }

    @Test
    void test07_duplicateVendorAndInvoiceNumberFlaggedWithoutDeleting() throws Exception {
        String sharedInvNum = "DUP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String today = LocalDate.now().toString();

        byte[] firstPdf = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Meridian Cloud Infrastructure Inc.",
                        "Invoice Number: " + sharedInvNum,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "Grand Total: USD 950.00"
                )
        ));
        byte[] secondPdf = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Meridian Cloud Infrastructure Inc",
                        "Invoice Number: " + sharedInvNum,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "Grand Total: USD 950.00",
                        "PO Number: PO-RESEND-2"
                )
        ));

        Long firstId = uploadSingleAndGetId("meridian_first_" + sharedInvNum + ".pdf", firstPdf);
        Invoice firstSaved = waitForTerminalStatus(firstId, 6000);
        assertEquals("NO_ISSUES_DETECTED", firstSaved.getValidationOutcome());

        Long secondId = uploadSingleAndGetId("meridian_second_" + sharedInvNum + ".pdf", secondPdf);
        Invoice secondSaved = waitForTerminalStatus(secondId, 6000);
        assertEquals("NEEDS_HUMAN_REVIEW", secondSaved.getValidationOutcome());

        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(secondId);
        ValidationIssue dupIssue = issues.stream()
                .filter(i -> "DUPLICATE_VENDOR_INVOICE_NUMBER".equals(i.getRuleCode()))
                .findFirst()
                .orElseThrow();
        assertTrue(dupIssue.getWhatWasFound().contains("Invoice ID #" + firstId));
        assertTrue(invoiceRepository.findById(firstId).isPresent());
        assertTrue(invoiceRepository.findById(secondId).isPresent());
    }

    @Test
    void test08_twoDifferentInvoicesWithSameAmountNotTreatedAsDuplicates() throws Exception {
        String today = LocalDate.now().toString();
        String invA = "SAMEAMT-A-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String invB = "SAMEAMT-B-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        byte[] pdfA = createDigitalPdf(List.of(
                List.of("Vendor: Orion Hardware Ltd", "Invoice Number: " + invA, "Invoice Date: " + today, "Currency: USD", "Grand Total: USD 1250.00")
        ));
        byte[] pdfB = createDigitalPdf(List.of(
                List.of("Vendor: Zenith Consulting Group", "Invoice Number: " + invB, "Invoice Date: " + today, "Currency: USD", "Grand Total: USD 1250.00")
        ));

        Long idA = uploadSingleAndGetId("same_amt_a_" + invA + ".pdf", pdfA);
        Long idB = uploadSingleAndGetId("same_amt_b_" + invB + ".pdf", pdfB);

        Invoice savedA = waitForTerminalStatus(idA, 6000);
        Invoice savedB = waitForTerminalStatus(idB, 6000);

        assertEquals("NO_ISSUES_DETECTED", savedA.getValidationOutcome());
        assertEquals("NO_ISSUES_DETECTED", savedB.getValidationOutcome());
    }

    @Test
    void test09_conflictingExtractedFieldsFlagged() throws Exception {
        String today = LocalDate.now().toString();
        String uid = UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        byte[] pdf = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Crescent Energy Corp",
                        "Invoice Number: CEC-" + uid + "-1",
                        "Invoice Number: CEC-" + uid + "-2",
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "Subtotal: USD 600.00",
                        "Grand Total: USD 600.00",
                        "Balance Due: USD 850.00"
                )
        ));
        Long invoiceId = uploadSingleAndGetId("conflicting_" + uid + ".pdf", pdf);
        Invoice saved = waitForTerminalStatus(invoiceId, 6000);

        assertEquals("NEEDS_HUMAN_REVIEW", saved.getValidationOutcome());
        List<ValidationIssue> issues = validationIssueRepository.findByInvoiceIdOrderByIdAsc(invoiceId);
        assertTrue(issues.stream().anyMatch(i -> "CONFLICTING_OR_UNCERTAIN_FIELD".equals(i.getRuleCode())));
    }

    @Test
    void test10_batchWithValidAndFlaggedInvoicesCompletesBothIndependently() throws Exception {
        Long batchId = createBatch("Step8-Mixed-Validation-Batch");
        String today = LocalDate.now().toString();
        String cleanInv = "BATCH-OK-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String badMathInv = "BATCH-WARN-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        byte[] validPdf = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Sterling Paper Co",
                        "Invoice Number: " + cleanInv,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "1. A4 Copy Paper | Qty: 10 | Unit Price: 30.00 | Amount: 300.00",
                        "Subtotal: USD 300.00",
                        "Grand Total: USD 300.00"
                )
        ));
        byte[] flaggedPdf = createDigitalPdf(List.of(
                List.of(
                        "Vendor: Sterling Paper Co",
                        "Invoice Number: " + badMathInv,
                        "Invoice Date: " + today,
                        "Currency: USD",
                        "1. Ink Cartridge | Qty: 2 | Unit Price: 50.00 | Amount: 100.00",
                        "Subtotal: USD 100.00",
                        "Grand Total: USD 175.00"
                )
        ));

        MockMultipartFile f1 = new MockMultipartFile("files", "batch_ok_" + cleanInv + ".pdf", "application/pdf", validPdf);
        MockMultipartFile f2 = new MockMultipartFile("files", "batch_warn_" + badMathInv + ".pdf", "application/pdf", flaggedPdf);

        MvcResult res = mockMvc.perform(multipart("/api/batches/" + batchId + "/files").file(f1).file(f2))
                .andExpect(status().isAccepted())
                .andReturn();

        JsonNode files = objectMapper.readTree(res.getResponse().getContentAsString()).get("files");
        Invoice inv1 = waitForTerminalStatus(files.get(0).get("invoiceId").asLong(), 6000);
        Invoice inv2 = waitForTerminalStatus(files.get(1).get("invoiceId").asLong(), 6000);

        assertEquals("COMPLETED", inv1.getProcessingStatus());
        assertEquals("NO_ISSUES_DETECTED", inv1.getValidationOutcome());

        assertEquals("COMPLETED", inv2.getProcessingStatus());
        assertEquals("NEEDS_HUMAN_REVIEW", inv2.getValidationOutcome());
    }

    private Long uploadSingleAndGetId(String filename, byte[] pdfBytes) throws Exception {
        MockMultipartFile pdf = new MockMultipartFile("file", filename, "application/pdf", pdfBytes);
        MvcResult res = mockMvc.perform(multipart("/api/invoices/upload").file(pdf))
                .andExpect(status().isAccepted())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .get("files").get(0).get("invoiceId").asLong();
    }

    private Invoice waitForTerminalStatus(Long invoiceId, long timeoutMs) throws Exception {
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

    private Long createBatch(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/batches")
                        .contentType("application/json")
                        .content("{\"batchName\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("batchId").asLong();
    }

    private byte[] createDigitalPdf(List<List<String>> pagesLines) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (List<String> lines : pagesLines) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, 12);
                    cs.newLineAtOffset(45, 730);
                    for (String line : lines) {
                        cs.showText(line);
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
